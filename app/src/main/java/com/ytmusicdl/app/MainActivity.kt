package com.ytmusicdl.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
            var themeMode by remember { mutableStateOf(DownloadSettings.themeMode(this@MainActivity)) }
            AppTheme(themeMode = themeMode) {
                MainScreen(
                    viewModel = viewModel,
                    themeMode = themeMode,
                    onThemeModeChange = {
                        themeMode = it
                        DownloadSettings.setThemeMode(this@MainActivity, it)
                    },
                )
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
        // Manifest shortcuts deliver the extra as a String; adb can send either.
        val openLibrary =
            intent.getBooleanExtra("open_library", false) ||
                intent.getStringExtra("open_library")?.toBoolean() == true
        if (openLibrary) {
            viewModel.requestOpenLibrary()
            return
        }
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
private fun AppTheme(
    themeMode: ThemeMode,
    content: @Composable () -> Unit,
) {
    val systemDark = isSystemInDarkTheme()
    val dark =
        when (themeMode) {
            ThemeMode.LIGHT -> false
            ThemeMode.DARK -> true
            ThemeMode.SYSTEM -> systemDark
        }
    val colors =
        remember(dark) {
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
        }
    MaterialTheme(colorScheme = colors, content = content)
}

@OptIn(ExperimentalMaterial3Api::class)
@Suppress("LongMethod")
@Composable
private fun MainScreen(
    viewModel: MainViewModel,
    themeMode: ThemeMode,
    onThemeModeChange: (ThemeMode) -> Unit,
) {
    val state by viewModel.ui.collectAsStateWithLifecycle()
    val download by viewModel.download.collectAsStateWithLifecycle()
    val canConfigure =
        canEditPlaylist(
            loading = state.loading,
            checkingDownloads = state.checkingDownloads,
            running = download.running,
        )

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(pageCount = { 2 })
    val context = LocalContext.current

    // Back from the saved-playlists page returns to the main page instead of
    // leaving the app.
    BackHandler(enabled = pagerState.currentPage != 0) {
        scope.launch { pagerState.animateScrollToPage(0) }
    }

    // Launcher shortcut opens the saved playlists directly.
    val openLibrary by viewModel.openLibraryRequests.collectAsStateWithLifecycle()
    LaunchedEffect(openLibrary) {
        if (openLibrary > 0) pagerState.animateScrollToPage(1)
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
    var filterQuery by remember { mutableStateOf("") }
    val visibleTracks = remember(state.tracks, filterQuery) { filterTracks(state.tracks, filterQuery) }
    LaunchedEffect(state.tracks) { filterQuery = "" }

    // Resolved here (not inside the picker callback) so it follows configuration changes.
    val selectedFolderFallback = stringResource(R.string.fallback_selected_folder)
    val openFailedMessage = stringResource(R.string.open_failed)

    val folderLauncher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocumentTree(),
        ) { uri ->
            if (uri != null && canConfigure) {
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    )
                }
                val name = DownloadSettings.resolveFolderName(context, uri) ?: selectedFolderFallback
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
        customDestination = DownloadSettings.treeUri(context) != null
    }

    // Re-check the folder so finished/paused tracks become "downloaded" in the list.
    var wasRunning by remember { mutableStateOf(false) }
    var lastRefreshAt by remember { mutableLongStateOf(0L) }
    LaunchedEffect(download.running, download.paused, download.finished) {
        val ended = wasRunning && !download.running
        val now = SystemClock.elapsedRealtime()
        // One media scan per finished track is wasteful for large playlists.
        val throttled = now - lastRefreshAt < 5_000L
        if (ended || download.paused) {
            lastRefreshAt = now
            viewModel.refreshDownloaded(preserveSelection = true)
        } else if (download.running && download.finished > 0 && !throttled) {
            lastRefreshAt = now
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
            // Keep the queue controls visible even when a restored queue has no
            // playlist in the UI (e.g. after the app was force-stopped).
            if (pagerState.currentPage == 0 && (state.tracks.isNotEmpty() || download.running)) {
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
                    wifiOnly = state.wifiOnly,
                    loading = state.loading,
                    checkingDownloads = state.checkingDownloads,
                    onModeChange = viewModel::setDownloadMode,
                    onQualityChange = viewModel::setVideoQuality,
                    onParallelDownloadsChange = viewModel::setParallelDownloads,
                    onWifiOnlyChange = viewModel::setWifiOnly,
                    onDownload = {
                        val count = viewModel.downloadSelected()
                        if (count > 0) {
                            scope.launch {
                                snackbarHostState.showSnackbar(
                                    context.resources.getQuantityString(
                                        R.plurals.snackbar_queued,
                                        count,
                                        count,
                                        destination,
                                    ),
                                )
                            }
                        }
                    },
                    onRetryFailed = {
                        val count = viewModel.retryFailed()
                        if (count > 0) {
                            scope.launch {
                                snackbarHostState.showSnackbar(
                                    context.resources.getQuantityString(R.plurals.snackbar_retrying, count, count),
                                )
                            }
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
                themeMode = themeMode,
                onThemeModeChange = onThemeModeChange,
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
                            LinkInputSection(
                                url = state.url,
                                loading = state.loading,
                                error = state.error,
                                onUrlChange = viewModel::onUrlChange,
                                onClear = { viewModel.onUrlChange("") },
                                onFetch = { viewModel.fetch() },
                            )

                            Spacer(Modifier.height(8.dp))

                            DestinationRow(
                                destination = destination,
                                custom = customDestination,
                                enabled = canConfigure,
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
                                            text = state.playlistName ?: stringResource(R.string.fallback_playlist_name),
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
                                            enabled = canConfigure,
                                        ) {
                                            Icon(
                                                Icons.Default.Edit,
                                                contentDescription = stringResource(R.string.action_rename_playlist),
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                        IconButton(
                                            onClick = { viewModel.refreshDownloaded() },
                                            enabled = canConfigure,
                                        ) {
                                            Icon(
                                                Icons.Default.Refresh,
                                                contentDescription = stringResource(R.string.action_recheck),
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    }
                                    state.playlistOwner
                                        ?.takeIf { it != state.playlistName }
                                        ?.let { owner ->
                                            Text(
                                                text = stringResource(R.string.playlist_by, owner),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    val selectedDuration =
                                        state.tracks
                                            .asSequence()
                                            .filter { it.videoId in state.selected }
                                            .map { it.durationSeconds }
                                            .filter { it > 0 }
                                            .sum()
                                    val summary =
                                        pluralStringResource(
                                            R.plurals.playlist_summary_tracks,
                                            state.tracks.size,
                                            state.tracks.size,
                                            state.selected.size,
                                        )
                                    val withDuration =
                                        if (selectedDuration > 0) {
                                            stringResource(
                                                R.string.playlist_summary_with_duration,
                                                summary,
                                                formatDuration(selectedDuration),
                                            )
                                        } else {
                                            summary
                                        }
                                    Text(
                                        text =
                                            if (state.checkingDownloads) {
                                                stringResource(R.string.playlist_summary_checking, withDuration)
                                            } else {
                                                stringResource(
                                                    R.string.playlist_summary_downloaded,
                                                    withDuration,
                                                    state.downloaded.size,
                                                )
                                            },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                val allSelected =
                                    allSelectableSelected(visibleTracks, state.selected, state.downloaded)
                                TextButton(onClick = {
                                    viewModel.selectTracks(
                                        visibleTracks.map { it.videoId }.toSet(),
                                        !allSelected,
                                    )
                                }) {
                                    Text(
                                        if (allSelected) {
                                            stringResource(R.string.action_clear)
                                        } else {
                                            stringResource(R.string.action_select_all)
                                        },
                                    )
                                }
                            }
                        }

                        Box(modifier = Modifier.weight(1f)) {
                            if (state.tracks.isEmpty() && !state.loading) {
                                Text(
                                    text = stringResource(R.string.empty_main),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier =
                                        Modifier
                                            .align(Alignment.TopCenter)
                                            .padding(horizontal = 24.dp, vertical = 32.dp),
                                )
                            } else {
                                TrackListSection(
                                    tracks = visibleTracks,
                                    query = filterQuery,
                                    onQueryChange = { filterQuery = it },
                                    showFilter = state.tracks.size > 8,
                                    selected = state.selected,
                                    downloaded = state.downloaded,
                                    download = download,
                                    mode = state.downloadMode,
                                    onToggle = viewModel::toggle,
                                    onOpen = { track ->
                                        scope.launch {
                                            val uri =
                                                withContext(Dispatchers.IO) {
                                                    DownloadHistory.resolveFileUri(
                                                        context,
                                                        track.videoId,
                                                        state.downloadMode,
                                                        state.playlistName,
                                                    )
                                                }
                                            if (uri == null) {
                                                snackbarHostState.showSnackbar(openFailedMessage)
                                                return@launch
                                            }
                                            val mime =
                                                withContext(Dispatchers.IO) {
                                                    context.contentResolver.getType(uri) ?: "*/*"
                                                }
                                            val intent =
                                                Intent(Intent.ACTION_VIEW).apply {
                                                    setDataAndType(uri, mime)
                                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                }
                                            if (runCatching { context.startActivity(intent) }.isFailure) {
                                                snackbarHostState.showSnackbar(openFailedMessage)
                                            }
                                        }
                                    },
                                )
                            }
                        }

                        if (showRename) {
                            RenameDialog(
                                value = renameValue,
                                onValueChange = { renameValue = it },
                                onSave = {
                                    viewModel.setPlaylistName(renameValue)
                                    showRename = false
                                },
                                onDismiss = { showRename = false },
                            )
                        }
                    } // page 0 column
                1 ->
                    LibraryPage(
                        saved = state.savedPlaylists,
                        loadEnabled = canConfigure,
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

@Composable
private fun LinkInputSection(
    url: String,
    loading: Boolean,
    error: String?,
    onUrlChange: (String) -> Unit,
    onClear: () -> Unit,
    onFetch: () -> Unit,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    OutlinedTextField(
        value = url,
        onValueChange = onUrlChange,
        label = { Text(stringResource(R.string.label_link)) },
        placeholder = { Text(stringResource(R.string.hint_link)) },
        singleLine = true,
        keyboardOptions =
            KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Go,
                autoCorrectEnabled = false,
            ),
        keyboardActions =
            KeyboardActions(
                onGo = {
                    if (!loading && url.isNotBlank()) {
                        keyboard?.hide()
                        onFetch()
                    }
                },
            ),
        modifier = Modifier.fillMaxWidth(),
        trailingIcon = {
            if (url.isNotEmpty()) {
                IconButton(onClick = onClear) {
                    Icon(Icons.Default.Clear, contentDescription = stringResource(R.string.action_clear))
                }
            }
        },
    )

    Spacer(Modifier.height(8.dp))

    Button(
        onClick = {
            keyboard?.hide()
            onFetch()
        },
        enabled = !loading && url.isNotBlank(),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(Icons.Default.Search, contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text(if (loading) stringResource(R.string.action_loading) else stringResource(R.string.action_fetch))
    }

    if (loading) {
        Spacer(Modifier.height(8.dp))
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    }

    error?.let { message ->
        Spacer(Modifier.height(8.dp))
        Text(
            text = message,
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun RenameDialog(
    value: String,
    onValueChange: (String) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.dialog_rename_title)) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                label = { Text(stringResource(R.string.label_folder_name)) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onSave() }),
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = onSave) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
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
                if (page == 0) stringResource(R.string.app_name) else stringResource(R.string.title_saved_playlists),
                fontWeight = FontWeight.SemiBold,
            )
        },
        navigationIcon = {
            if (page == 1) {
                IconButton(onClick = { onPageChange(0) }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                }
            }
        },
        actions = {
            if (page == 0) {
                IconButton(onClick = { onPageChange(1) }) {
                    Icon(painterResource(R.drawable.ic_library_music), contentDescription = stringResource(R.string.action_saved_playlists))
                }
            }
            IconButton(onClick = onAbout) {
                Icon(Icons.Default.Info, contentDescription = stringResource(R.string.action_about_privacy))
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
    themeMode: ThemeMode,
    onThemeModeChange: (ThemeMode) -> Unit,
    onDismiss: () -> Unit,
) {
    val version =
        remember(context) {
            runCatching {
                context.packageManager.getPackageInfo(context.packageName, 0).versionName
            }.getOrNull().orEmpty()
        }
    val policyUrl = stringResource(R.string.privacy_policy_url)
    var showLicenses by remember { mutableStateOf(false) }
    if (showLicenses) {
        LicensesDialog(onDismiss = { showLicenses = false })
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.about_title)) },
        text = {
            // Scrolls so the buttons stay reachable with large fonts or in landscape.
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    stringResource(
                        R.string.about_version,
                        version.ifBlank { stringResource(R.string.about_unknown_version) },
                    ),
                )
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.about_tagline))
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.about_data_note))
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.about_rights_note),
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.label_theme),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        ThemeMode.SYSTEM to R.string.theme_system,
                        ThemeMode.LIGHT to R.string.theme_light,
                        ThemeMode.DARK to R.string.theme_dark,
                    ).forEach { (mode, label) ->
                        FilterChip(
                            selected = themeMode == mode,
                            onClick = { onThemeModeChange(mode) },
                            label = { Text(stringResource(label)) },
                        )
                    }
                }
                TextButton(onClick = { showLicenses = true }) {
                    Text(stringResource(R.string.action_licenses))
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, policyUrl.toUri()))
                    }
                },
            ) { Text(stringResource(R.string.action_privacy_policy)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) }
        },
    )
}

