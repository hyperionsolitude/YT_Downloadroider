package com.ytmusicdl.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainViewModel(application: Application) : AndroidViewModel(application) {

    data class UiState(
        val url: String = "",
        val loading: Boolean = false,
        val error: String? = null,
        val playlistName: String? = null,
        val tracks: List<Track> = emptyList(),
        val selected: Set<String> = emptySet(),
        val downloaded: Set<String> = emptySet()
    )

    private val _ui = MutableStateFlow(UiState())
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    val download: StateFlow<DownloadService.UiState> = DownloadService.state

    fun onUrlChange(value: String) {
        _ui.update { it.copy(url = value) }
    }

    fun fetch(autoDownloadFirst: Int = 0) {
        val url = _ui.value.url.trim()
        if (url.isBlank() || _ui.value.loading) return

        viewModelScope.launch {
            _ui.update { it.copy(loading = true, error = null) }
            try {
                val result = MusicExtractor.fetchPlaylist(url)
                val downloaded = withContext(Dispatchers.IO) {
                    runCatching {
                        DownloadHistory.existingVideoIds(getApplication(), result.name, result.tracks)
                    }.getOrDefault(emptySet())
                }
                _ui.update {
                    it.copy(
                        loading = false,
                        playlistName = result.name,
                        tracks = result.tracks,
                        downloaded = downloaded,
                        selected = result.tracks
                            .filter { track -> track.videoId !in downloaded }
                            .map { track -> track.videoId }
                            .toSet(),
                        error = if (result.tracks.isEmpty()) "No playable tracks found" else null
                    )
                }
                if (autoDownloadFirst > 0 && result.tracks.isNotEmpty()) {
                    val pending = result.tracks
                        .filter { it.videoId !in downloaded }
                        .take(autoDownloadFirst)
                    if (pending.isNotEmpty()) {
                        DownloadService.start(getApplication(), pending, result.name)
                    }
                }
            } catch (t: Throwable) {
                _ui.update {
                    it.copy(
                        loading = false,
                        error = t.message ?: "Could not load the playlist"
                    )
                }
            }
        }
    }

    /** Re-checks the current destination, e.g. after the folder was changed. */
    fun refreshDownloaded() {
        val state = _ui.value
        val name = state.playlistName ?: return
        viewModelScope.launch {
            val downloaded = withContext(Dispatchers.IO) {
                runCatching {
                    DownloadHistory.existingVideoIds(getApplication(), name, state.tracks)
                }.getOrDefault(emptySet())
            }
            _ui.update {
                it.copy(
                    downloaded = downloaded,
                    selected = it.selected - downloaded
                )
            }
        }
    }

    fun toggle(videoId: String) {
        _ui.update { state ->
            if (videoId in state.downloaded) return@update state
            state.copy(
                selected = if (videoId in state.selected) {
                    state.selected - videoId
                } else {
                    state.selected + videoId
                }
            )
        }
    }

    fun selectAll(select: Boolean) {
        _ui.update { state ->
            val selectable = state.tracks
                .filter { it.videoId !in state.downloaded }
                .map { it.videoId }
                .toSet()
            state.copy(selected = if (select) selectable else emptySet())
        }
    }

    /** Starts the download service; returns how many tracks were queued. */
    fun downloadSelected(): Int {
        val state = _ui.value
        val picked = state.tracks.filter {
            it.videoId in state.selected && it.videoId !in state.downloaded
        }
        if (picked.isNotEmpty()) {
            DownloadService.start(getApplication(), picked, state.playlistName)
        }
        return picked.size
    }
}
