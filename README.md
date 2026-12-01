# YT Music DL

A small Android app that downloads audio tracks from a YouTube Music / YouTube playlist and embeds proper metadata (song title, artist, album artist, cover art) before saving to the device.

## Status

Tested on a Samsung SM-M346B (Galaxy M34, Android 16 / SDK 36) connected over ADB.

- Playlist: `https://music.youtube.com/playlist?list=PLLjKkGgqACF3RywAjUp_5ngZn4-LrShfL`
- 380 tracks discovered, thumbnails shown, per-track selection.
- Downloads go by default to `Music/<playlist name>/` as `Artist - Title.m4a` (e.g. `Music/yoyoyo1/`), or to any folder picked with the system folder chooser.
- Each file contains:
  - `©nam` (title), `©ART` (artist), `aART` (album artist), `©cmt` (comment)
  - `covr` embedded JPEG cover (max 1000 px side)
  - valid AAC audio, verified with `afinfo` and mutagen
- Unavailable / DRM-protected tracks are marked as failed and skipped.
- Repeat runs detect tracks that already exist in the destination, show a green check and skip them automatically.
- The selection bar shows the estimated size of the selected tracks next to the destination volume's free space.

A 3-track test run (2 playable + 1 unavailable) finished in ~15 s including the playlist fetch, using 3 parallel track downloads.

## Features

- Paste a YouTube Music or YouTube playlist URL and fetch all pages of the playlist.
- Thumbnail list with checkboxes, select all / clear, duration.
- **Parallel downloads**: up to 3 tracks at once, and each track is fetched over 4 HTTP range connections when the server supports it. This works around per-connection throttling and keeps a fast link busy.
- Background downloads in a foreground service with an overall progress notification and a partial wake lock. Downloads keep running with the app in the background or the screen off (verified on Android 16).
- Downloaded tracks show a green check in the trailing status slot and stay unselected. The leading checkbox keeps its fixed 48 dp slot, so downloaded and pending rows line up exactly.
- Automatic retry (re-resolves the audio URL) on transient HTTP 403 / connection aborts, plus per-chunk retries.
- **Folder picker**: choose any destination through the Storage Access Framework (phone storage or SD card). The playlist name is created automatically as a subfolder (`<chosen folder>/<playlist name>/`). The folder permission is persisted across restarts.
- The destination row shows which volume is used (`Phone/...` or `SD card/...`).
- **Already-downloaded detection**: files published by the app are recorded, and on the next fetch the destination is checked. Matching tracks get a green check, are unselected and skipped. Tracks downloaded before history existed are matched by their `Artist - Title` file name, or by title alone (so a hand-copied `chinatown!.mp3` is recognised).
- **Saved playlists (library)**: every fetched playlist is remembered (URL, name, owner, destination). A library page sits to the right of the main screen — open it with the book icon or by swiping. Each entry is shown as `owner/name` (e.g. `UTKU ACAR/yoyoyo1`). Tapping one re-fetches the playlist (so newly added tracks appear and removed ones disappear from the list) while restoring the destination folder that was used for it. Deleting an entry only removes it from the library; downloaded files stay on disk.
- **Space check**: the bottom bar estimates the size of the selected tracks (~128 kbps AAC plus cover) and shows it next to the volume's free/total space, e.g. `376 selected • ~1.5 GB needed` / `46.8 GB free of 105.5 GB`. The download button is disabled when the selection does not fit.
- When the chosen folder is on device storage the files are also handed to MediaStore, so music players and cover views index them.
- Optional automation hook for ADB:
  ```
  adb shell am start -n com.ytmusicdl.app/.MainActivity \
    -e playlist "https://music.youtube.com/playlist?list=..." \
    --ei autodownload 3
  ```

## How it works