@Composable
private fun LicensesDialog(onDismiss: () -> Unit) {
    val entries =
        listOf(
            "NewPipeExtractor" to "GPLv3",
            "Rhino (Mozilla)" to "MPL 2.0",
            "OkHttp" to "Apache 2.0",
            "AndroidX / Jetpack Compose" to "Apache 2.0",
            "Coil" to "Apache 2.0",
            "Kotlin / coroutines" to "Apache 2.0",
        )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.licenses_title)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    stringResource(
                        R.string.licenses_source_note,
                        stringResource(R.string.licenses_repo_url),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(8.dp))
                entries.forEach { (name, license) ->
                    Text(
                        stringResource(R.string.licenses_entry, name, license),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) }
        },
    )
}

@Composable
private fun LibraryPage(
    saved: List<SavedPlaylist>,
    loadEnabled: Boolean,
    onLoad: (SavedPlaylist) -> Unit,
    onDelete: (SavedPlaylist) -> Unit,
) {
    val context = LocalContext.current
    var pendingDelete by remember { mutableStateOf<SavedPlaylist?>(null) }
    pendingDelete?.let { sp ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.dialog_delete_title)) },
            text = { Text(stringResource(R.string.dialog_delete_message, sp.label)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDelete(sp)
                        pendingDelete = null
                    },
                ) { Text(stringResource(R.string.action_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
    if (saved.isEmpty()) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = stringResource(R.string.empty_library),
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
                onClick = { if (loadEnabled) onLoad(sp) },
                enabled = loadEnabled,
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
                            text =
                                stringResource(
                                    R.string.save_to_prefix,
                                    DownloadSettings.displayPath(context, folder, sp.treeUri?.toUri(), sp.treeName),
                                ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(onClick = { pendingDelete = sp }) {
                        Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.action_remove))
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
    enabled: Boolean,
    onPick: () -> Unit,
    onReset: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.label_save_to),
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
        TextButton(onClick = onPick, enabled = enabled) { Text(stringResource(R.string.action_change)) }
        if (custom) {
            TextButton(onClick = onReset, enabled = enabled) { Text(stringResource(R.string.action_reset)) }
        }
    }
}

