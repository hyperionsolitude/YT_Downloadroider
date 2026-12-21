package com.ytmusicdl.app

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import java.io.File

/**
 * Remembers where finished tracks should go. By default they land in
 * `Music/<playlist name>` on the phone's shared storage via MediaStore; the user
 * can pick any folder (including the SD card) through the Storage Access Framework.
 */
object DownloadSettings {
    private const val PREFS = "download_settings"
    private const val KEY_TREE_URI = "tree_uri"
    private const val KEY_TREE_NAME = "tree_name"
    private const val KEY_PARALLEL_DOWNLOADS = "parallel_downloads"
    private const val KEY_THEME_MODE = "theme_mode"
    private const val KEY_WIFI_ONLY = "wifi_only"

    const val DEFAULT_ROOT = "Music"
    const val DEFAULT_PARALLEL_DOWNLOADS = 3
    private const val PHONE = "Phone"
    private const val SD_CARD = "SD card"

    data class Space(
        val freeBytes: Long,
        val totalBytes: Long,
    )

    fun maxParallelDownloads(): Int = maxOf(Runtime.getRuntime().availableProcessors(), DEFAULT_PARALLEL_DOWNLOADS).coerceAtMost(16)

    fun parallelDownloads(context: Context): Int =
        prefs(context)
            .getInt(KEY_PARALLEL_DOWNLOADS, DEFAULT_PARALLEL_DOWNLOADS)
            .coerceIn(1, maxParallelDownloads())

    fun setParallelDownloads(
        context: Context,
        value: Int,
    ) {
        prefs(context).edit {
            putInt(KEY_PARALLEL_DOWNLOADS, value.coerceIn(1, maxParallelDownloads()))
        }
    }

    /** When true, downloads wait for an unmetered (usually Wi-Fi) network. */
    fun wifiOnly(context: Context): Boolean = prefs(context).getBoolean(KEY_WIFI_ONLY, false)

    fun setWifiOnly(
        context: Context,
        enabled: Boolean,
    ) {
        prefs(context).edit { putBoolean(KEY_WIFI_ONLY, enabled) }
    }

    fun themeMode(context: Context): ThemeMode = ThemeMode.from(prefs(context).getString(KEY_THEME_MODE, null))

    fun setThemeMode(
        context: Context,
        mode: ThemeMode,
    ) {
        prefs(context).edit { putString(KEY_THEME_MODE, mode.name) }
    }

    fun treeUri(context: Context): Uri? {
        val raw = prefs(context).getString(KEY_TREE_URI, null)
        return raw?.takeIf { it.isNotBlank() }?.toUri()
    }

    fun folderName(context: Context): String? = prefs(context).getString(KEY_TREE_NAME, null)

    /** Current destination as (treeUri string, treeName), or (null, null) for default. */
    fun currentDestination(context: Context): Pair<String?, String?> = treeUri(context)?.toString() to folderName(context)

    fun setDestination(
        context: Context,
        uri: Uri?,
        name: String?,
    ) {
        prefs(context).edit {
            if (uri == null) {
                remove(KEY_TREE_URI)
                remove(KEY_TREE_NAME)
            } else {
                putString(KEY_TREE_URI, uri.toString())
                putString(KEY_TREE_NAME, name)
            }
        }
    }

    fun resolveFolderName(
        context: Context,
        uri: Uri,
    ): String? = runCatching { DocumentFile.fromTreeUri(context, uri)?.name }.getOrNull()

    /** "Phone" for internal shared storage, "SD card" for removable volumes. */
    fun volumeLabel(
        context: Context,
        uri: Uri? = treeUri(context),
    ): String {
        if (uri == null) return PHONE
        val docId =
            runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()
                ?: return PHONE
        val volume = docId.substringBefore(':', "")
        if (volume.isBlank() || volume.equals("primary", ignoreCase = true)) return PHONE

        val removable =
            runCatching {
                context
                    .getSystemService(StorageManager::class.java)
                    .storageVolumes
                    .firstOrNull { it.uuid.equals(volume, ignoreCase = true) }
                    ?.isRemovable
            }.getOrNull()
        return if (removable == true) SD_CARD else "Storage"
    }

