package com.ytmusicdl.app

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetSocketAddress

/** Exercises the real HTTP downloader against an in-process range-capable server. */
class FileDownloaderTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var server: HttpServer
    private lateinit var payload: ByteArray
    private var supportRanges = true
    private val rangeRequests = mutableListOf<String>()

    @Before
    fun setUp() {
        payload = ByteArray(700 * 1024) { (it * 31 % 251).toByte() }
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/file") { exchange -> serve(exchange) }
        server.start()
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    private fun url() = "http://127.0.0.1:${server.address.port}/file"

    private fun serve(exchange: HttpExchange) {
        val range = exchange.requestHeaders.getFirst("Range")
        rangeRequests += range ?: "none"
        if (!supportRanges || range == null) {
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { out -> out.write(payload) }
            return
        }
        val match = Regex("bytes=(\\d+)-(\\d*)").find(range)
        if (match == null) {
            exchange.sendResponseHeaders(400, -1)
            exchange.close()
            return
        }
        val start = match.groupValues[1].toLong()
        val requestedEnd = match.groupValues[2].toLongOrNull() ?: (payload.size - 1).toLong()
        if (start >= payload.size) {
            exchange.sendResponseHeaders(416, -1)
            exchange.close()
            return
        }
        val end = minOf(requestedEnd, payload.size - 1L)
        val length = (end - start + 1).toInt()
        exchange.responseHeaders.add("Content-Range", "bytes $start-$end/${payload.size}")
        exchange.sendResponseHeaders(206, length.toLong())
        exchange.responseBody.use { out -> out.write(payload, start.toInt(), length) }
    }

    @Test
    fun chunkedDownload_writesCompleteFileAndRemovesParts() =
        runBlocking {
            val destination = File(temp.root, "track.m4a")
            var lastProgress = FileDownloader.Progress(0f)
            FileDownloader.download(url(), destination) { lastProgress = it }

            assertArrayEquals(payload, destination.readBytes())
            assertEquals(1f, lastProgress.fraction, 0.0001f)
            assertTrue(lastProgress.bytesPerSecond >= 0L)
            assertFalse(File(temp.root, "track.m4a.parts").exists())
            // Probe + at least two parallel chunk requests.
            assertTrue(rangeRequests.count { it.startsWith("bytes=") } >= 3)
        }

    @Test
    fun chunkedDownload_resumesFromExistingChunk() =
        runBlocking {
            val destination = File(temp.root, "resume.m4a")
            val parts = File(temp.root, "resume.m4a.parts").apply { mkdirs() }
            File(parts, "total").writeText(payload.size.toString())
            // connections = 2 for this size, so chunk 0 is the first half minus one byte.
            val chunkLength = (payload.size + 1) / 2
            val alreadyHave = 100_000
            File(parts, "chunk_0").writeBytes(payload.copyOfRange(0, alreadyHave))

            FileDownloader.download(url(), destination) {}

            assertArrayEquals(payload, destination.readBytes())
            assertTrue(
                "expected a ranged request from the resume offset, got $rangeRequests",
                rangeRequests.any { it == "bytes=$alreadyHave-${chunkLength - 1}" },
            )
        }

    @Test
    fun singleDownload_resumesFromPartialTemp() =
        runBlocking {
            // Small payload -> probe succeeds but stays on the single-stream path.
            payload = ByteArray(100 * 1024) { (it * 7 % 251).toByte() }
            val destination = File(temp.root, "small.m4a")
            val partial = 40 * 1024
            File(temp.root, "small.m4a.single").writeBytes(payload.copyOfRange(0, partial))

            FileDownloader.download(url(), destination) {}

            assertArrayEquals(payload, destination.readBytes())
            assertTrue(rangeRequests.any { it == "bytes=$partial-${payload.size - 1}" })
        }

    @Test
    fun singleDownload_fallsBackWhenServerIgnoresRanges() =
        runBlocking {
            supportRanges = false
            val destination = File(temp.root, "norange.m4a")
            FileDownloader.download(url(), destination) {}
            assertArrayEquals(payload, destination.readBytes())
            // Probe with a Range header was ignored; the body request had none.
            assertEquals("bytes=0-0", rangeRequests.first())
        }
}
