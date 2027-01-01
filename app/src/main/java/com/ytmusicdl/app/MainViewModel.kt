package com.ytmusicdl.app

import android.app.Application
import android.os.SystemClock
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class MainViewModel(
    application: Application,
) : AndroidViewModel(application) {
    @androidx.compose.runtime.Immutable
    data class UiState(
        val url: String = "",
        val loading: Boolean = false,
        val checkingDownloads: Boolean = false,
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
        val parallelDownloads: Int = DownloadSettings.DEFAULT_PARALLEL_DOWNLOADS,
        val maxParallelDownloads: Int = DownloadSettings.maxParallelDownloads(),
        val wifiOnly: Boolean = false,
    )

    private val _ui =
        MutableStateFlow(
            UiState(
                savedPlaylists = PlaylistLibrary.load(application),
                parallelDownloads = DownloadSettings.parallelDownloads(application),
                maxParallelDownloads = DownloadSettings.maxParallelDownloads(),
                wifiOnly = DownloadSettings.wifiOnly(application),
            ),
        )
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    val download: StateFlow<DownloadService.UiState> = DownloadService.state

    private val _openLibraryRequests = MutableStateFlow(0)

    /** Increments when a shortcut asks to show the saved playlists page. */
    val openLibraryRequests: StateFlow<Int> = _openLibraryRequests.asStateFlow()

    fun requestOpenLibrary() {
        _openLibraryRequests.update { it + 1 }
    }

    private val uiCacheFile: File = File(application.cacheDir, "ui_state.json")
    private var persistJob: Job? = null
    private var fetchJob: Job? = null
    private var refreshSeq: Long = 0L
    private var selectionEditVersion: Long = 0L
    private var taskId: Int = 0
    private var restored = false

    init {
        // One-time cleanup of history entries whose files were deleted externally.
        viewModelScope.launch {
            val restored =
                withContext(Dispatchers.IO) {
                    DownloadHistory.pruneMissing(getApplication())
                    // Bring back a queue that was interrupted by a process kill.
                    DownloadService.restore(getApplication())
                }
            if (restored != null && canApplyRestoredQueue(tracksEmpty = _ui.value.tracks.isEmpty(), loading = _ui.value.loading)) {
                val done = restored.items.filterValues { it.status == "DONE" }.keys
                _ui.update {
                    it.copy(
                        playlistName = restored.playlistName,
                        downloadFolder = restored.playlistName,
                        tracks = restored.tracks,
                        selected =
                            restored.tracks
                                .map { track -> track.videoId }
                                .filterNot(done::contains)
                                .toSet(),
                        downloadMode = restored.mode,
                        videoQuality = restored.videoQuality ?: it.videoQuality,
                    )
                }
                persistUiState()
            }
            if (_ui.value.tracks.isNotEmpty()) refreshDownloaded(preserveSelection = true)
        }
    }

    fun onUrlChange(value: String) {
        _ui.update { it.copy(url = value) }
    }

    fun fetch(autoDownloadFirst: Int = 0) {
        // Canonical /watch?v= or /playlist?list= works for every accepted link shape.
        val url = normalizeYouTubeLink(_ui.value.url)
        if (url.isBlank()) return
        // A new fetch supersedes any fetch or folder scan still in flight.
        fetchJob?.cancel()
        refreshSeq++

        fetchJob =
            viewModelScope.launch {
                _ui.update { it.copy(loading = true, checkingDownloads = false, error = null) }
                try {
                    val result =
                        if (MusicExtractor.isPlaylistUrl(url)) {
                            MusicExtractor.fetchPlaylist(url)
                        } else {
                            MusicExtractor.fetchVideo(url)
                        }
                    // Show tracks immediately, then scan for already-downloaded files.
                    _ui.update {
                        it.copy(
                            loading = false,
                            checkingDownloads = result.tracks.isNotEmpty(),
                            playlistName = result.name,
                            playlistOwner = result.owner,
                            downloadFolder = result.folderName,
                            tracks = result.tracks,
                            downloaded = emptySet(),
                            selected = result.tracks.map { track -> track.videoId }.toSet(),
                            error =
                                if (result.tracks.isEmpty()) {
                                    getApplication<Application>().getString(R.string.error_no_tracks)
                                } else {
                                    null
                                },
                        )
                    }
                    // A newer fetch/refresh supersedes this scan; never apply stale results.
                    val seq = ++refreshSeq
                    val editVersion = selectionEditVersion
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
                    if (seq != refreshSeq) return@launch
                    applyScanResult(downloaded, resetSelection = true, editVersion = editVersion)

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
                    if (seq != refreshSeq) return@launch
                    _ui.update { it.copy(savedPlaylists = PlaylistLibrary.load(getApplication())) }
                    persistUiState()

                    val ui = _ui.value
                    if (autoDownloadFirst > 0 &&
                        result.tracks.isNotEmpty() &&
                        canStartQueue(ui.loading, ui.checkingDownloads, download.value.running)
                    ) {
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
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    _ui.update {
                        it.copy(
                            loading = false,
                            checkingDownloads = false,
                            error = t.message ?: getApplication<Application>().getString(R.string.error_load_failed),
                        )
                    }
                }
            }
    }

    /** Opens a previously saved playlist, restoring its destination folder. */
    fun loadSavedPlaylist(saved: SavedPlaylist) {
        // Changing destination mid-queue would split files across folders, and a
        // load during a metadata fetch or folder scan would race with that work.
        val state = _ui.value
        if (!canEditPlaylist(state.loading, state.checkingDownloads, download.value.running)) return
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
    fun refreshDownloaded(preserveSelection: Boolean = false) {
        val state = _ui.value
        if (state.playlistName == null) return
        val seq = ++refreshSeq
        val editVersion = selectionEditVersion
        viewModelScope.launch {
            // Any folder scan blocks conflicting actions until it finishes.
            _ui.update { it.copy(checkingDownloads = true) }
            val downloaded =
                withContext(Dispatchers.IO) {
                    runCatching {
                        DownloadHistory.existingVideoIds(getApplication(), state.downloadFolder, state.tracks, state.downloadMode)
                    }.getOrDefault(emptySet())
                }
            if (seq != refreshSeq) return@launch
            applyScanResult(downloaded, resetSelection = !preserveSelection, editVersion = editVersion)
            persistUiState()
        }
    }

    /**
     * Applies a folder scan. If the user changed the selection while the scan was
     * running, their edits win; otherwise the selection follows what is missing.
     */
    private fun applyScanResult(
        downloaded: Set<String>,
        resetSelection: Boolean,
        editVersion: Long,
    ) {
        _ui.update { current ->
            current.copy(
                // This scan is the newest one (stale ones returned early).
                checkingDownloads = false,
                downloaded = downloaded,
                selected =
                    selectionAfterScan(
                        selected = current.selected,
                        trackIds = current.tracks.map { it.videoId }.toSet(),
                        downloaded = downloaded,
                        preserveSelection = !resetSelection,
                        editedDuringScan = editVersion != selectionEditVersion,
                    ),
            )
        }
    }

    /** Lets the user rename the playlist/folder before downloading. */
    fun setPlaylistName(name: String) {
        val current = _ui.value
        if (current.loading || current.checkingDownloads || download.value.running) return
        val clean = name.trim().ifBlank { return }
        _ui.update { state ->
            state.copy(
                playlistName = clean,
                // Keep downloads grouped under the chosen name (single-video stays folder-less).
                downloadFolder = if (state.downloadFolder != null || state.tracks.size > 1) clean else state.downloadFolder,
            )
        }
        persistUiState()
        refreshDownloaded()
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
            selectionEditVersion++
            state.copy(
                selected =
                    if (videoId in state.selected) {
                        state.selected - videoId
                    } else {
                        state.selected + videoId
                    },
            )
        }
        persistUiState()
    }

    /** Selects or deselects [ids]; downloaded tracks are never selected. */
    fun selectTracks(
        ids: Set<String>,
        select: Boolean,
    ) {
        _ui.update { state ->
            selectionEditVersion++
            val targets = ids - state.downloaded
            state.copy(selected = if (select) state.selected + targets else state.selected - targets)
        }
        persistUiState()
    }

    fun setDownloadMode(mode: DownloadMode) {
        _ui.update { it.copy(downloadMode = mode) }
        refreshDownloaded()
        persistUiState()
    }

    fun setVideoQuality(quality: String) {
        _ui.update { it.copy(videoQuality = quality) }
        persistUiState()
    }

    fun setWifiOnly(enabled: Boolean) {
        DownloadSettings.setWifiOnly(getApplication(), enabled)
        _ui.update { it.copy(wifiOnly = enabled) }
    }

    fun setParallelDownloads(value: Int) {
        val clamped = value.coerceIn(1, DownloadSettings.maxParallelDownloads())
        DownloadSettings.setParallelDownloads(getApplication(), clamped)
        _ui.update { it.copy(parallelDownloads = clamped) }
    }

    /** Starts the download service; returns how many tracks were queued. */
    fun downloadSelected(): Int {
        val state = _ui.value
        if (!canStartQueue(state.loading, state.checkingDownloads, download.value.running)) return 0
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

    fun pauseDownloads() {
        DownloadService.pause(getApplication())
    }

    fun resumeDownloads() {
        val state = _ui.value
        val downloadState = download.value
        if (!downloadState.running) return
        if (!canResumeDownload(state.loading, state.checkingDownloads, downloadState.paused)) return
        DownloadService.resume(getApplication())
    }

    fun stopDownloads() {
        if (DownloadService.isRestoredOnly()) {
            DownloadService.clearRestored(getApplication())
        } else {
            DownloadService.stop(getApplication())
        }
    }

    fun retryFailed(): Int {
        val state = _ui.value
        if (!canStartQueue(state.loading, state.checkingDownloads, download.value.running)) return 0
        val failedIds =
            download.value.items
                .filterValues {
                    it.status == DownloadService.Status.FAILED ||
                        it.status == DownloadService.Status.CANCELED
                }.keys
        val picked = state.tracks.filter { it.videoId in failedIds }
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

    /**
     * Restores the previous session only when the same task survived, i.e. the process was
     * killed by the system (standby / low memory). If the user swiped the app away or pressed
     * back, Android removes the task and the next launch gets a fresh task id, so we start clean.
     */
    fun restoreForTask(currentTaskId: Int) {
        taskId = currentTaskId
        if (restored) return
        restored = true
        val json = readSnapshot() ?: return
        val storedTaskId = json.optInt("taskId", 0)
        val savedElapsed = json.optLong("savedElapsed", 0L)
        val rebooted = savedElapsed > 0 && SystemClock.elapsedRealtime() < savedElapsed
        val sameTask = storedTaskId == 0 || storedTaskId == currentTaskId
        if (rebooted || (!sameTask && !DownloadService.state.value.running)) {
            runCatching { uiCacheFile.delete() }
            return
        }
        applySnapshot(json)
        if (_ui.value.tracks.isNotEmpty()) refreshDownloaded(preserveSelection = true)
    }

    private fun persistUiState() {
        val snapshot = _ui.value
        persistJob?.cancel()
        persistJob =
            viewModelScope.launch(Dispatchers.IO) {
                runCatching {
                    val json =
                        JSONObject().apply {
                            put("taskId", taskId)
                            put("savedElapsed", SystemClock.elapsedRealtime())
                            put("url", snapshot.url)
                            put("playlistName", snapshot.playlistName)
                            put("playlistOwner", snapshot.playlistOwner)
                            put("downloadFolder", snapshot.downloadFolder)
                            put("downloadMode", snapshot.downloadMode.name)
                            put("videoQuality", snapshot.videoQuality)
                            put("selected", JSONArray(snapshot.selected.toList()))
                            put(
                                "tracks",
                                JSONArray().apply {
                                    snapshot.tracks.forEach { track ->
                                        put(
                                            JSONObject().apply {
                                                put("videoId", track.videoId)
                                                put("url", track.url)
                                                put("title", track.title)
                                                put("artist", track.artist)
                                                put("durationSeconds", track.durationSeconds)
                                                put("thumbnailUrl", track.thumbnailUrl)
                                            },
                                        )
                                    }
                                },
                            )
                        }
                    val text = json.toString()
                    // Atomic replace: a concurrent write/read can never see half a file.
                    synchronized(uiCacheFile) {
                        val tmp = File(uiCacheFile.parentFile, "${uiCacheFile.name}.tmp")
                        tmp.writeText(text)
                        if (!tmp.renameTo(uiCacheFile)) {
                            uiCacheFile.writeText(text)
                            tmp.delete()
                        }
                    }
                }
            }
    }

    private fun readSnapshot(): JSONObject? =
        runCatching {
            if (uiCacheFile.exists()) JSONObject(uiCacheFile.readText()) else null
        }.getOrNull()

    private fun applySnapshot(json: JSONObject) {
        runCatching {
            val tracksJson = json.optJSONArray("tracks") ?: JSONArray()
            val tracks =
                buildList {
                    for (i in 0 until tracksJson.length()) {
                        val o = tracksJson.optJSONObject(i) ?: continue
                        val videoId = o.optString("videoId")
                        if (videoId.isBlank()) continue
                        add(
                            Track(
                                videoId = videoId,
                                url = o.optString("url"),
                                title = o.optString("title", "Untitled"),
                                artist = o.optString("artist", ""),
                                durationSeconds = o.optLong("durationSeconds", 0L),
                                thumbnailUrl = o.optString("thumbnailUrl").takeIf { it.isNotBlank() },
                            ),
                        )
                    }
                }
            if (tracks.isEmpty() && json.optString("url").isBlank()) return
            val selectedJson = json.optJSONArray("selected") ?: JSONArray()
            val selected =
                buildSet {
                    for (i in 0 until selectedJson.length()) {
                        val id = selectedJson.optString(i)
                        if (id.isNotBlank()) add(id)
                    }
                }
            val mode =
                runCatching { DownloadMode.valueOf(json.optString("downloadMode", "AUDIO")) }
                    .getOrDefault(DownloadMode.AUDIO)
            _ui.update {
                it.copy(
                    url = json.optString("url", it.url),
                    playlistName = json.optString("playlistName").takeIf { s -> s.isNotBlank() } ?: it.playlistName,
                    playlistOwner = json.optString("playlistOwner").takeIf { s -> s.isNotBlank() } ?: it.playlistOwner,
                    downloadFolder = if (json.has("downloadFolder")) json.optString("downloadFolder").takeIf { s -> s.isNotBlank() } else it.downloadFolder,
                    tracks = tracks,
                    selected = selected.intersect(tracks.map { t -> t.videoId }.toSet()),
                    downloadMode = mode,
                    videoQuality = json.optString("videoQuality", it.videoQuality),
                    loading = false,
                    error = null,
                )
            }
        }
    }
}