    /** Directory name derived from the playlist title. Null means save directly in destination. */
    fun playlistFolder(playlistName: String?): String? {
        if (playlistName == null) return null
        val cleaned =
            playlistName
                .replace(Regex("""[\\/:*?"<>|]"""), "_")
                .replace(Regex("\\s+"), " ")
                .trim()
                .trim('.')
        val limited = if (cleaned.length > 80) cleaned.take(80).trim() else cleaned
        return limited.ifBlank { "Playlist" }
    }

    /** Human readable destination shown in the UI and notifications. */
    fun displayPath(
        context: Context,
        playlistName: String?,
    ): String = displayPath(context, playlistName, treeUri(context), folderName(context))

    /** Same as above but for an explicit destination, e.g. a saved playlist's. */
    fun displayPath(
        context: Context,
        playlistName: String?,
        treeUri: Uri?,
        treeName: String?,
    ): String {
        val folder = playlistFolder(playlistName)
        val root = treeName?.takeIf { it.isNotBlank() } ?: DEFAULT_ROOT
        return if (folder == null) "${volumeLabel(context, treeUri)}/$root" else "${volumeLabel(context, treeUri)}/$root/$folder"
    }

    /**
     * Best-effort filesystem path for a SAF tree on primary or removable storage.
     * Used to ask the media scanner to index SAF-written files and to read free space.
     */
    fun treeFilePath(
        @Suppress("UNUSED_PARAMETER") context: Context,
        uri: Uri?,
    ): String? {
        if (uri == null) return null
        return runCatching {
            val docId = DocumentsContract.getTreeDocumentId(uri)
            val volume = docId.substringBefore(':', "")
            val relative = docId.substringAfter(':', "")
            if (volume.isBlank()) return@runCatching null

            val root =
                if (volume.equals("primary", ignoreCase = true)) {
                    @Suppress("DEPRECATION")
                    Environment.getExternalStorageDirectory().absolutePath
                } else {
                    "/storage/$volume"
                }
            // Reject doc ids that would escape the storage root via "..".
            val rootDir = File(root).canonicalFile
            val path = File(rootDir, relative).canonicalFile
            val insideRoot = path == rootDir || path.path.startsWith(rootDir.path + File.separator)
            if (insideRoot && path.exists()) path.absolutePath else null
        }.getOrNull()
    }

    /** Free and total bytes of the volume that will receive the files. */
    fun destinationSpace(context: Context): Space {
        val customPath = treeFilePath(context, treeUri(context))

        @Suppress("DEPRECATION")
        val fallback = Environment.getExternalStorageDirectory().absolutePath
        return runCatching {
            val stat = StatFs(customPath ?: fallback)
            Space(stat.availableBytes, stat.totalBytes)
        }.getOrDefault(Space(0L, 0L))
    }

    /** Rough download size estimate for the selected format/quality. */
    fun estimateBytes(
        durationSeconds: Long,
        mode: DownloadMode = DownloadMode.AUDIO,
        videoQuality: String = "best",
    ): Long {
        if (durationSeconds <= 0) return if (mode == DownloadMode.VIDEO) 15L * 1024 * 1024 else 3L * 1024 * 1024
        if (mode == DownloadMode.AUDIO) return durationSeconds * 16_000L + 220_000L
        val kbps =
            when (videoQuality) {
                "144p" -> 250
                "240p" -> 400
                "360p" -> 700
                "480p" -> 1_200
                "720p" -> 2_500
                else -> 3_000 // best/unknown progressive
            }
        return durationSeconds * (kbps * 1_000L / 8L) + 300_000L
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
