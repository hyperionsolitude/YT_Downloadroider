package com.ytmusicdl.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dispatcher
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

    // Defaults cap 5 requests per host, which serializes chunked downloads:
    // 4 range connections per track x parallel tracks all hit googlevideo.
    private val downloadDispatcher =
        Dispatcher().apply {
            maxRequests = 64
            maxRequestsPerHost = 64
        }

    val http: OkHttpClient =
        OkHttpClient
            .Builder()
            .dispatcher(downloadDispatcher)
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
    suspend fun fetchPlaylist(url: String): PlaylistResult =
        withContext(Dispatchers.IO) {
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
                name =
                    info.name
                        ?.trim()
                        .orEmpty()
                        .ifBlank { "Playlist" },
                owner = info.uploaderName?.trim()?.takeIf { it.isNotBlank() },
                tracks = tracks.values.toList(),
            )
        }

    /** Resolves the best stream for the requested mode/quality plus freshest metadata. */
    suspend fun resolve(
        musicUrl: String,
        mode: DownloadMode = DownloadMode.AUDIO,
        videoQuality: String? = null,
    ): ResolvedTrack =
        withContext(Dispatchers.IO) {
            init()
            val info = StreamInfo.getInfo(ServiceList.YouTube, musicUrl)
            val thumbnail = info.thumbnails.maxByOrNull { it.width.toLong() * it.height }?.url

            if (mode == DownloadMode.VIDEO) {
                val videoStreams = info.videoStreams.filter { !it.content.isNullOrBlank() }
                val progressive = pickVideoStream(videoStreams, videoQuality)
                if (progressive != null) {
                    val mime = progressive.format?.mimeType.orEmpty()
                    val ext =
                        when {
                            mime.contains("mp4", ignoreCase = true) -> "mp4"
                            mime.contains("webm", ignoreCase = true) -> "webm"
                            else -> "mp4"
                        }
                    return@withContext ResolvedTrack(
                        title = info.name?.trim().orEmpty(),
                        artist = cleanArtist(info.uploaderName),
                        mediaUrl = progressive.content,
                        extension = ext,
                        thumbnailUrl = thumbnail,
                        durationSeconds = info.duration,
                        isVideo = true,
                    )
                }

                // Fallback: adaptive video-only + audio, muxed locally.
                val videoOnly = info.videoOnlyStreams.filter { !it.content.isNullOrBlank() }
                val audio = info.audioStreams.filter { !it.content.isNullOrBlank() }
                val v = pickVideoStream(videoOnly, videoQuality)
                val a = pickAudioForMux(audio, v?.format?.mimeType)
                if (v != null && a != null) {
                    val isMp4 =
                        v.format?.mimeType?.contains("mp4", ignoreCase = true) == true ||
                            v.format?.mimeType?.contains("mpeg", ignoreCase = true) == true
                    return@withContext ResolvedTrack(
                        title = info.name?.trim().orEmpty(),
                        artist = cleanArtist(info.uploaderName),
                        mediaUrl = v.content,
                        extension = if (isMp4) "mp4" else "webm",
                        thumbnailUrl = thumbnail,
                        durationSeconds = info.duration,
                        isVideo = true,
                        audioUrl = a.content,
                    )
                }

                throw IOException("No video stream available for this track")
            }

            val audioStreams = info.audioStreams.filter { !it.content.isNullOrBlank() }
            val m4a = audioStreams.filter { it.format?.mimeType?.contains("audio/mp4", ignoreCase = true) == true }
            val pool = m4a.ifEmpty { audioStreams }
            val chosen =
                pool.maxWithOrNull(
                    compareBy<org.schabi.newpipe.extractor.stream.AudioStream> { isOriginalAudio(it) }
                        .thenBy { it.averageBitrate },
                ) ?: throw IOException("No audio stream available for this track")

            val isM4a = chosen.format?.mimeType?.contains("audio/mp4", ignoreCase = true) == true
            ResolvedTrack(
                title = info.name?.trim().orEmpty(),
                artist = cleanArtist(info.uploaderName),
                mediaUrl = chosen.content,
                extension = if (isM4a) "m4a" else "webm",
                thumbnailUrl = thumbnail,
                durationSeconds = info.duration,
            )
        }

    private fun pickVideoStream(
        streams: List<org.schabi.newpipe.extractor.stream.VideoStream>,
        preferred: String?,
    ): org.schabi.newpipe.extractor.stream.VideoStream? {
        if (streams.isEmpty()) return null
        val target =
            preferred
                ?.takeIf { it.isNotBlank() && !it.equals("best", ignoreCase = true) }
                ?.replace("p", "", ignoreCase = true)
                ?.trim()
                ?.toIntOrNull()
        val sorted = streams.sortedByDescending { it.height }
        if (target == null) return sorted.firstOrNull()
        val exactOrLower = sorted.filter { it.height <= target }.maxByOrNull { it.height }
        return exactOrLower ?: sorted.minByOrNull { it.height }
    }

    private fun pickAudioForMux(
        streams: List<org.schabi.newpipe.extractor.stream.AudioStream>,
        videoMime: String?,
    ): org.schabi.newpipe.extractor.stream.AudioStream? {
        if (streams.isEmpty()) return null
        val wantMp4 =
            videoMime?.contains("mp4", ignoreCase = true) == true ||
                videoMime?.contains("mpeg", ignoreCase = true) == true
        val compatible =
            if (wantMp4) {
                streams.filter { it.format?.mimeType?.contains("mp4", ignoreCase = true) == true }
            } else {
                streams.filter { it.format?.mimeType?.contains("webm", ignoreCase = true) == true }
            }
        val pool = compatible.ifEmpty { streams }
        return pool.maxWithOrNull(
            compareBy<org.schabi.newpipe.extractor.stream.AudioStream> { isOriginalAudio(it) }
                .thenBy { it.averageBitrate },
        )
    }

    private fun isOriginalAudio(stream: org.schabi.newpipe.extractor.stream.AudioStream): Int {
        val type = runCatching { stream.audioTrackType?.name }.getOrNull()
        return when (type) {
            "ORIGINAL" -> 2
            "DESCRIPTIVE" -> 0
            "DUBBED" -> 0
            null -> 1 // unknown - prefer over dubbed
            else -> 1
        }
    }

    /** Loads a single YouTube video as a one-track result (for podcast-style audio downloads). */
    suspend fun fetchVideo(url: String): PlaylistResult =
        withContext(Dispatchers.IO) {
            init()
            val normalizedUrl = normalizeWatchUrl(url)
            val info = StreamInfo.getInfo(ServiceList.YouTube, normalizedUrl)
            val id = videoIdFromUrl(info.url?.takeIf { it.isNotBlank() } ?: url)
            val thumb = info.thumbnails.maxByOrNull { it.width.toLong() * it.height }?.url
            val channel = cleanArtist(info.uploaderName).ifBlank { "Unknown channel" }
            val track =
                Track(
                    videoId = id,
                    url = "https://www.youtube.com/watch?v=$id",
                    title =
                        info.name
                            ?.trim()
                            .orEmpty()
                            .ifBlank { "Untitled" },
                    artist = channel,
                    durationSeconds = info.duration,
                    thumbnailUrl = thumb,
                )
            PlaylistResult(
                name = channel,
                owner = channel,
                tracks = listOf(track),
                folderName = null,
            )
        }

    fun isPlaylistUrl(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("list=") ||
            lower.contains("/playlist")
    }

    private fun normalizeWatchUrl(url: String): String {
        val trimmed = url.trim()
        val id = videoIdFromUrl(trimmed)
        if (id.isNotBlank() && id != trimmed.substringAfterLast("/") && !id.contains("/")) {
            return "https://www.youtube.com/watch?v=$id"
        }
        return when {
            trimmed.startsWith("https://music.youtube.com/", ignoreCase = true) ->
                trimmed.replaceFirst(Regex("^https://music\\.youtube\\.com/", RegexOption.IGNORE_CASE), "https://www.youtube.com/")
            trimmed.startsWith("http://music.youtube.com/", ignoreCase = true) ->
                trimmed.replaceFirst(Regex("^http://music\\.youtube\\.com/", RegexOption.IGNORE_CASE), "https://www.youtube.com/")
            else -> trimmed
        }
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
            thumbnailUrl = thumb,
        )
    }
}