@Composable
private fun TrackListSection(
    tracks: List<Track>,
    query: String,
    onQueryChange: (String) -> Unit,
    showFilter: Boolean,
    selected: Set<String>,
    downloaded: Set<String>,
    download: DownloadService.UiState,
    mode: DownloadMode,
    onToggle: (String) -> Unit,
    onOpen: (Track) -> Unit,
) {
    var sortMode by remember { mutableStateOf(SortMode.PLAYLIST) }
    var showSortMenu by remember { mutableStateOf(false) }
    val sortedTracks = remember(tracks, sortMode) { sortTracks(tracks, sortMode) }
    Column(modifier = Modifier.fillMaxSize()) {
        if (showFilter) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    placeholder = { Text(stringResource(R.string.hint_filter_tracks)) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { onQueryChange("") }) {
                                Icon(Icons.Default.Clear, contentDescription = stringResource(R.string.action_clear))
                            }
                        }
                    },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Box {
                    IconButton(onClick = { showSortMenu = true }) {
                        Icon(Icons.AutoMirrored.Filled.List, contentDescription = stringResource(R.string.action_sort))
                    }
                    DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
                        SortMode.entries.forEach { sort ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        stringResource(
                                            when (sort) {
                                                SortMode.PLAYLIST -> R.string.sort_playlist
                                                SortMode.TITLE -> R.string.sort_title
                                                SortMode.DURATION -> R.string.sort_duration
                                            },
                                        ),
                                    )
                                },
                                onClick = {
                                    sortMode = sort
                                    showSortMenu = false
                                },
                                trailingIcon = {
                                    if (sortMode == sort) Icon(Icons.Default.Check, contentDescription = null)
                                },
                            )
                        }
                    }
                }
            }
        }
        LazyColumn(contentPadding = PaddingValues(bottom = 8.dp)) {
            items(sortedTracks, key = { it.videoId }) { track ->
                TrackRow(
                    track = track,
                    selected = track.videoId in selected,
                    downloaded = track.videoId in downloaded,
                    progress = download.items[track.videoId]?.takeIf { it.mode == mode },
                    onToggle = { onToggle(track.videoId) },
                    onOpen = { onOpen(track) },
                )
            }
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
    onOpen: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable { if (downloaded) onOpen() else onToggle() }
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
                text =
                    stringResource(
                        R.string.track_artist_duration,
                        track.artist.ifBlank { stringResource(R.string.unknown_artist) },
                        formatDuration(track.durationSeconds),
                    ),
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
                    text = progress.message ?: stringResource(R.string.download_failed),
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
                    text = stringResource(R.string.status_paused),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            progress?.status == DownloadService.Status.DONE || (progress == null && downloaded) ->
                Icon(
                    Icons.Default.CheckCircle,
                    contentDescription = stringResource(R.string.status_downloaded),
                    tint = Color(0xFF2E7D32),
                    modifier = Modifier.size(22.dp),
                )
            progress?.status == DownloadService.Status.FAILED ->
                Icon(
                    painterResource(R.drawable.ic_error_outline),
                    contentDescription = stringResource(R.string.status_failed),
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(22.dp),
                )
            progress?.status == DownloadService.Status.UNAVAILABLE ->
                Icon(
                    painterResource(R.drawable.ic_block),
                    contentDescription = stringResource(R.string.status_unavailable),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp),
                )
            progress?.status == DownloadService.Status.CANCELED ->
                Text(
                    text = stringResource(R.string.status_stopped),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            progress?.status == DownloadService.Status.QUEUED ->
                Text(
                    text = stringResource(R.string.status_queued),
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
    wifiOnly: Boolean,
    loading: Boolean,
    checkingDownloads: Boolean,
    onModeChange: (DownloadMode) -> Unit,
    onQualityChange: (String) -> Unit,
    onParallelDownloadsChange: (Int) -> Unit,
    onWifiOnlyChange: (Boolean) -> Unit,
    onDownload: () -> Unit,
    onRetryFailed: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
) {
    val enoughSpace = freeBytes <= 0L || neededBytes <= freeBytes
    // Landscape and large font scales can make this panel taller than the screen.
    val density = LocalDensity.current
    val maxBarHeight =
        with(density) {
            LocalWindowInfo.current.containerSize.height
                .toDp()
        } * 0.5f

    Surface(tonalElevation = 3.dp) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .heightIn(max = maxBarHeight)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
        ) {
            if (download.running) {
                DownloadRunningControls(
                    download = download,
                    loading = loading,
                    checkingDownloads = checkingDownloads,
                    onPause = onPause,
                    onResume = onResume,
                    onStop = onStop,
                )
            } else {
                DownloadOptions(
                    downloadMode = downloadMode,
                    videoQuality = videoQuality,
                    parallelDownloads = parallelDownloads,
                    maxParallelDownloads = maxParallelDownloads,
                    wifiOnly = wifiOnly,
                    onModeChange = onModeChange,
                    onQualityChange = onQualityChange,
                    onParallelDownloadsChange = onParallelDownloadsChange,
                    onWifiOnlyChange = onWifiOnlyChange,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text =
                        if (selectedCount > 0) {
                            stringResource(R.string.selected_summary, selectedCount, formatBytes(neededBytes))
                        } else {
                            stringResource(R.string.nothing_selected)
                        },
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text =
                        if (totalBytes > 0) {
                            stringResource(
                                R.string.destination_with_space,
                                destination,
                                formatBytes(freeBytes),
                                formatBytes(totalBytes),
                            )
                        } else {
                            destination
                        },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!enoughSpace) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.not_enough_space),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(
                        onClick = onDownload,
                        enabled =
                            canStartDownload(
                                loading = loading,
                                checkingDownloads = checkingDownloads,
                                running = download.running,
                                selectedCount = selectedCount,
                                enoughSpace = enoughSpace,
                            ),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(painterResource(R.drawable.ic_download), contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(pluralStringResource(R.plurals.action_download_tracks, selectedCount, selectedCount))
                    }
                }
                val failedCount = download.items.values.count { it.status == DownloadService.Status.FAILED || it.status == DownloadService.Status.CANCELED }
                if (failedCount > 0) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = onRetryFailed,
                        enabled = canRetryFailed(loading = loading, checkingDownloads = checkingDownloads, running = download.running),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(pluralStringResource(R.plurals.action_retry_failed, failedCount, failedCount))
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadOptions(
    downloadMode: DownloadMode,
    videoQuality: String,
    parallelDownloads: Int,
    maxParallelDownloads: Int,
    wifiOnly: Boolean,
    onModeChange: (DownloadMode) -> Unit,
    onQualityChange: (String) -> Unit,
    onParallelDownloadsChange: (Int) -> Unit,
    onWifiOnlyChange: (Boolean) -> Unit,
) {
    Text(
        text = stringResource(R.string.label_format),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(4.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = downloadMode == DownloadMode.AUDIO,
            onClick = { onModeChange(DownloadMode.AUDIO) },
            label = { Text(stringResource(R.string.mode_audio_only)) },
        )
        FilterChip(
            selected = downloadMode == DownloadMode.VIDEO,
            onClick = { onModeChange(DownloadMode.VIDEO) },
            label = { Text(stringResource(R.string.mode_video)) },
        )
    }
    if (downloadMode == DownloadMode.VIDEO) {
        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.label_quality),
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
                    label = { Text(if (q == "best") stringResource(R.string.quality_best) else q) },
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
            text = stringResource(R.string.label_parallel_downloads, parallelDownloads),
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
        text = stringResource(R.string.label_parallel_max, maxParallelDownloads),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.label_wifi_only),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f),
        )
        Switch(checked = wifiOnly, onCheckedChange = onWifiOnlyChange)
    }
}

