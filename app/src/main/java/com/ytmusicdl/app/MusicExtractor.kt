package com.ytmusicdl.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Wraps NewPipeExtractor: playlist discovery, per-track metadata and direct audio stream URLs.
 */
object MusicExtractor {

    private const val MAX_PAGES = 60

    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(45, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var initialized = false

    @Synchronized
    private fun init() {
        if (!initialized) {
            NewPipe.init(OkHttpDownloader(http))
            initialized = true
        }
    }

    /** Loads every page of a YouTube / YouTube Music playlist. */
    suspend fun fetchPlaylist(url: String): PlaylistResult = withContext(Dispatchers.IO) {
        init()
        val service = ServiceList.YouTube
        val handler = service.playlistLHFactory.fromUrl(url)
        val extractor = service.getPlaylistExtractor(handler)
        extractor.fetchPage()

        val info = PlaylistInfo.getInfo(extractor)
        val tracks = LinkedHashMap<String, Track>()
        info.relatedItems.forEach { item -> item.toTrack()?.let { tracks[it.videoId] = it } }

        var next: Page? = info.nextPage
        var pages = 0
        while (next != null && pages++ < MAX_PAGES) {
            val page = extractor.getPage(next)
            page.items.forEach { item -> item.toTrack()?.let { tracks[it.videoId] = it } }
            next = if (page.hasNextPage()) page.nextPage else null
        }

        PlaylistResult(
            name = info.name?.trim().orEmpty().ifBlank { "Playlist" },
            owner = info.uploaderName?.trim()?.takeIf { it.isNotBlank() },
            tracks = tracks.values.toList()
        )
    }

    /** Resolves the best progressive audio stream plus the freshest metadata for a track. */
    suspend fun resolve(musicUrl: String): ResolvedTrack = withContext(Dispatchers.IO) {
        init()
        val info = StreamInfo.getInfo(ServiceList.YouTube, musicUrl)

        val audioStreams = info.audioStreams
        val m4a = audioStreams
            .filter { it.format?.mimeType?.contains("audio/mp4", ignoreCase = true) == true }
            .maxByOrNull { it.averageBitrate }
        val chosen = m4a
            ?: audioStreams.maxByOrNull { it.averageBitrate }
            ?: throw IOException("No audio stream available for this track")

        val isM4a = chosen.format?.mimeType?.contains("audio/mp4", ignoreCase = true) == true
        val thumbnail = info.thumbnails.maxByOrNull { it.width.toLong() * it.height }?.url

        ResolvedTrack(
            title = info.name?.trim().orEmpty(),
            artist = cleanArtist(info.uploaderName),
            audioUrl = chosen.content,
            extension = if (isM4a) "m4a" else "webm",
            thumbnailUrl = thumbnail,
            durationSeconds = info.duration
        )
    }

    /** Loads a single YouTube video as a one-track result (for podcast-style audio downloads). */
    suspend fun fetchVideo(url: String): PlaylistResult = withContext(Dispatchers.IO) {
        init()
        val info = StreamInfo.getInfo(ServiceList.YouTube, url)
        val id = videoIdFromUrl(info.url?.takeIf { it.isNotBlank() } ?: url)
        val thumb = info.thumbnails.maxByOrNull { it.width.toLong() * it.height }?.url
        val channel = cleanArtist(info.uploaderName).ifBlank { "Unknown channel" }
        val track = Track(
            videoId = id,
            url = "https://www.youtube.com/watch?v=$id",
            title = info.name?.trim().orEmpty().ifBlank { "Untitled" },
            artist = channel,
            durationSeconds = info.duration,
            thumbnailUrl = thumb
        )
        PlaylistResult(
            name = channel,
            owner = channel,
            tracks = listOf(track),
            folderName = null
        )
    }

    fun isPlaylistUrl(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("list=") ||
            lower.contains("/playlist")
    }

    private fun StreamInfoItem.toTrack(): Track? {
        val id = videoIdFromUrl(url)
        if (id.isBlank()) return null
        val thumb = thumbnails.maxByOrNull { it.width.toLong() * it.height }?.url
        return Track(
            videoId = id,
            url = "https://www.youtube.com/watch?v=$id",
            title = name?.trim().orEmpty(),
            artist = cleanArtist(uploaderName),
            durationSeconds = duration,
            thumbnailUrl = thumb
        )
    }
}
