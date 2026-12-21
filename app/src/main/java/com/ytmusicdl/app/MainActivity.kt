package com.ytmusicdl.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import kotlinx.coroutines.launch
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        // Same task id means the process died by system kill; a new task means the user
        // swiped the app away or pressed back, so the old session is dropped.
        viewModel.restoreForTask(taskId)
        enableEdgeToEdge()
        setContent {
            AppTheme {
                MainScreen(viewModel)
            }
        }

        // Only handle on fresh launch; on config changes the ViewModel already holds state.
        if (savedInstanceState == null) {
            handleIncomingIntent(intent)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val url =
            intent.getStringExtra("playlist")?.takeIf { looksLikeYouTubeUrl(it) }
                ?: intent.dataString?.takeIf { looksLikeYouTubeUrl(it) }
                ?: intent.getStringExtra(Intent.EXTRA_TEXT)?.let { extractYouTubeUrl(it) }
                ?: return
        viewModel.onUrlChange(url)
        // Cap auto-download so an external intent cannot queue an unbounded batch.
        viewModel.fetch(autoDownloadFirst = intent.getIntExtra("autodownload", 0).coerceIn(0, 50))
    }
}

@Composable
private fun AppTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val colors =
        if (dark) {
            darkColorScheme(
                primary = Color(0xFFFF8A80),
                onPrimary = Color(0xFF5F0000),
                primaryContainer = Color(0xFF93000A),
                onPrimaryContainer = Color(0xFFFFDAD6),
                secondary = Color(0xFFFFB4A8),
                onSecondary = Color(0xFF5F0000),
                secondaryContainer = Color(0xFF93000A),
                onSecondaryContainer = Color(0xFFFFDAD6),
            )
        } else {
            lightColorScheme(
                primary = Color(0xFFC62828),
                onPrimary = Color.White,
                primaryContainer = Color(0xFFFFDAD6),
                onPrimaryContainer = Color(0xFF410002),
                secondary = Color(0xFFD32F2F),
                onSecondary = Color.White,
                secondaryContainer = Color(0xFFFFDAD6),
                onSecondaryContainer = Color(0xFF410002),
            )
        }
    MaterialTheme(colorScheme = colors, content = content)
}

