package com.ytmusicdl.app

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaMuxer
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets

/**
 * YouTube now serves fragmented MP4 (moov + moof/mdat). Rewriting tags in a fragmented file
 * shifts absolute offsets, so we first remux to a plain MP4 with [MediaMuxer] (moov written at
 * the end), then append an iTunes-style `udta/meta/ilst` atom to the moov without moving any
 * audio data. That keeps every stco offset valid and needs no third-party tagger.
 */
object Mp4Tagger {
    private const val TAG = "Mp4Tagger"

    private data class Box(
        val offset: Long,
        val size: Long,
        val type: String,
    )

    /** Remuxes [source] to a plain MP4 and writes title/artist/cover into [target]. */
    fun remuxAndTag(
        source: File,
        target: File,
        title: String,
        artist: String,
        coverJpeg: ByteArray?,
    ): Boolean {
        val remuxed = File(target.parentFile, "${target.nameWithoutExtension}.remux.mp4")
        return try {
            remux(source, remuxed)
            writeTags(remuxed, target, title, artist, coverJpeg)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Could not remux/tag ${source.name}", t)
            false
        } finally {
            remuxed.delete()
        }
    }

    /** Copies the audio track into a regular (non-fragmented) MP4 container. */
    private fun remux(
        source: File,
        target: File,
    ) {
        val extractor = MediaExtractor()
        val muxer = MediaMuxer(target.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            extractor.setDataSource(source.absolutePath)

            var audioTrack = -1
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(android.media.MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrack = i
                    break
                }
            }
            check(audioTrack >= 0) { "No audio track found" }

            extractor.selectTrack(audioTrack)
            val format = extractor.getTrackFormat(audioTrack)
            val outTrack = muxer.addTrack(format)
            muxer.start()

            val buffer = ByteBuffer.allocateDirect(1024 * 1024)
            val info = MediaCodec.BufferInfo()
            while (true) {
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                info.offset = 0
                info.size = size
                info.presentationTimeUs = extractor.sampleTime
                info.flags = mediaCodecFlags(extractor.sampleFlags)
                muxer.writeSampleData(outTrack, buffer, info)
                if (!extractor.advance()) break
            }
        } finally {
            runCatching { muxer.stop() }
            runCatching { muxer.release() }
            runCatching { extractor.release() }
        }
    }

    private fun writeTags(
        source: File,
        target: File,
        title: String,
        artist: String,
        coverJpeg: ByteArray?,
    ) {
        val boxes = topLevelBoxes(source)
        val moov =
            boxes.firstOrNull { it.type == "moov" }
                ?: error("No moov atom")

        // Only safe when no media data follows the moov atom (MediaMuxer puts moov last).
        val mediaAfterMoov = boxes.any { it.offset > moov.offset && it.type == "mdat" }
        check(!mediaAfterMoov) { "moov atom is not at the end; refusing to shift audio data" }

        val moovBytes = ByteArray(moov.size.toInt())
        RandomAccessFile(source, "r").use { raf ->
            raf.seek(moov.offset)
            raf.readFully(moovBytes)
        }

        val headerSize = if (readUInt(moovBytes, 0) == 1L) 16 else 8
        val payload = moovBytes.copyOfRange(headerSize, moovBytes.size)
        val children = childBoxes(payload)

        val newPayload = ByteArrayOutputStream()
        // Drop any previous udta and the MediaMuxer "mdta" meta box: both confuse tag readers.
        children.filter { it.type != "udta" && it.type != "meta" }.forEach { child ->
            newPayload.write(payload, child.offset.toInt(), child.size.toInt())
        }
        newPayload.write(buildUdta(title, artist, coverJpeg))

        val newMoov = box("moov", newPayload.toByteArray())

        RandomAccessFile(source, "r").use { raf ->
            FileOutputStream(target).use { out ->
                copyRange(raf, out, 0, moov.offset)
                out.write(newMoov)
                copyRange(raf, out, moov.offset + moov.size, raf.length())
            }
        }
    }

    private fun buildUdta(
        title: String,
        artist: String,
        coverJpeg: ByteArray?,
    ): ByteArray {
        val ilst = ByteArrayOutputStream()
        ilst.write(item("\u00A9nam", TEXT, title.toByteArray(StandardCharsets.UTF_8)))
        ilst.write(item("\u00A9ART", TEXT, artist.toByteArray(StandardCharsets.UTF_8)))
        if (artist.isNotBlank()) {
            ilst.write(item("aART", TEXT, artist.toByteArray(StandardCharsets.UTF_8)))
        }
        ilst.write(item("\u00A9cmt", TEXT, "Downloaded from YouTube Music".toByteArray(StandardCharsets.UTF_8)))
        if (coverJpeg != null) {
            ilst.write(item("covr", JPEG, coverJpeg))
        }

        val hdlrPayload = ByteArray(25)
        "mdir".toByteArray(StandardCharsets.ISO_8859_1).copyInto(hdlrPayload, 8)
        "appl".toByteArray(StandardCharsets.ISO_8859_1).copyInto(hdlrPayload, 12)

        val metaPayload =
            ByteArrayOutputStream()
                .apply {
                    write(ByteArray(4)) // version + flags
                    write(box("hdlr", hdlrPayload))
                    write(box("ilst", ilst.toByteArray()))
                }.toByteArray()

        return box("udta", box("meta", metaPayload))
    }

    private fun item(
        name: String,
        dataType: Int,
        payload: ByteArray,
    ): ByteArray {
        val data = ByteArray(8 + payload.size)
        writeUInt(data, 0, dataType.toLong())
        payload.copyInto(data, 8) // 4-byte type + 4-byte locale (zero)
        return box(name, box("data", data))
    }

    private fun box(
        type: String,
        payload: ByteArray,
    ): ByteArray {
        val out = ByteArray(8 + payload.size)
        writeUInt(out, 0, out.size.toLong())
        type.toByteArray(StandardCharsets.ISO_8859_1).copyInto(out, 4)
        payload.copyInto(out, 8)
        return out
    }

    private fun topLevelBoxes(file: File): List<Box> {
        val boxes = mutableListOf<Box>()
        RandomAccessFile(file, "r").use { raf ->
            val length = raf.length()
            var position = 0L
            val header = ByteArray(16)
            while (position + 8 <= length) {
                raf.seek(position)
                raf.readFully(header, 0, 8)
                var size = readUInt(header, 0)
                val type = String(header, 4, 4, StandardCharsets.ISO_8859_1)
                var headerSize = 8L
                if (size == 1L) {
                    raf.readFully(header, 8, 8)
                    size = readUInt64(header, 8)
                    headerSize = 16
                } else if (size == 0L) {
                    size = length - position
                }
                if (size < headerSize) break
                boxes += Box(position, size, type)
                position += size
            }
        }
        return boxes
    }

    private fun childBoxes(payload: ByteArray): List<Box> {
        val boxes = mutableListOf<Box>()
        var position = 0
        while (position + 8 <= payload.size) {
            var size = readUInt(payload, position)
            val type = String(payload, position + 4, 4, StandardCharsets.ISO_8859_1)
            var headerSize = 8L
            if (size == 1L && position + 16 <= payload.size) {
                size = readUInt64(payload, position + 8)
                headerSize = 16
            } else if (size == 0L) {
                size = (payload.size - position).toLong()
            }
            if (size < headerSize || position + size > payload.size) break
            boxes += Box(position.toLong(), size, type)
            position += size.toInt()
        }
        return boxes
    }

    private fun copyRange(
        raf: RandomAccessFile,
        out: FileOutputStream,
        start: Long,
        end: Long,
    ) {
        if (end <= start) return
        raf.seek(start)
        val buffer = ByteArray(64 * 1024)
        var remaining = end - start
        while (remaining > 0) {
            val read = raf.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (read < 0) break
            out.write(buffer, 0, read)
            remaining -= read
        }
    }

    private fun readUInt(
        bytes: ByteArray,
        offset: Int,
    ): Long =
        ((bytes[offset].toLong() and 0xFF) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 8) or
            (bytes[offset + 3].toLong() and 0xFF)

    private fun readUInt64(
        bytes: ByteArray,
        offset: Int,
    ): Long {
        var value = 0L
        for (i in 0 until 8) {
            value = (value shl 8) or (bytes[offset + i].toLong() and 0xFF)
        }
        return value
    }

    private fun writeUInt(
        bytes: ByteArray,
        offset: Int,
        value: Long,
    ) {
        bytes[offset] = (value ushr 24).toByte()
        bytes[offset + 1] = (value ushr 16).toByte()
        bytes[offset + 2] = (value ushr 8).toByte()
        bytes[offset + 3] = value.toByte()
    }

    private const val TEXT = 1
    private const val JPEG = 13
}
