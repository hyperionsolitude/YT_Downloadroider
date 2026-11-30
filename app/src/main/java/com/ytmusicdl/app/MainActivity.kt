package com.ytmusicdl.app

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import kotlinx.coroutines.launch
import java.util.Locale

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            AppTheme {
                MainScreen(viewModel)
            }
        }

        // Optional automation / share hook:
        //   adb shell am start -n com.ytmusicdl.app/.MainActivity \
        //     -e playlist "<url>" -e autodownload 3
        intent?.getStringExtra("playlist")?.takeIf { it.isNotBlank() }?.let { playlist ->
            viewModel.onUrlChange(playlist)
            viewModel.fetch(autoDownloadFirst = intent.getIntExtra("autodownload", 0))
        }
    }
}

@Composable
private fun AppTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val colors = if (dark) {
        darkColorScheme(
            primary = Color(0xFFFF8A80),
            onPrimary = Color(0xFF5F0000),
            secondary = Color(0xFFFFB4A8)
        )
    } else {
        lightColorScheme(
            primary = Color(0xFFC62828),
            onPrimary = Color.White,
            secondary = Color(0xFFD32F2F)
        )
    }
    MaterialTheme(colorScheme = colors, content = content)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainScreen(viewModel: MainViewModel) {
    val state by viewModel.ui.collectAsStateWithLifecycle()
    val download by viewModel.download.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var destination by remember {
        mutableStateOf(DownloadSettings.displayPath(context, state.playlistName))
    }
    var customDestination by remember {
        mutableStateOf(DownloadSettings.treeUri(context) != null)
    }

    val folderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            val name = DownloadSettings.resolveFolderName(context, uri) ?: "Selected folder"
            DownloadSettings.setDestination(context, uri, name)
            destination = DownloadSettings.displayPath(context, state.playlistName)
            customDestination = true
        }
    }

    LaunchedEffect(state.playlistName) {
        destination = DownloadSettings.displayPath(context, state.playlistName)
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { }

    LaunchedEffect(Unit) {
        val needed = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
                add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }
        if (needed.isNotEmpty()) permissionLauncher.launch(needed.toTypedArray())
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("YT Music DL", fontWeight = FontWeight.SemiBold) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                )
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (state.tracks.isNotEmpty()) {
                DownloadBar(
                    selectedCount = state.selected.size,
                    download = download,
                    onDownload = {
                        val count = viewModel.downloadSelected()
                        if (count > 0) {
                            scope.launch {
                                snackbarHostState.showSnackbar("Queued $count track(s). Saving to $destination")
                            }
                        }
                    }
                )
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                OutlinedTextField(
                    value = state.url,
                    onValueChange = viewModel::onUrlChange,
                    label = { Text("YouTube Music playlist link") },
                    placeholder = { Text("https://music.youtube.com/playlist?list=…") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    trailingIcon = {
                        if (state.url.isNotEmpty()) {
                            IconButton(onClick = { viewModel.onUrlChange("") }) {
                                Icon(Icons.Default.Clear, contentDescription = "Clear")
                            }
                        }
                    }
                )

                Spacer(Modifier.height(8.dp))

                Button(
                    onClick = viewModel::fetch,
                    enabled = !state.loading && state.url.isNotBlank(),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Search, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(if (state.loading) "Loading…" else "Fetch playlist")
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
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                Spacer(Modifier.height(8.dp))

                DestinationRow(
                    destination = destination,
                    custom = customDestination,
                    onPick = { folderLauncher.launch(null) },
                    onReset = {
                        DownloadSettings.setDestination(context, null, null)
                        destination = DownloadSettings.displayPath(context, state.playlistName)
                        customDestination = false
                    }
                )
            }

            if (state.tracks.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = state.playlistName ?: "Playlist",
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${state.tracks.size} tracks • ${state.selected.size} selected",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(onClick = {
                        viewModel.selectAll(state.selected.size != state.tracks.size)
                    }) {
                        Text(
                            if (state.selected.size == state.tracks.size && state.tracks.isNotEmpty()) {
                                "Clear"
                            } else {
                                "Select all"
                            }
                        )
                    }
                }
            }

            Box(modifier = Modifier.weight(1f)) {
                if (state.tracks.isEmpty() && !state.loading) {
                    Text(
                        text = "Paste a YouTube Music playlist link and tap Fetch.\nDownloads are saved to the folder above with title, artist and cover art.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(horizontal = 24.dp, vertical = 32.dp)
                    )
                }

                LazyColumn(contentPadding = PaddingValues(bottom = 8.dp)) {
                    items(state.tracks, key = { it.videoId }) { track ->
                        TrackRow(
                            track = track,
                            selected = track.videoId in state.selected,
                            progress = download.items[track.videoId],
                            onToggle = { viewModel.toggle(track.videoId) }
                        )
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
    onReset: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Save to",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = destination,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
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
    progress: DownloadService.ItemProgress?,
    onToggle: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = selected, onCheckedChange = { onToggle() })

        AsyncImage(
            model = track.thumbnailUrl,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(8.dp))
        )

        Spacer(Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${track.artist.ifBlank { "Unknown artist" }} • ${formatDuration(track.durationSeconds)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (progress?.status == DownloadService.Status.FAILED) {
                Text(
                    text = progress.message ?: "Download failed",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Spacer(Modifier.width(8.dp))

        when (progress?.status) {
            DownloadService.Status.RUNNING -> CircularProgressIndicator(
                progress = { progress.progress },
                strokeWidth = 2.dp,
                modifier = Modifier.size(22.dp)
            )
            DownloadService.Status.DONE -> Icon(
                Icons.Default.CheckCircle,
                contentDescription = "Downloaded",
                tint = Color(0xFF2E7D32),
                modifier = Modifier.size(22.dp)
            )
            DownloadService.Status.FAILED -> Icon(
                Icons.Default.ErrorOutline,
                contentDescription = "Failed",
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(22.dp)
            )
            DownloadService.Status.QUEUED -> Text(
                text = "Queued",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            null -> Unit
        }
    }
}

@Composable
private fun DownloadBar(
    selectedCount: Int,
    download: DownloadService.UiState,
    onDownload: () -> Unit
) {
    Surface(tonalElevation = 3.dp) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            if (download.running) {
                Text(
                    text = if (download.total > 0) {
                        "Downloading • ${download.finished}/${download.total} done"
                    } else {
                        "Downloading…"
                    },
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    progress = {
                        if (download.total > 0) {
                            download.finished.toFloat() / download.total
                        } else {
                            0f
                        }
                    }
                )
                Spacer(Modifier.height(12.dp))
            }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = onDownload,
                    enabled = selectedCount > 0 && !download.running,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Download, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Download $selectedCount track(s)")
                }
            }
        }
    }
}

private fun formatDuration(seconds: Long): String {
    if (seconds <= 0) return "--:--"
    val minutes = seconds / 60
    val remaining = seconds % 60
    return String.format(Locale.US, "%d:%02d", minutes, remaining)
}
