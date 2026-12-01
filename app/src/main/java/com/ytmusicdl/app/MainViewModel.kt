package com.ytmusicdl.app

import android.app.Application
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainViewModel(
    application: Application,
) : AndroidViewModel(application) {
    data class UiState(
        val url: String = "",
        val loading: Boolean = false,
        val error: String? = null,
        val playlistName: String? = null,
        val playlistOwner: String? = null,
        val downloadFolder: String? = null,
        val tracks: List<Track> = emptyList(),
        val selected: Set<String> = emptySet(),
        val downloaded: Set<String> = emptySet(),
        val savedPlaylists: List<SavedPlaylist> = emptyList(),
        val downloadMode: DownloadMode = DownloadMode.AUDIO,
        val videoQuality: String = "best",
    )

    private val _ui = MutableStateFlow(UiState(savedPlaylists = PlaylistLibrary.load(application)))
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    val download: StateFlow<DownloadService.UiState> = DownloadService.state

    init {
        // One-time cleanup of history entries whose files were deleted externally.
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                DownloadHistory.pruneMissing(getApplication())
            }
        }
    }

    fun onUrlChange(value: String) {
        _ui.update { it.copy(url = value) }
    }

    fun fetch(autoDownloadFirst: Int = 0) {
        val url = _ui.value.url.trim()
        if (url.isBlank() || _ui.value.loading) return

        viewModelScope.launch {
            _ui.update { it.copy(loading = true, error = null) }
            try {
                val result =
                    if (MusicExtractor.isPlaylistUrl(url)) {
                        MusicExtractor.fetchPlaylist(url)
                    } else {
                        MusicExtractor.fetchVideo(url)
                    }
                val downloaded =
                    withContext(Dispatchers.IO) {
                        runCatching {
                            DownloadHistory.existingVideoIds(
                                getApplication(),
                                result.folderName,
                                result.tracks,
                                _ui.value.downloadMode,
                            )
                        }.getOrDefault(emptySet())
                    }
                _ui.update {
                    it.copy(
                        loading = false,
                        playlistName = result.name,
                        playlistOwner = result.owner,
                        downloadFolder = result.folderName,
                        tracks = result.tracks,
                        downloaded = downloaded,
                        selected =
                            result.tracks
                                .filter { track -> track.videoId !in downloaded }
                                .map { track -> track.videoId }
                                .toSet(),
                        error = if (result.tracks.isEmpty()) "No playable tracks found" else null,
                    )
                }

                // Remember this playlist (with the destination currently in use) so it can be
                // reopened later from the library page.
                withContext(Dispatchers.IO) {
                    val dest = DownloadSettings.currentDestination(getApplication())
                    PlaylistLibrary.save(
                        getApplication(),
                        SavedPlaylist(
                            url = url,
                            name = result.name,
                            owner = result.owner,
                            treeUri = dest.first,
                            treeName = dest.second,
                            savedAt = System.currentTimeMillis(),
                        ),
                    )
                }
                _ui.update { it.copy(savedPlaylists = PlaylistLibrary.load(getApplication())) }

                if (autoDownloadFirst > 0 && result.tracks.isNotEmpty()) {
                    val pending =
                        result.tracks
                            .filter { it.videoId !in downloaded }
                            .take(autoDownloadFirst)
                    if (pending.isNotEmpty()) {
                        DownloadService.start(
                            getApplication(),
                            pending,
                            result.folderName,
                            _ui.value.downloadMode,
                            _ui.value.videoQuality,
                        )
                    }
                }
            } catch (t: Throwable) {
                _ui.update {
                    it.copy(
                        loading = false,
                        error = t.message ?: "Could not load the link",
                    )
                }
            }
        }
    }

    /** Opens a previously saved playlist, restoring its destination folder. */
    fun loadSavedPlaylist(saved: SavedPlaylist) {
        val app = getApplication<Application>()
        DownloadSettings.setDestination(app, saved.treeUri?.toUri(), saved.treeName)
        _ui.update { it.copy(url = saved.url) }
        fetch()
    }

    fun deleteSavedPlaylist(saved: SavedPlaylist) {
        val app = getApplication<Application>()
        PlaylistLibrary.delete(app, saved.url)
        _ui.update { it.copy(savedPlaylists = PlaylistLibrary.load(app)) }
    }

    /** Re-checks the current destination, e.g. after the folder was changed. */
    fun refreshDownloaded() {
        val state = _ui.value
        if (state.playlistName == null) return
        viewModelScope.launch {
            val downloaded =
                withContext(Dispatchers.IO) {
                    runCatching {
                        DownloadHistory.existingVideoIds(getApplication(), state.downloadFolder, state.tracks, state.downloadMode)
                    }.getOrDefault(emptySet())
                }
            _ui.update {
                it.copy(
                    downloaded = downloaded,
                    selected =
                        it.tracks
                            .filter { track -> track.videoId !in downloaded }
                            .map { track -> track.videoId }
                            .toSet(),
                )
            }
        }
    }

    /** Persists a new destination for an already-saved playlist. */
    fun updateSavedDestination(
        url: String,
        treeUri: String?,
        treeName: String?,
    ) {
        val app = getApplication<Application>()
        PlaylistLibrary.updateDestination(app, url, treeUri, treeName)
        _ui.update { it.copy(savedPlaylists = PlaylistLibrary.load(app)) }
    }

    fun toggle(videoId: String) {
        _ui.update { state ->
            if (videoId in state.downloaded) return@update state
            state.copy(
                selected =
                    if (videoId in state.selected) {
                        state.selected - videoId
                    } else {
                        state.selected + videoId
                    },
            )
        }
    }

    fun selectAll(select: Boolean) {
        _ui.update { state ->
            val selectable =
                state.tracks
                    .filter { it.videoId !in state.downloaded }
                    .map { it.videoId }
                    .toSet()
            state.copy(selected = if (select) selectable else emptySet())
        }
    }

    fun setDownloadMode(mode: DownloadMode) {
        _ui.update { it.copy(downloadMode = mode) }
        refreshDownloaded()
    }

    fun setVideoQuality(quality: String) {
        _ui.update { it.copy(videoQuality = quality) }
    }

    /** Starts the download service; returns how many tracks were queued. */
    fun downloadSelected(): Int {
        val state = _ui.value
        val picked =
            state.tracks.filter {
                it.videoId in state.selected && it.videoId !in state.downloaded
            }
        if (picked.isNotEmpty()) {
            DownloadService.start(
                getApplication(),
                picked,
                state.downloadFolder,
                state.downloadMode,
                state.videoQuality,
            )
        }
        return picked.size
    }
}
