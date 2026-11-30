package com.ytmusicdl.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min

/**
 * Downloads a single stream. When the server supports HTTP range requests the file is split
 * across several connections, which works around per-connection throttling and uses the
 * available bandwidth. Falls back to a plain single-connection download when ranges fail.
 */
object FileDownloader {

    private const val TAG = "FileDownloader"
    private const val CONNECTIONS = 4
    private const val MIN_SIZE_FOR_CHUNKING = 512 * 1024L
    private const val MIN_CHUNK_SIZE = 256 * 1024L
    private const val MAX_CHUNK_ATTEMPTS = 3
    private const val BUFFER_SIZE = 64 * 1024

    suspend fun download(url: String, destination: File, onProgress: (Float) -> Unit) {
        val total = probeLength(url)
        if (total >= MIN_SIZE_FOR_CHUNKING) {
            val succeeded = try {
                downloadChunked(url, destination, total, onProgress)
                true
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                android.util.Log.w(TAG, "Chunked download failed, falling back to one connection", t)
                destination.delete()
                false
            }
            if (succeeded) return
        }
        downloadSingle(url, destination, onProgress)
    }

    /** Returns the total stream size if the server honours range requests, otherwise -1. */
    private fun probeLength(url: String): Long {
        return runCatching {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Range", "bytes=0-0")
                .build()
            MusicExtractor.http.newCall(request).execute().use { response ->
                if (response.code == 206) {
                    val total = response.header("Content-Range")
                        ?.substringAfterLast('/')
                        ?.trim()
                        ?.toLongOrNull()
                    if (total != null && total > 0) return total
                }
            }
            -1L
        }.getOrDefault(-1L)
    }

    private suspend fun downloadChunked(
        url: String,
        destination: File,
        total: Long,
        onProgress: (Float) -> Unit
    ) = coroutineScope {
        destination.delete()

        val connections = min(
            CONNECTIONS.toLong(),
            max(1L, total / MIN_CHUNK_SIZE)
        ).toInt()
        val chunkSize = (total + connections - 1) / connections

        RandomAccessFile(destination, "rw").use { it.setLength(total) }
        val file = RandomAccessFile(destination, "rw")

        val written = AtomicLong(0)
        val lastPercent = AtomicInteger(-1)

        fun reportProgress(bytes: Long) {
            written.addAndGet(bytes)
            if (total <= 0) return
            val percent = (written.get() * 100 / total).toInt().coerceIn(0, 100)
            val previous = lastPercent.getAndUpdate { current -> max(current, percent) }
            if (percent != previous) {
                onProgress((written.get().toFloat() / total).coerceIn(0f, 1f))
            }
        }

        try {
            (0 until connections).map { index ->
                val start = index * chunkSize
                val end = min(total - 1, start + chunkSize - 1)
                async(Dispatchers.IO) {
                    downloadRange(url, file, start, end, ::reportProgress)
                }
            }.awaitAll()
        } finally {
            file.close()
        }

        if (destination.length() != total) {
            throw IOException("Incomplete file: ${destination.length()} of $total bytes")
        }
        onProgress(1f)
    }

    private fun downloadRange(
        url: String,
        file: RandomAccessFile,
        start: Long,
        end: Long,
        onBytes: (Long) -> Unit
    ) {
        val expected = end - start + 1
        var attempt = 0
        while (true) {
            var chunkWritten = 0L
            try {
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", USER_AGENT)
                    .header("Range", "bytes=$start-$end")
                    .build()

                MusicExtractor.http.newCall(request).execute().use { response ->
                    if (response.code != 206) {
                        throw IOException("HTTP ${response.code} for byte range $start-$end")
                    }
                    val body = response.body ?: throw IOException("Empty range response")

                    var position = start
                    val buffer = ByteArray(BUFFER_SIZE)
                    body.byteStream().use { input ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            synchronized(file) {
                                file.seek(position)
                                file.write(buffer, 0, read)
                            }
                            position += read
                            chunkWritten += read
                            onBytes(read.toLong())
                        }
                    }

                    if (position != end + 1) {
                        throw IOException("Short range read: ${position - start} of $expected bytes")
                    }
                }
                return
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                // Undo the progress reported by the failed attempt so it is not double counted.
                if (chunkWritten > 0) onBytes(-chunkWritten)
                if (++attempt >= MAX_CHUNK_ATTEMPTS) throw t
                Thread.sleep(500L * attempt)
            }
        }
    }

    private fun downloadSingle(url: String, destination: File, onProgress: (Float) -> Unit) {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .build()

        MusicExtractor.http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code} for audio stream")
            val body = response.body ?: throw IOException("Empty audio response")
            val total = body.contentLength()

            body.byteStream().use { input ->
                destination.outputStream().use { output ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    var written = 0L
                    var lastPercent = -1

                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        written += read
                        if (total > 0) {
                            val percent = (written * 100 / total).toInt()
                            if (percent != lastPercent) {
                                lastPercent = percent
                                onProgress((written.toFloat() / total).coerceIn(0f, 1f))
                            }
                        }
                    }
                }
            }
        }
    }

    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
}
