package com.ytmusicdl.app

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min

/**
 * Downloads a single stream. When the server supports HTTP range requests the file is split
 * across several connections, which works around per-connection throttling and uses the
 * available bandwidth. Falls back to a plain single-connection download when ranges fail.
 *
 * Each connection writes its own chunk file next to the destination, so an interrupted
 * download (force stop, process death, cancelled service) resumes from the bytes that are
 * already on disk instead of starting the track over.
 */
object FileDownloader {
    private const val TAG = "FileDownloader"
    private const val CONNECTIONS = 4
    private const val MIN_SIZE_FOR_CHUNKING = 512 * 1024L
    private const val MIN_CHUNK_SIZE = 256 * 1024L
    private const val MAX_CHUNK_ATTEMPTS = 3
    private const val MAX_SINGLE_ATTEMPTS = 3
    private const val BUFFER_SIZE = 64 * 1024

    /** Progress of one stream download: overall fraction and current speed. */
    data class Progress(
        val fraction: Float,
        val bytesPerSecond: Long = 0L,
    )

    private data class Chunk(
        val index: Int,
        val start: Long,
        val end: Long,
    ) {
        val length: Long get() = end - start + 1
    }

    suspend fun download(
        url: String,
        destination: File,
        onProgress: (Progress) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val total = probeLength(url)
        if (total >= MIN_SIZE_FOR_CHUNKING) {
            try {
                downloadChunked(url, destination, total, onProgress)
                return@withContext
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                // Keep .parts on disk so the next track attempt can resume.
                Log.w(TAG, "Chunked download failed; keeping parts for resume", t)
                throw t
            }
        }
        downloadSingle(url, destination, total.coerceAtLeast(-1L), onProgress)
    }

