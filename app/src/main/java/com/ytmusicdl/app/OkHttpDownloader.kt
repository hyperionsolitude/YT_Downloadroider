package com.ytmusicdl.app

import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/**
 * NewPipeExtractor downloader backed by OkHttp. NewPipe expects response bodies as strings,
 * so we decode them using the charset advertised in the Content-Type header.
 */
class OkHttpDownloader(
    private val client: OkHttpClient,
) : Downloader() {
    override fun execute(request: Request): Response {
        val builder = okhttp3.Request.Builder().url(request.url())
        request.headers()?.forEach { (name, values) ->
            values.forEach { builder.addHeader(name, it) }
        }

        val method = request.httpMethod() ?: "GET"
        val data = request.dataToSend()
        val body = data?.toRequestBody(null)
        when (method.uppercase()) {
            "GET", "HEAD" -> builder.method(method, null)
            else -> builder.method(method, body ?: ByteArray(0).toRequestBody(null))
        }

        client.newCall(builder.build()).execute().use { response ->
            val headers = response.headers.toMultimap()
            val bytes = response.body?.bytes() ?: ByteArray(0)
            val text = String(bytes, charsetOf(headers))
            return Response(
                response.code,
                response.message,
                headers,
                text,
                response.request.url.toString(),
            )
        }
    }

    private fun charsetOf(headers: Map<String, List<String>>): Charset {
        headers.entries
            .firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
            ?.value
            ?.firstOrNull { it.contains("charset=", ignoreCase = true) }
            ?.let { contentType ->
                val raw = contentType.substringAfter("charset=", "").substringBefore(";").trim()
                runCatching { Charset.forName(raw) }.getOrNull()?.let { return it }
            }
        return StandardCharsets.UTF_8
    }
}