1. **Metadata + stream discovery**: [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) fetches the playlist, track info and the direct audio stream URLs.
2. **Download**: a range probe determines the stream size. If ranges are supported, the file is split into four byte ranges downloaded concurrently with OkHttp into one chunk file per range; otherwise it falls back to a single streaming connection. Up to three tracks run at the same time. Chunk files are assembled into the final file once all ranges are complete, so an interrupted track resumes where it stopped instead of restarting (see below).
3. **Container normalisation**: YouTube now serves fragmented MP4 (`moov` + `moof/mdat`). The app remuxes the AAC track to a regular MP4 with `MediaMuxer`, which writes `moov` at the end of the file.
4. **Tagging**: `Mp4Tagger` appends an iTunes-style `udta/meta/ilst` atom (title, artist, album artist, comment, cover) to the `moov` box. Because `moov` is last, no audio offsets shift. The stray `moov/meta` box MediaMuxer emits is removed, otherwise tag readers (mutagen, Android media scanner) ignore the tags.
5. **Publish**: files are written to the chosen SAF folder, or inserted into MediaStore under `Music/<playlist name>` with `IS_PENDING` and released when complete. Any stale entry with the same name is removed first so no `(1)` duplicates accumulate.
6. **Skip on repeat runs**: a small history records each published video ID and file name. Before a run, the destination folder is listed once (MediaStore query or SAF listing), files are matched against the history (and against `Artist - Title` or the title alone as a fallback), and matches are marked downloaded and excluded from the queue.
9. **Unavailable tracks**: some YouTube entries (often auto-generated "Topic" videos) return `UNPLAYABLE` with no audio stream. The app detects this, stops retrying, and shows a greyed-out "Unavailable on YouTube" icon and message instead of a red failure. The track is excluded from the downloaded count.
7. **Resume**: each range keeps its own `chunk_N` file in the app cache next to the track. The next attempt asks each range for the bytes it does not have yet and appends them. Killing the app or losing the network mid-track therefore only costs the bytes that were in flight; a 3 MB track interrupted at ~1.7 MB resumed from 1.67 MB and kept 55% of the data.
8. **Library**: saved playlists are stored in `saved_playlists.json` in app storage (URL, name, owner, destination tree URI/name, timestamp). The library page is a second page in a `HorizontalPager`; swiping or the top-bar icon moves between main and library.

## Build

### Requirements

- JDK 17
- Android SDK with **platform 36** and **build-tools 36.0.0** (or compatible 36.x)
- `ANDROID_HOME` or `ANDROID_SDK_ROOT` set to your SDK path (or `local.properties` with `sdk.dir=...`)

### Quick build (script)

```bash
./build_apk.sh
```

The script checks for Java/Android SDK, runs `./gradlew assembleDebug`, and prints the APK path:

```
app/build/outputs/apk/debug/app-debug.apk
```

### Manual build

```bash
export ANDROID_HOME=$HOME/Library/Android/sdk   # adjust for your system
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

`local.properties` contains the local SDK path and is git-ignored.

## Limitations / notes

- This is a personal-use tool. Downloading content from YouTube may violate YouTube's Terms of Service and/or copyright law; only download content you have the rights to.
- Age-restricted, members-only or region-blocked videos cannot be resolved without authentication.
- Android's folder chooser refuses some top-level folders (for example the root of `Download`); pick or create a subfolder instead.
- Tracks that only expose a WebM/Opus stream are saved without embedded tags.
- NewPipeExtractor is GPLv3; if you redistribute this app, it must comply with GPLv3.

## Project layout

```
app/src/main/java/com/ytmusicdl/app/
  MainActivity.kt      Compose UI + folder picker
  MainViewModel.kt     UI state + playlist fetch
  MusicExtractor.kt    NewPipeExtractor wrapper (playlist, resolve audio)
  OkHttpDownloader.kt  NewPipe downloader implementation
  FileDownloader.kt    Parallel range download with single-stream fallback
  DownloadService.kt   Foreground service, parallel queue, publishing
  DownloadSettings.kt  Destination folder preference, volume label, space
  DownloadHistory.kt   Downloaded-track detection and skip logic
  Mp4Tagger.kt         MediaMuxer remux + MP4 metadata writer
```