@Composable
private fun DownloadRunningControls(
    download: DownloadService.UiState,
    loading: Boolean,
    checkingDownloads: Boolean,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
) {
    val statusLabel = stringResource(if (download.paused) R.string.status_paused else R.string.status_downloading)
    val failed = download.items.values.count { it.status == DownloadService.Status.FAILED }
    val speed = download.items.values.sumOf { if (it.status == DownloadService.Status.RUNNING) it.bytesPerSecond else 0L }
    Text(
        text =
            when {
                download.total <= 0 -> stringResource(R.string.progress_indeterminate, statusLabel)
                failed > 0 ->
                    stringResource(
                        R.string.progress_done_failed,
                        statusLabel,
                        download.finished,
                        download.total,
                        failed,
                    )
                else -> stringResource(R.string.progress_done, statusLabel, download.finished, download.total)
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
    if (!download.paused && speed > 0) {
        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.progress_speed, formatBytes(speed)),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (!download.paused) {
        val etaMs =
            estimateRemainingMs(
                elapsedMs = SystemClock.elapsedRealtime() - download.startedAt,
                finishedSinceStart = download.finished - download.finishedAtStart,
                remaining = download.total - download.finished,
            )
        if (etaMs != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                text =
                    when {
                        etaMs < 60_000L -> stringResource(R.string.eta_less_than_minute)
                        etaMs < 3_600_000L ->
                            pluralStringResource(
                                R.plurals.eta_minutes,
                                (etaMs / 60_000L).toInt(),
                                (etaMs / 60_000L).toInt(),
                            )
                        else ->
                            stringResource(
                                R.string.eta_hours,
                                (etaMs / 3_600_000L).toInt(),
                                ((etaMs % 3_600_000L) / 60_000L).toInt(),
                            )
                    },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    Spacer(Modifier.height(12.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton(
            onClick = if (download.paused) onResume else onPause,
            enabled =
                canToggleRunning(
                    loading = loading,
                    checkingDownloads = checkingDownloads,
                    paused = download.paused,
                ),
            modifier = Modifier.weight(1f),
        ) {
            Text(stringResource(if (download.paused) R.string.action_resume else R.string.action_pause))
        }
        Button(onClick = onStop, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.action_stop)) }
    }
    Spacer(Modifier.height(4.dp))
    Text(
        text = stringResource(R.string.hint_stop_clears),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
