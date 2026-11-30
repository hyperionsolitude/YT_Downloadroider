# YT Music DL

A small Android app that downloads audio tracks from a YouTube Music / YouTube playlist and embeds proper metadata (song title, artist, album artist, cover art) before saving to the device's Music library.

## Status

Tested on a Samsung SM-M346B (Galaxy M34, Android 16 / SDK 36) connected over ADB.

- Playlist: `https://music.youtube.com/playlist?list=PLLjKkGgqACF3RywAjUp_5ngZn4-LrShfL`
- 380 tracks discovered, thumbnails shown, per-track selection.
- Downloads are saved to `Music/YtMusicDL/` as `Artist - Title.m4a` with:
  - `©nam` (title), `©ART` (artist), `aART` (album artist), `©cmt` (comment)
  - `covr` embedded JPEG cover (max 1000 px side)
  - valid AAC audio, verified with `afinfo` and mutagen
- Unavailable / DRM-protected tracks are marked as failed and skipped.

## Features

- Paste a YouTube Music or YouTube playlist URL and fetch all pages of the playlist.
- Thumbnail list with checkboxes, select all / clear, duration.
- Sequential background downloads in a foreground service with a progress notification.
- Automatic retry (re-resolves the audio URL) on transient HTTP 403 / connection aborts.
- Saves through MediaStore (`Music/YtMusicDL`) so tracks appear in music players and gallery-style cover views.
- Optional automation hook for ADB:
  ```
  adb shell am start -n com.ytmusicdl.app/.MainActivity \
    -e playlist "https://music.youtube.com/playlist?list=..." \
    --ei autodownload 3
  ```

## How it works

1. **Metadata + stream discovery**: [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) fetches the playlist, track info and the direct audio stream URLs.
2. **Download**: OkHttp streams the `audio/mp4` (AAC) variant with progress callbacks. Falls back to the best available stream (WebM/Opus) if no M4A exists.
3. **Container normalisation**: YouTube now serves fragmented MP4 (`moov` + `moof/mdat`). The app remuxes the AAC track to a regular MP4 with `MediaMuxer`, which writes `moov` at the end of the file.
4. **Tagging**: `Mp4Tagger` appends an iTunes-style `udta/meta/ilst` atom (title, artist, album artist, comment, cover) to the `moov` box. Because `moov` is last, no audio offsets shift. The stray `moov/meta` box MediaMuxer emits is removed, otherwise tag readers (mutagen, Android media scanner) ignore the tags.
5. **Publish**: the file is inserted into MediaStore with `IS_PENDING` and released when complete.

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
- Downloads run sequentially (one at a time) to stay friendly to the network and to YouTube.
- Tracks that only expose a WebM/Opus stream are saved without embedded tags.
- NewPipeExtractor is GPLv3; if you redistribute this app, it must comply with GPLv3.

## Project layout

```
app/src/main/java/com/ytmusicdl/app/
  MainActivity.kt      Compose UI
  MainViewModel.kt     UI state + playlist fetch
  MusicExtractor.kt    NewPipeExtractor wrapper (playlist, resolve audio)
  OkHttpDownloader.kt  NewPipe downloader implementation
  DownloadService.kt   Foreground service, download queue, MediaStore output
  Mp4Tagger.kt         MediaMuxer remux + MP4 metadata writer
```