    /** Returns the total stream size if the server honours range requests, otherwise -1. */
    private fun probeLength(url: String): Long {
        return runCatching {
            val request =
                Request
                    .Builder()
                    .url(url)
                    .header("User-Agent", DEFAULT_USER_AGENT)
                    .header("Range", "bytes=0-0")
                    .build()
            MusicExtractor.http.newCall(request).execute().use { response ->
                if (response.code == 206) {
                    val total =
                        response
                            .header("Content-Range")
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
        onProgress: (Progress) -> Unit,
    ) = coroutineScope {
        val partDir = File(destination.parentFile, "${destination.name}.parts")
        val stamp = File(partDir, "total")
        val savedTotal = runCatching { stamp.readText().trim().toLong() }.getOrNull()
        if (savedTotal != total) {
            // Different stream (or first run): the old chunks are useless.
            partDir.deleteRecursively()
        }
        partDir.mkdirs()
        stamp.writeText(total.toString())

        val connections =
            min(
                CONNECTIONS.toLong(),
                max(1L, total / MIN_CHUNK_SIZE),
            ).toInt()
        val chunkSize = (total + connections - 1) / connections
        val chunks =
            (0 until connections).map { index ->
                val start = index * chunkSize
                Chunk(index, start, min(total - 1, start + chunkSize - 1))
            }

        // Drop chunks from a previous run that used a different layout, and any that
        // are longer than the current chunk (stale data).
        partDir.listFiles()?.forEach { file ->
            if (!file.name.startsWith(CHUNK_PREFIX)) return@forEach
            val index = file.name.removePrefix(CHUNK_PREFIX).toIntOrNull()
            val chunk = index?.let { chunks.getOrNull(it) }
            if (chunk == null || file.length() > chunk.length) file.delete()
        }

        val lastPercent = AtomicInteger(-1)
        val resumed = chunks.sumOf { partFile(partDir, it.index).length().coerceIn(0, it.length) }
        if (resumed > 0) {
            Log.d(TAG, "Resuming ${destination.name}: $resumed of $total bytes already on disk")
        }
        val written = AtomicLong(resumed)
        val startedAt = System.nanoTime()

        fun speedOf(bytes: Long): Long {
            val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000
            return if (elapsedMs > 0) (bytes.coerceAtLeast(0) * 1000 / elapsedMs) else 0L
        }

        fun reportProgress(delta: Long) {
            val value = written.addAndGet(delta).coerceIn(0, total)
            if (total <= 0) return
            val percent = (value * 100 / total).toInt()
            val previous = lastPercent.getAndUpdate { current -> max(current, percent) }
            if (percent != previous) {
                onProgress(Progress((value.toFloat() / total).coerceIn(0f, 1f), speedOf(value - resumed)))
            }
        }

        if (resumed > 0) onProgress(Progress((resumed.toFloat() / total).coerceIn(0f, 1f)))

        // On cancellation/failure the chunk files stay on disk so the next run can resume.
        chunks
            .map { chunk ->
                async(Dispatchers.IO) {
                    downloadChunk(url, partFile(partDir, chunk.index), chunk, ::reportProgress)
                }
            }.awaitAll()

        // Assemble the finished chunks into the final file.
        destination.delete()
        FileOutputStream(destination).use { output ->
            chunks.forEach { chunk ->
                partFile(partDir, chunk.index).inputStream().use { input ->
                    input.copyTo(output, BUFFER_SIZE)
                }
            }
        }
        if (destination.length() != total) {
            throw IOException("Incomplete file: ${destination.length()} of $total bytes")
        }

        partDir.deleteRecursively()
        onProgress(Progress(1f, speedOf(total - resumed)))
    }

    @Suppress("NestedBlockDepth", "ThrowsCount")
    private suspend fun downloadChunk(
        url: String,
        partFile: File,
        chunk: Chunk,
        onBytes: (Long) -> Unit,
    ) {
        val expected = chunk.length
        var attempt = 0
        while (true) {
            var have = partFile.length().coerceAtLeast(0L)
            if (have > expected) {
                partFile.delete()
                have = 0L
            }
            if (have == expected) return

            var chunkWritten = 0L
            try {
                val rangeStart = chunk.start + have
                val request =
                    Request
                        .Builder()
                        .url(url)
                        .header("User-Agent", DEFAULT_USER_AGENT)
                        .header("Range", "bytes=$rangeStart-${chunk.end}")
                        .build()

                MusicExtractor.http.newCall(request).execute().use { response ->
                    if (response.code == 416) {
                        // Stale/invalid range (e.g. oversized local part). Restart this chunk.
                        partFile.delete()
                        have = 0L
                        throw IOException("HTTP 416 for byte range $rangeStart-${chunk.end}")
                    }
                    if (response.code != 206) {
                        throw IOException("HTTP ${response.code} for byte range $rangeStart-${chunk.end}")
                    }
                    val body = response.body ?: throw IOException("Empty range response")

                    FileOutputStream(partFile, true).use { output ->
                        body.byteStream().use { input ->
                            val buffer = ByteArray(BUFFER_SIZE)
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                output.write(buffer, 0, read)
                                chunkWritten += read
                                onBytes(read.toLong())
                            }
                        }
                    }
                }

                if (partFile.length() != expected) {
                    throw IOException("Short range read: ${partFile.length()} of $expected bytes")
                }
                return
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                // Undo the progress reported by the failed attempt so it is not double counted.
                if (chunkWritten > 0) onBytes(-chunkWritten)
                if (++attempt >= MAX_CHUNK_ATTEMPTS) throw t
                delay(500L * attempt)
            }
        }
    }

    @Suppress("NestedBlockDepth", "ThrowsCount", "CyclomaticComplexMethod")
    private suspend fun downloadSingle(
        url: String,
        destination: File,
        expectedTotal: Long,
        onProgress: (Progress) -> Unit,
    ) {
        val startedAt = System.nanoTime()
        var sessionBytes = 0L
        // Keep partial data so transient resets can resume if the server supports ranges.
        val temp = File(destination.parentFile, "${destination.name}.single")
        var knownTotal = expectedTotal.takeIf { it > 0 } ?: -1L
        var attempt = 0
        while (true) {
            var writtenThisAttempt = 0L
            try {
                val have = temp.length().coerceAtLeast(0L)
                val canResume = have > 0 && knownTotal > 0 && have < knownTotal
                val request =
                    Request
                        .Builder()
                        .url(url)
                        .header("User-Agent", DEFAULT_USER_AGENT)
                        .apply {
                            if (canResume) header("Range", "bytes=$have-${knownTotal - 1}")
                        }.build()

                MusicExtractor.http.newCall(request).execute().use { response ->
                    val resumeAccepted = canResume && response.code == 206
                    if (canResume && response.code == 416) {
                        // Stale range / server cannot satisfy resume offset; restart from scratch.
                        temp.delete()
                        throw IOException("HTTP 416 for audio stream (stale resume range)")
                    }
                    if (!(response.isSuccessful || response.code == 206)) {
                        throw IOException("HTTP ${response.code} for audio stream")
                    }
                    val body = response.body ?: throw IOException("Empty audio response")

                    if (canResume && response.code == 200) {
                        // Server ignored Range; restart from scratch.
                        temp.delete()
                    }

                    val total =
                        when {
                            response.code == 206 -> {
                                response
                                    .header("Content-Range")
                                    ?.substringAfterLast('/')
                                    ?.trim()
                                    ?.toLongOrNull()
                                    ?.takeIf { it > 0 }
                                    ?: knownTotal
                            }
                            body.contentLength() > 0 -> body.contentLength()
                            else -> knownTotal
                        }
                    if (total > 0) knownTotal = total

                    val append = resumeAccepted
                    val startOffset = if (append) temp.length().coerceAtLeast(0L) else 0L
                    if (!append) temp.delete()
                    val outputModeAppend = append && temp.exists()

                    body.byteStream().use { input ->
                        FileOutputStream(temp, outputModeAppend).use { output ->
                            val buffer = ByteArray(BUFFER_SIZE)
                            var written = startOffset
                            var lastPercent = -1

                            fun speed(): Long {
                                val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000
                                return if (elapsedMs > 0) (sessionBytes * 1000 / elapsedMs) else 0L
                            }
                            if (knownTotal > 0 && written > 0) {
                                onProgress(Progress((written.toFloat() / knownTotal).coerceIn(0f, 1f), speed()))
                            }
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                output.write(buffer, 0, read)
                                written += read
                                writtenThisAttempt += read
                                sessionBytes += read
                                if (knownTotal > 0) {
                                    val percent = (written * 100 / knownTotal).toInt()
                                    if (percent != lastPercent) {
                                        lastPercent = percent
                                        onProgress(Progress((written.toFloat() / knownTotal).coerceIn(0f, 1f), speed()))
                                    }
                                }
                            }
                        }
                    }
                }

                if (knownTotal > 0 && temp.length() != knownTotal) {
                    throw IOException("Incomplete download: ${temp.length()} of $knownTotal bytes")
                }

                destination.delete()
                if (!temp.renameTo(destination)) {
                    temp.copyTo(destination, overwrite = true)
                    temp.delete()
                }
                onProgress(Progress(1f))
                return
            } catch (t: Throwable) {
                if (t is CancellationException) {
                    // Keep partial data: pause/resume can continue, stop cleans via service cleanup.
                    throw t
                }
                if (++attempt >= MAX_SINGLE_ATTEMPTS) {
                    temp.delete()
                    throw t
                }
                Log.w(TAG, "Single download attempt $attempt failed at ${temp.length()} bytes, retrying", t)
                delay(750L * attempt)
            }
        }
    }

    private fun partFile(
        dir: File,
        index: Int,
    ) = File(dir, "$CHUNK_PREFIX$index")

    private const val CHUNK_PREFIX = "chunk_"
}