@OptIn(ExperimentalMaterial3Api::class)
@Suppress("LongMethod")
@Composable
private fun MainScreen(viewModel: MainViewModel) {
    val state by viewModel.ui.collectAsStateWithLifecycle()
    val download by viewModel.download.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(pageCount = { 2 })
    val context = LocalContext.current

    // Back from the saved-playlists page returns to the main page instead of
    // leaving the app.
    BackHandler(enabled = pagerState.currentPage != 0) {
        scope.launch { pagerState.animateScrollToPage(0) }
    }

    var destination by remember {
        mutableStateOf(DownloadSettings.displayPath(context, state.downloadFolder))
    }
    var customDestination by remember {
        mutableStateOf(DownloadSettings.treeUri(context) != null)
    }
    var showRename by remember { mutableStateOf(false) }
    var renameValue by remember { mutableStateOf("") }
    var showAbout by remember { mutableStateOf(false) }

    val folderLauncher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocumentTree(),
        ) { uri ->
            if (uri != null) {
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    )
                }
                val name = DownloadSettings.resolveFolderName(context, uri) ?: "Selected folder"
                DownloadSettings.setDestination(context, uri, name)
                destination = DownloadSettings.displayPath(context, state.downloadFolder)
                customDestination = true
                viewModel.refreshDownloaded()
                if (state.url.isNotBlank()) {
                    viewModel.updateSavedDestination(state.url, uri.toString(), name)
                }
            }
        }

    LaunchedEffect(state.playlistName, state.downloadFolder) {
        destination = DownloadSettings.displayPath(context, state.downloadFolder)
    }

    // Re-check the folder so finished/paused tracks become "downloaded" in the list.
    var wasRunning by remember { mutableStateOf(false) }
    LaunchedEffect(download.running, download.paused, download.finished) {
        val ended = wasRunning && !download.running
        val progressWhileRunning = download.running && download.finished > 0
        if (ended || download.paused) {
            viewModel.refreshDownloaded(preserveSelection = true)
        } else if (progressWhileRunning) {
            viewModel.refreshDownloaded(preserveSelection = true)
        }
        wasRunning = download.running
    }

    val permissionLauncher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions(),
        ) { }

    LaunchedEffect(Unit) {
        val needed =
            buildList {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    add(Manifest.permission.POST_NOTIFICATIONS)
                    add(Manifest.permission.READ_MEDIA_AUDIO)
                    add(Manifest.permission.READ_MEDIA_VIDEO)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    add(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                }
                if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
                    add(Manifest.permission.READ_EXTERNAL_STORAGE)
                }
                if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
                    add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                }
            }
        if (needed.isNotEmpty()) permissionLauncher.launch(needed.toTypedArray())
    }

    Scaffold(
        topBar = {
            MainTopBar(
                page = pagerState.currentPage,
                onPageChange = { target -> scope.launch { pagerState.animateScrollToPage(target) } },
                onAbout = { showAbout = true },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (pagerState.currentPage == 0 && state.tracks.isNotEmpty()) {
                // Download progress updates this scope often; avoid re-filtering the
                // whole playlist and hitting the filesystem on every update.
                val selectedTracks =
                    remember(state.tracks, state.selected, state.downloaded) {
                        state.tracks.filter {
                            it.videoId in state.selected && it.videoId !in state.downloaded
                        }
                    }
                val neededBytes =
                    remember(selectedTracks, state.downloadMode, state.videoQuality) {
                        selectedTracks.sumOf {
                            DownloadSettings.estimateBytes(it.durationSeconds, state.downloadMode, state.videoQuality)
                        }
                    }
                val space = remember(state.downloadFolder, destination) { DownloadSettings.destinationSpace(context) }
                DownloadBar(
                    selectedCount = selectedTracks.size,
                    neededBytes = neededBytes,
                    freeBytes = space.freeBytes,
                    totalBytes = space.totalBytes,
                    destination = destination,
                    download = download,
                    downloadMode = state.downloadMode,
                    videoQuality = state.videoQuality,
                    parallelDownloads = state.parallelDownloads,
                    maxParallelDownloads = state.maxParallelDownloads,
                    onModeChange = viewModel::setDownloadMode,
                    onQualityChange = viewModel::setVideoQuality,
                    onParallelDownloadsChange = viewModel::setParallelDownloads,
                    onDownload = {
                        val count = viewModel.downloadSelected()
                        if (count > 0) {
                            scope.launch {
                                snackbarHostState.showSnackbar("Queued $count track(s). Saving to $destination")
                            }
                        }
                    },
                    onRetryFailed = {
                        val count = viewModel.retryFailed()
                        if (count > 0) {
                            scope.launch { snackbarHostState.showSnackbar("Retrying $count track(s)") }
                        }
                    },
                    onPause = viewModel::pauseDownloads,
                    onResume = viewModel::resumeDownloads,
                    onStop = viewModel::stopDownloads,
                )
            }
        },
    ) { innerPadding ->
        if (showAbout) {
            AboutDialog(
                context = context,
                onDismiss = { showAbout = false },
            )
        }
        HorizontalPager(
            state = pagerState,
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
        ) { page ->
            when (page) {
                0 ->
                    Column(modifier = Modifier.fillMaxSize()) {
                        Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                            OutlinedTextField(
                                value = state.url,
                                onValueChange = viewModel::onUrlChange,
                                label = { Text("YouTube playlist or video link") },
                                placeholder = { Text("Playlist or video URL (audio only)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                                trailingIcon = {
                                    if (state.url.isNotEmpty()) {
                                        IconButton(onClick = { viewModel.onUrlChange("") }) {
                                            Icon(Icons.Default.Clear, contentDescription = "Clear")
                                        }
                                    }
                                },
                            )

                            Spacer(Modifier.height(8.dp))

                            Button(
                                onClick = viewModel::fetch,
                                enabled = !state.loading && state.url.isNotBlank(),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(Icons.Default.Search, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text(if (state.loading) "Loading…" else "Fetch link")
                            }

                            if (state.loading) {
                                Spacer(Modifier.height(8.dp))
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }

                            state.error?.let { message ->
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    text = message,
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }

                            Spacer(Modifier.height(8.dp))

                            DestinationRow(
                                destination = destination,
                                custom = customDestination,
                                onPick = { folderLauncher.launch(null) },
                                onReset = {
                                    DownloadSettings.setDestination(context, null, null)
                                    destination = DownloadSettings.displayPath(context, state.downloadFolder)
                                    customDestination = false
                                    viewModel.refreshDownloaded()
                                    if (state.url.isNotBlank()) {
                                        viewModel.updateSavedDestination(state.url, null, null)
                                    }
                                },
                            )
                        }

                        if (state.tracks.isNotEmpty()) {
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = state.playlistName ?: "Playlist",
                                            style = MaterialTheme.typography.titleMedium,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        IconButton(
                                            onClick = {
                                                renameValue = state.playlistName.orEmpty()
                                                showRename = true
                                            },
                                        ) {
                                            Icon(
                                                Icons.Default.Edit,
                                                contentDescription = "Rename playlist",
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    }
                                    val selectedDuration =
                                        state.tracks
                                            .asSequence()
                                            .filter { it.videoId in state.selected }
                                            .map { it.durationSeconds }
                                            .filter { it > 0 }
                                            .sum()
                                    Text(
                                        text =
                                            buildString {
                                                append("${state.tracks.size} tracks • ${state.selected.size} selected")
                                                if (selectedDuration > 0) append(" • ${formatDuration(selectedDuration)}")
                                                if (state.checkingDownloads) {
                                                    append(" • checking already downloaded files…")
                                                } else {
                                                    append(" • ${state.downloaded.size} already downloaded")
                                                }
                                            },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                val selectable = state.tracks.count { it.videoId !in state.downloaded }
                                TextButton(onClick = {
                                    viewModel.selectAll(
                                        state.selected.size != selectable || selectable == 0,
                                    )
                                }) {
                                    Text(
                                        if (state.selected.size == selectable && selectable > 0) {
                                            "Clear"
                                        } else {
                                            "Select all"
                                        },
                                    )
                                }
                            }
                        }

                        Box(modifier = Modifier.weight(1f)) {
                            if (state.tracks.isEmpty() && !state.loading) {
                                Text(
                                    text = "Paste a YouTube playlist or video link and tap Fetch.\nDownloads are saved to the folder above with title, artist and cover art.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier =
                                        Modifier
                                            .align(Alignment.TopCenter)
                                            .padding(horizontal = 24.dp, vertical = 32.dp),
                                )
                            }

                            LazyColumn(contentPadding = PaddingValues(bottom = 8.dp)) {
                                items(state.tracks, key = { it.videoId }) { track ->
                                    TrackRow(
                                        track = track,
                                        selected = track.videoId in state.selected,
                                        downloaded = track.videoId in state.downloaded,
                                        progress = download.items[track.videoId]?.takeIf { it.mode == state.downloadMode },
                                        onToggle = { viewModel.toggle(track.videoId) },
                                    )
                                }
                            }
                        }

                        if (showRename) {
                            AlertDialog(
                                onDismissRequest = { showRename = false },
                                title = { Text("Playlist name") },
                                text = {
                                    OutlinedTextField(
                                        value = renameValue,
                                        onValueChange = { renameValue = it },
                                        singleLine = true,
                                        label = { Text("Name used for the download folder") },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                },
                                confirmButton = {
                                    TextButton(
                                        onClick = {
                                            viewModel.setPlaylistName(renameValue)
                                            showRename = false
                                        },
                                    ) { Text("Save") }
                                },
                                dismissButton = {
                                    TextButton(onClick = { showRename = false }) { Text("Cancel") }
                                },
                            )
                        }
                    } // page 0 column
                1 ->
                    LibraryPage(
                        saved = state.savedPlaylists,
                        onLoad = { saved ->
                            viewModel.loadSavedPlaylist(saved)
                            scope.launch { pagerState.animateScrollToPage(0) }
                        },
                        onDelete = { viewModel.deleteSavedPlaylist(it) },
                    )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainTopBar(
    page: Int,
    onPageChange: (Int) -> Unit,
    onAbout: () -> Unit,
) {
    TopAppBar(
        title = {
            Text(
                if (page == 0) "YT Music DL" else "Saved playlists",
                fontWeight = FontWeight.SemiBold,
            )
        },
        navigationIcon = {
            if (page == 1) {
                IconButton(onClick = { onPageChange(0) }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
            }
        },
        actions = {
            if (page == 0) {
                IconButton(onClick = { onPageChange(1) }) {
                    Icon(painterResource(R.drawable.ic_library_music), contentDescription = "Saved playlists")
                }
            }
            IconButton(onClick = onAbout) {
                Icon(Icons.Default.Info, contentDescription = "About and privacy")
            }
        },
        colors =
            TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.surface,
                titleContentColor = MaterialTheme.colorScheme.onSurface,
            ),
    )
}

@Suppress("DEPRECATION")
@Composable
private fun AboutDialog(
    context: Context,
    onDismiss: () -> Unit,
) {
    val version =
        remember(context) {
            runCatching {
                context.packageManager.getPackageInfo(context.packageName, 0).versionName
            }.getOrNull().orEmpty()
        }
    val policyUrl =
        "https://github.com/hyperionsolitude/YT_Downloadroider/blob/main/docs/play/privacy-policy.md"
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("About YT Music DL") },
        text = {
            Column {
                Text("Version ${version.ifBlank { "unknown" }}")
                Spacer(Modifier.height(8.dp))
                Text(
                    "Downloads YouTube / YouTube Music links to your device. " +
                        "No ads, no account, no tracking.",
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Your playlists, settings and download history stay on this device. " +
                        "The app only contacts YouTube/Google servers to fetch the content you request.",
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Only download content you have the right to download.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, policyUrl.toUri()))
                    }
                },
            ) { Text("Privacy policy") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
}

@Composable
private fun LibraryPage(
    saved: List<SavedPlaylist>,
    onLoad: (SavedPlaylist) -> Unit,
    onDelete: (SavedPlaylist) -> Unit,
) {
    val context = LocalContext.current
    if (saved.isEmpty()) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "No saved playlists yet.\nFetch a playlist and it will appear here.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(saved, key = { it.url }) { sp ->
            Card(
                onClick = { onLoad(sp) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = sp.label,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = sp.url,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val folder = if (MusicExtractor.isPlaylistUrl(sp.url)) sp.name else null
                        Text(
                            text = "Save to: ${DownloadSettings.displayPath(context, folder, sp.treeUri?.toUri(), sp.treeName)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(onClick = { onDelete(sp) }) {
                        Icon(Icons.Default.Delete, contentDescription = "Remove")
                    }
                }
            }
        }
    }
}

@Composable
private fun DestinationRow(
    destination: String,
    custom: Boolean,
    onPick: () -> Unit,
    onReset: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Save to",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = destination,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        TextButton(onClick = onPick) { Text("Change") }
        if (custom) {
            TextButton(onClick = onReset) { Text("Reset") }
        }
    }
}

@Composable
private fun TrackRow(
    track: Track,
    selected: Boolean,
    downloaded: Boolean,
    progress: DownloadService.ItemProgress?,
    onToggle: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(enabled = !downloaded, onClick = onToggle)
                .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.size(48.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (downloaded) {
                // Same 48dp slot as the normal checkbox so thumbnails always line up.
                Checkbox(
                    checked = false,
                    onCheckedChange = null,
                    enabled = false,
                )
            } else {
                Checkbox(
                    checked = selected,
                    onCheckedChange = { onToggle() },
                )
            }
        }

        AsyncImage(
            model = track.thumbnailUrl,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier =
                Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(8.dp)),
        )

        Spacer(Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${track.artist.ifBlank { "Unknown artist" }} • ${formatDuration(track.durationSeconds)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (progress?.status == DownloadService.Status.FAILED ||
                progress?.status == DownloadService.Status.UNAVAILABLE ||
                progress?.status == DownloadService.Status.CANCELED
            ) {
                Text(
                    text = progress.message ?: "Download failed",
                    style = MaterialTheme.typography.labelSmall,
                    color =
                        when (progress.status) {
                            DownloadService.Status.UNAVAILABLE,
                            DownloadService.Status.CANCELED,
                            -> MaterialTheme.colorScheme.onSurfaceVariant
                            else -> MaterialTheme.colorScheme.error
                        },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Spacer(Modifier.width(8.dp))

        when {
            progress?.status == DownloadService.Status.RUNNING ->
                CircularProgressIndicator(
                    progress = { progress.progress },
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(22.dp),
                )
            progress?.status == DownloadService.Status.PAUSED ->
                Text(
                    text = "Paused",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            progress?.status == DownloadService.Status.DONE || (progress == null && downloaded) ->
                Icon(
                    Icons.Default.CheckCircle,
                    contentDescription = "Downloaded",
                    tint = Color(0xFF2E7D32),
                    modifier = Modifier.size(22.dp),
                )
            progress?.status == DownloadService.Status.FAILED ->
                Icon(
                    painterResource(R.drawable.ic_error_outline),
                    contentDescription = "Failed",
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(22.dp),
                )
            progress?.status == DownloadService.Status.UNAVAILABLE ->
                Icon(
                    painterResource(R.drawable.ic_block),
                    contentDescription = "Unavailable",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp),
                )
            progress?.status == DownloadService.Status.CANCELED ->
                Text(
                    text = "Stopped",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            progress?.status == DownloadService.Status.QUEUED ->
                Text(
                    text = "Queued",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            else -> Unit
        }
    }
}

@Composable
private fun DownloadBar(
    selectedCount: Int,
    neededBytes: Long,
    freeBytes: Long,
    totalBytes: Long,
    destination: String,
    download: DownloadService.UiState,
    downloadMode: DownloadMode,
    videoQuality: String,
    parallelDownloads: Int,
    maxParallelDownloads: Int,
    onModeChange: (DownloadMode) -> Unit,
    onQualityChange: (String) -> Unit,
    onParallelDownloadsChange: (Int) -> Unit,
    onDownload: () -> Unit,
    onRetryFailed: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
) {
    val enoughSpace = freeBytes <= 0L || neededBytes <= freeBytes

    Surface(tonalElevation = 3.dp) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(16.dp),
        ) {
            if (download.running) {
                DownloadRunningControls(
                    download = download,
                    onPause = onPause,
                    onResume = onResume,
                    onStop = onStop,
                )
            } else {
                Text(
                    text = "Format",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = downloadMode == DownloadMode.AUDIO,
                        onClick = { onModeChange(DownloadMode.AUDIO) },
                        label = { Text("Audio only") },
                    )
                    FilterChip(
                        selected = downloadMode == DownloadMode.VIDEO,
                        onClick = { onModeChange(DownloadMode.VIDEO) },
                        label = { Text("Video") },
                    )
                }
                if (downloadMode == DownloadMode.VIDEO) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Quality (progressive video+audio)",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        listOf("best", "720p", "480p", "360p", "240p", "144p").forEach { q ->
                            FilterChip(
                                selected = videoQuality == q,
                                onClick = { onQualityChange(q) },
                                label = { Text(if (q == "best") "Best" else q) },
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Simultaneous downloads: $parallelDownloads",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(
                        onClick = { onParallelDownloadsChange(parallelDownloads - 1) },
                        enabled = parallelDownloads > 1,
                    ) { Text("-") }
                    OutlinedButton(
                        onClick = { onParallelDownloadsChange(parallelDownloads + 1) },
                        enabled = parallelDownloads < maxParallelDownloads,
                    ) { Text("+") }
                }
                Text(
                    text = "Max $maxParallelDownloads (based on device cores)",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text =
                        if (selectedCount > 0) {
                            "$selectedCount selected • ~${formatBytes(neededBytes)} needed"
                        } else {
                            "Nothing selected"
                        },
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text =
                        buildString {
                            append(destination)
                            if (totalBytes > 0) {
                                append(" • ")
                                append(formatBytes(freeBytes))
                                append(" free of ")
                                append(formatBytes(totalBytes))
                            }
                        },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!enoughSpace) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Not enough free space for the selected tracks",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(
                        onClick = onDownload,
                        enabled = selectedCount > 0 && enoughSpace && !download.running,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(painterResource(R.drawable.ic_download), contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Download $selectedCount track(s)")
                    }
                }
                val failedCount = download.items.values.count { it.status == DownloadService.Status.FAILED || it.status == DownloadService.Status.CANCELED }
                if (failedCount > 0) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = onRetryFailed, enabled = !download.running, modifier = Modifier.fillMaxWidth()) {
                        Text("Retry failed/stopped ($failedCount)")
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadRunningControls(
    download: DownloadService.UiState,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
) {
    val statusLabel = if (download.paused) "Paused" else "Downloading"
    val failed = download.items.values.count { it.status == DownloadService.Status.FAILED }
    Text(
        text =
            if (download.total > 0) {
                buildString {
                    append("$statusLabel • ${download.finished}/${download.total} done")
                    if (failed > 0) append(" • $failed failed")
                }
            } else {
                "$statusLabel…"
            },
        style = MaterialTheme.typography.bodySmall,
    )
    download.current?.takeIf { it.isNotBlank() }?.let { current ->
        Spacer(Modifier.height(4.dp))
        Text(
            text = current,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    Spacer(Modifier.height(6.dp))
    LinearProgressIndicator(
        modifier = Modifier.fillMaxWidth(),
        progress = {
            if (download.total > 0) {
                val partial =
                    download.items.values
                        .filter {
                            it.status == DownloadService.Status.RUNNING ||
                                it.status == DownloadService.Status.PAUSED
                        }.sumOf { it.progress.toDouble() }
                ((download.finished + partial) / download.total).toFloat().coerceIn(0f, 1f)
            } else {
                0f
            }
        },
    )
    Spacer(Modifier.height(12.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton(onClick = if (download.paused) onResume else onPause, modifier = Modifier.weight(1f)) {
            Text(if (download.paused) "Resume" else "Pause")
        }
        Button(onClick = onStop, modifier = Modifier.weight(1f)) { Text("Stop") }
    }
    Spacer(Modifier.height(4.dp))
    Text(
        text = "Stop clears incomplete temp files (downloaded files stay).",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0) return "0 MB"
    val kb = 1024.0
    val mb = kb * 1024
    val gb = mb * 1024
    return when {
        bytes >= gb -> String.format(Locale.US, "%.1f GB", bytes / gb)
        bytes >= mb -> String.format(Locale.US, "%.1f MB", bytes / mb)
        else -> String.format(Locale.US, "%.0f KB", bytes / kb)
    }
}

private fun formatDuration(seconds: Long): String {
    if (seconds <= 0) return "--:--"
    val minutes = seconds / 60
    val remaining = seconds % 60
    return String.format(Locale.US, "%d:%02d", minutes, remaining)
}
