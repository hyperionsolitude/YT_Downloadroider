# YT Music DL

Android app for downloading **audio or video** from YouTube / YouTube Music links, with metadata, parallel downloads, resume, and playlist management.

<img src="docs/play/screenshots/fetched.png" alt="Main screen" width="320" />

> Personal-use tool. Only download content you have rights to. See [Limitations](#limitations--notes).

## Quick Start (Build APK)

### Requirements

- **JDK 17**
- **Android SDK**: platform `android-37.2` + build-tools `37.0.0`
- `ANDROID_HOME` or `ANDROID_SDK_ROOT` set (or `local.properties` with `sdk.dir=...`)

### One-command build

```bash
./build_apk.sh
```

Output APK:

```text
app/build/outputs/apk/release/app-release.apk
```

### Manual build

```bash
export ANDROID_HOME=$HOME/Library/Android/sdk   # adjust for your system
./gradlew assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

### Local release script

```bash
scripts/release.sh --serial <adb-serial>
```

Runs the full QA gate, builds the release APK (and Play AAB if the upload key
is configured), optionally runs the device smoke test, then publishes a GitHub
release (`build-<n>-<sha>`) with the APK and keeps the 5 newest releases. The
working tree must be clean and `HEAD` must already be pushed to `main`.

### Google Play bundle

```bash
./gradlew bundlePlay
```

Output: `app/build/outputs/bundle/play/app-play.aab` (mapping file:
`app/build/outputs/mapping/play/mapping.txt`).

The `play` build type is upload-key signed and only exists when signing
material is configured at `keystore.properties` (project root, gitignored) or
`~/.android/ytmusicdl-keystore.properties`. Regular `assembleRelease` stays
debug-signed so direct APK installs keep updating over existing builds.

Play Console preparation (privacy policy, data safety answers, store listing
draft, permission rationale, release checklist) lives in [`docs/play/`](docs/play/).
Architecture and developer notes: [`docs/DEVELOPMENT.md`](docs/DEVELOPMENT.md).
Code and release review: [`docs/REVIEW.md`](docs/REVIEW.md).

## Download Prebuilt APK

GitHub Actions builds a minified release APK (debug-signed for direct install) and publishes it as a release asset:

- **Releases:** https://github.com/hyperionsolitude/YT_Downloadroider/releases
- **Actions:** https://github.com/hyperionsolitude/YT_Downloadroider/actions

## Features

### Download modes
- **Audio only** (default): downloads best available audio stream (prefers M4A), remuxes/tags M4A with title, artist, album artist, comment, and cover art.
- **Video**: downloads progressive video+audio when available; falls back to adaptive video-only + audio and muxes locally.
- **Quality selection (video):** Best, 720p, 480p, 360p, 240p, 144p.
- **Original audio preferred:** selects `ORIGINAL` audio track over auto-dubbed tracks when YouTube provides multiple audio languages.

### Links supported
- **Playlist links:** fetches all playlist pages and shows selectable tracks.
- **Single video links:** downloads sound-only/video as a single item; saved directly in the selected destination folder (no playlist subfolder).

### Reliability & speed
- **Parallel track downloads:** configurable (default 3, up to device CPU core limit).
- **Chunked range downloads:** 4 HTTP range connections per stream when supported.
- **Pause/Resume/Stop controls:** pause keeps partial temp files for resume (chunk `.parts` and single-stream `.single`); stop cancels and clears incomplete temp files (completed downloads stay).
- **Resume:** interrupted chunked downloads resume from `.parts`; single-stream downloads retry with `Range` when possible.
- **Retries:** transient download failures are retried; unavailable/UNPLAYABLE tracks are marked unavailable and skipped.
- **Retry failed/stopped:** retry only failed or stopped tracks without re-downloading completed ones.
- **Foreground service:** downloads continue in background with progress notification and Pause/Resume/Stop actions.

### Library & storage
- **Folder picker (SAF):** choose phone/SD card destination; permission persisted.
- **Auto subfolder for playlists:** `<selected folder>/<playlist name>/`.
- **Single video:** saved directly in selected folder.
- **Rename before download:** edit the playlist/folder name after fetching.
- **Already-downloaded detection:** mode-aware (audio/video tracked separately) using download history plus exact normalized title/artist/filename matching (duration-checked when available); shows checking status and downloaded count.
- **Open downloaded tracks:** tap a downloaded track to play it with an installed media player.
- **Saved playlists:** reopenable library with destination remembered.
- **Track filter:** quickly narrow long playlists by title or artist.
- **Theme:** follow the system or force light/dark in the About dialog.
- **Wi-Fi-only downloads:** optional switch in the download bar; on a metered network the queue waits with a paused notification.
- **Share/View intents:** accepts shared YouTube links and YouTube VIEW intents.
- **Space estimate:** shows estimated size needed vs free/total space.

## How to Use

1. Paste a **YouTube/YouTube Music playlist or video URL**.
2. Tap **Fetch link**.
3. (Optional) Rename the playlist/folder name before downloading.
4. Choose **Audio only** or **Video** (and quality for video).
5. Select tracks and tap **Download** (already-downloaded tracks are detected and shown).
6. Use **Change/Reset** to pick destination folder. For playlists, the app creates a playlist subfolder automatically.

### ADB hook (optional)

```bash
adb shell am start -n com.ytmusicdl.app/.MainActivity \
  -e playlist "https://music.youtube.com/playlist?list=..." \
  --ei autodownload 3
```

## CI/CD

Workflow: `.github/workflows/android-release.yml`

- Triggers on a **daily schedule (03:00 GMT+3 / 00:00 UTC)** and **manual dispatch**
- Skips when there are no app-relevant commits since the last `build-*` tag
- Runs unit tests, lint, ktlint, detekt, then builds release APK (minified, R8 + resource shrink) using JDK 17 + Android SDK 37.2
- Uploads QA reports and APK artifact
- Creates a GitHub release with the APK attached

## How It Works (Brief)

- **NewPipeExtractor** resolves playlist/video metadata and stream URLs.
- **FileDownloader** uses range probes, parallel chunked downloads, and resume.
- **DownloadService** manages foreground queue, retries, publishing, and history.
- **Mp4Tagger** remuxes M4A to regular MP4 and writes iTunes-style metadata/cover.
- **MediaStore/SAF** publish files to the selected destination and make them visible to players.

## Project Layout

```text
app/src/main/java/com/ytmusicdl/app/
  MainActivity.kt      Compose UI, folder picker, download controls
  MainViewModel.kt     UI state, fetch, mode/selection
  MusicExtractor.kt    NewPipeExtractor wrapper, stream selection
  OkHttpDownloader.kt  NewPipe downloader implementation
  FileDownloader.kt    Chunked/resumable HTTP download
  DownloadService.kt   Foreground service, queue, publish, mux
  DownloadSettings.kt  Destination, space estimate, paths
  DownloadHistory.kt   Mode-aware downloaded detection
  PlaylistLibrary.kt   Saved playlists
  Mp4Tagger.kt         M4A remux + metadata tags
  Models.kt            Data models/helpers
docs/play/             Play Console docs, listing text and assets
scripts/               device smoke test, Play icon renderer
```

## Limitations / Notes

- Downloading YouTube content may violate YouTube Terms of Service and/or copyright law; use only for content you have rights to.
- Age-restricted, members-only, or region-blocked videos may fail without authentication.
- Some top-level SAF folders (e.g. root of `Download`) may be restricted; pick/create a subfolder. If the selected folder cannot be written, the file falls back to `Music/<playlist>` (MediaStore) and a warning is logged.
- UI text is English-only for now; all strings live in `strings.xml` so translations can be added.
- Video mode uses progressive streams when available, otherwise adaptive mux; codec/container compatibility depends on Android `MediaMuxer`.
- NewPipeExtractor is GPLv3; redistribution must comply with GPLv3.
