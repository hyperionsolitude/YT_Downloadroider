package com.ytmusicdl.app

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.core.graphics.scale
import androidx.documentfile.provider.DocumentFile
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlin.math.max

/** Writes finished files to SAF/MediaStore, embeds cover art and muxes A/V. */
object MediaPublisher {
    private const val TAG = "MediaPublisher"
    private const val MAX_COVER_SIDE = 1000

    fun downloadCover(
        thumbnailUrl: String?,
        videoId: String,
    ): ByteArray? {
        val candidates =
            buildList {
                if (!thumbnailUrl.isNullOrBlank()) {
                    add(thumbnailUrl)
                    if (thumbnailUrl.contains("maxresdefault")) {
                        add(thumbnailUrl.replace("maxresdefault", "hqdefault"))
                    }
                }
                add("https://i.ytimg.com/vi/$videoId/maxresdefault.jpg")
                add("https://i.ytimg.com/vi/$videoId/hqdefault.jpg")
            }

        var bytes: ByteArray? = null
        for (candidate in candidates.distinct()) {
            bytes =
                runCatching {
                    val request =
                        Request
                            .Builder()
                            .url(candidate)
                            .header("User-Agent", DEFAULT_USER_AGENT)
                            .build()
                    MusicExtractor.http.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) null else response.body?.bytes()
                    }
                }.getOrNull()
            if (bytes != null && bytes.isNotEmpty()) break
        }
        if (bytes == null) return null

        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        val largestSide = max(bitmap.width, bitmap.height)
        val scaled =
            if (largestSide > MAX_COVER_SIDE) {
                val ratio = MAX_COVER_SIDE.toFloat() / largestSide
                bitmap.scale(
                    (bitmap.width * ratio).toInt().coerceAtLeast(1),
                    (bitmap.height * ratio).toInt().coerceAtLeast(1),
                )
            } else {
                bitmap
            }

        return ByteArrayOutputStream().use { output ->
            scaled.compress(Bitmap.CompressFormat.JPEG, 90, output)
            if (scaled !== bitmap) scaled.recycle()
            bitmap.recycle()
            output.toByteArray()
        }
    }

    /**
     * Stores the finished file in the chosen folder. If the user picked a folder through the
     * Storage Access Framework it is written there, otherwise it goes to
     * `Music/<playlist name>` through MediaStore so music players index it.
     *
     * Returns the final file name as reported by the storage provider.
     */
    fun publishFile(
        context: Context,
        temp: File,
        fileName: String,
        extension: String,
        playlistName: String?,
        isVideo: Boolean,
        videoId: String,
        mode: DownloadMode,
    ): String {
        val mimeType =
            when {
                extension == "m4a" -> "audio/mp4"
                extension == "mp3" -> "audio/mpeg"
                isVideo && extension == "mp4" -> "video/mp4"
                isVideo -> "video/webm"
                else -> "audio/webm"
            }
        val folder = DownloadSettings.playlistFolder(playlistName)

        val tree = DownloadSettings.treeUri(context)
        if (tree != null) {
            publishToTree(context, tree, temp, fileName, mimeType, folder, videoId, mode)?.let { return it }
        }

        return publishToMediaStore(context, temp, fileName, mimeType, folder, isVideo, videoId, mode) ?: fileName
    }

    private fun publishToTree(
        context: Context,
        tree: Uri,
        temp: File,
        fileName: String,
        mimeType: String,
        folderName: String?,
        videoId: String,
        mode: DownloadMode,
    ): String? =
        runCatching {
            val root = DocumentFile.fromTreeUri(context, tree) ?: return@runCatching null
            val folder =
                if (folderName == null) {
                    root
                } else {
                    root.findFile(folderName)?.takeIf { it.isDirectory }
                        ?: root.createDirectory(folderName)
                        ?: return@runCatching null
                }

            val existing = folder.findFile(fileName)
            // Only overwrite a file that belongs to this track; otherwise pick a free name
            // so two tracks with the same artist/title cannot destroy each other.
            val targetName =
                if (existing != null && DownloadHistory.ownerOf(context, fileName, mode) != videoId) {
                    uniqueFileName(fileName, folder.listFiles().mapNotNull { it.name }.toSet())
                } else {
                    fileName
                }
            val document =
                existing?.takeIf { targetName == fileName }
                    ?: folder.createFile(mimeType, targetName)
                    ?: return@runCatching null
            val written =
                runCatching {
                    // Not every DocumentsProvider supports the "t" (truncate) mode.
                    val output =
                        runCatching { context.contentResolver.openOutputStream(document.uri, "wt") }.getOrNull()
                            ?: context.contentResolver.openOutputStream(document.uri, "w")
                            ?: error("No output stream")
                    output.use { stream ->
                        temp.inputStream().use { it.copyTo(stream) }
                    }
                }
            if (written.isFailure) {
                if (existing == null) runCatching { document.delete() }
                throw written.exceptionOrNull() ?: IOException("Failed to write file")
            }
            val finalName = document.name ?: fileName

            // Let MediaStore know about the file so music players and cover views pick it up.
            DownloadSettings.treeFilePath(context, tree)?.let { rootPath ->
                val written =
                    if (folderName == null) {
                        File(rootPath, finalName)
                    } else {
                        File(File(rootPath, folderName), finalName)
                    }
                MediaScannerConnection.scanFile(context, arrayOf(written.absolutePath), arrayOf(mimeType), null)
            }
            finalName
        }.getOrElse { t ->
            val dest = folderName ?: "selected folder"
            Log.w(TAG, "Could not write to the selected folder, using Music/$dest", t)
            null
        }

    private fun publishToMediaStore(
        context: Context,
        temp: File,
        fileName: String,
        mimeType: String,
        folderName: String?,
        isVideo: Boolean,
        videoId: String,
        mode: DownloadMode,
    ): String? {
        // MediaStore only allows video under Movies, so keep video in its own root.
        val rootDir = if (isVideo) "Movies" else DownloadSettings.DEFAULT_ROOT
        val relativePath = if (folderName == null) "$rootDir/" else "$rootDir/$folderName/"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val collection =
                if (isVideo) {
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                } else {
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                }
            val storedPath = relativePath.removeSuffix("/")
            val values =
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, storedPath)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
            val resolver = context.contentResolver
            // Overwrite only this track's previous file. Unknown files with the same
            // name are left alone and MediaStore renames the new one.
            if (DownloadHistory.ownerOf(context, fileName, mode) == videoId) {
                runCatching {
                    resolver.delete(
                        collection,
                        "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} = ?",
                        arrayOf(storedPath, fileName),
                    )
                }
            }
            val uri: Uri =
                resolver.insert(collection, values)
                    ?: throw IOException("Could not create MediaStore entry")
            try {
                resolver.openOutputStream(uri)?.use { output ->
                    temp.inputStream().use { input -> input.copyTo(output) }
                } ?: throw IOException("Could not open MediaStore output")
                val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
            } catch (t: Throwable) {
                resolver.delete(uri, null, null)
                throw t
            }
            // MediaStore may append " (1)" or normalize the name on insert.
            return runCatching {
                resolver
                    .query(
                        uri,
                        arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
                        null,
                        null,
                        null,
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) cursor.getString(0) else null
                    }
            }.getOrNull() ?: fileName
        } else {
            @Suppress("DEPRECATION")
            val rootDir =
                Environment.getExternalStoragePublicDirectory(
                    if (isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_MUSIC,
                )
            val targetDir = if (folderName == null) rootDir else File(rootDir, folderName)
            targetDir.apply { if (!exists()) mkdirs() }
            val existingOwner = DownloadHistory.ownerOf(context, fileName, mode)
            val targetName =
                if (File(targetDir, fileName).exists() && existingOwner != videoId) {
                    uniqueFileName(fileName, targetDir.list()?.toSet().orEmpty())
                } else {
                    fileName
                }
            val target = File(targetDir, targetName)
            temp.copyTo(target, overwrite = true)
            MediaScannerConnection.scanFile(
                context,
                arrayOf(target.absolutePath),
                arrayOf(mimeType),
                null,
            )
            return target.name
        }
    }

    fun muxVideoAudio(
        video: File,
        audio: File,
        output: File,
    ): Boolean =
        runCatching {
            val videoExtractor = MediaExtractor()
            val audioExtractor = MediaExtractor()
            val format =
                if (output.extension.equals("webm", ignoreCase = true)) {
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
                } else {
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
                }
            val muxer = MediaMuxer(output.absolutePath, format)
            try {
                videoExtractor.setDataSource(video.absolutePath)
                audioExtractor.setDataSource(audio.absolutePath)

                val vTrack =
                    (0 until videoExtractor.trackCount).firstOrNull { i ->
                        videoExtractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
                    } ?: throw IOException("No video track in mux input")
                val aTrack =
                    (0 until audioExtractor.trackCount).firstOrNull { i ->
                        audioExtractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
                    } ?: throw IOException("No audio track in mux input")

                videoExtractor.selectTrack(vTrack)
                audioExtractor.selectTrack(aTrack)

                val videoFormat = videoExtractor.getTrackFormat(vTrack)
                val audioFormat = audioExtractor.getTrackFormat(aTrack)
                val outVideo = muxer.addTrack(videoFormat)
                val outAudio = muxer.addTrack(audioFormat)

                videoFormat.getIntegerOrNull(MediaFormat.KEY_ROTATION)?.let { muxer.setOrientationHint(it) }
                muxer.start()

                val buffer = java.nio.ByteBuffer.allocateDirect(1024 * 1024)
                val info = MediaCodec.BufferInfo()

                fun copy(
                    extractor: MediaExtractor,
                    outTrack: Int,
                ) {
                    while (true) {
                        info.offset = 0
                        info.size = extractor.readSampleData(buffer, 0)
                        if (info.size < 0) break
                        info.presentationTimeUs = extractor.sampleTime
                        info.flags = mediaCodecFlags(extractor.sampleFlags)
                        muxer.writeSampleData(outTrack, buffer, info)
                        if (!extractor.advance()) break
                    }
                }

                copy(videoExtractor, outVideo)
                copy(audioExtractor, outAudio)
                muxer.stop()
            } finally {
                runCatching { muxer.release() }
                runCatching { videoExtractor.release() }
                runCatching { audioExtractor.release() }
            }
            true
        }.getOrElse { t ->
            Log.w(TAG, "Could not mux video+audio", t)
            output.delete()
            false
        }

    private fun MediaFormat.getIntegerOrNull(key: String): Int? = if (containsKey(key)) runCatching { getInteger(key) }.getOrNull() else null
}
