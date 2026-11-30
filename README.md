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

A 3-track test run (2 playable + 1 unavailable) finished in ~15 s including the playlist fetch, using 3 parallel track downloads.

## Features

- Paste a YouTube Music or YouTube playlist URL and fetch all pages of the playlist.
- Thumbnail list with checkboxes, select all / clear, duration.
- **Parallel downloads**: up to 3 tracks at once, and each track is fetched over 4 HTTP range connections when the server supports it. This works around per-connection throttling and keeps a fast link busy.
- Background downloads in a foreground service with an overall progress notification and a partial wake lock.
- Automatic retry (re-resolves the audio URL) on transient HTTP 403 / connection aborts, plus per-chunk retries.
- **Folder picker**: choose any destination through the Storage Access Framework. The playlist name is created automatically as a subfolder (`<chosen folder>/<playlist name>/`). The folder permission is persisted across restarts.
- When the chosen folder is on device storage the files are also handed to MediaStore, so music players and cover views index them.
- Optional automation hook for ADB:
  ```
  adb shell am start -n com.ytmusicdl.app/.MainActivity \
    -e playlist "https://music.youtube.com/playlist?list=..." \
    --ei autodownload 3
  ```

## How it works

1. **Metadata + stream discovery**: [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) fetches the playlist, track info and the direct audio stream URLs.
2. **Download**: a range probe determines the stream size. If ranges are supported, the file is split into four byte ranges downloaded concurrently with OkHttp and written into one `RandomAccessFile`; otherwise it falls back to a single streaming connection. Up to three tracks run at the same time.
3. **Container normalisation**: YouTube now serves fragmented MP4 (`moov` + `moof/mdat`). The app remuxes the AAC track to a regular MP4 with `MediaMuxer`, which writes `moov` at the end of the file.
4. **Tagging**: `Mp4Tagger` appends an iTunes-style `udta/meta/ilst` atom (title, artist, album artist, comment, cover) to the `moov` box. Because `moov` is last, no audio offsets shift. The stray `moov/meta` box MediaMuxer emits is removed, otherwise tag readers (mutagen, Android media scanner) ignore the tags.
5. **Publish**: files are written to the chosen SAF folder, or inserted into MediaStore under `Music/<playlist name>` with `IS_PENDING` and released when complete.

## Build

Requirements: JDK 17, Android SDK with platform 36 + build-tools 36.

```bash
export ANDROID_HOME=$HOME/Library/Android/sdk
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
  DownloadSettings.kt  Destination folder preference (SAF / MediaStore)
  Mp4Tagger.kt         MediaMuxer remux + MP4 metadata writer
```
