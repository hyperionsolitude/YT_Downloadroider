# YtMusicDL - Context Tracking

## Project
- Android app for downloading audio/video from YouTube / YouTube Music links.
- Stack: Kotlin, Jetpack Compose, NewPipeExtractor, OkHttp, MediaMuxer, SAF/MediaStore.
- Repo: https://github.com/hyperionsolitude/YT_Downloadroider

## Current State
- Supports playlist and single video links.
- Download modes: Audio only (default) and Video (Best/720p/480p/360p/240p/144p).
- Prefers ORIGINAL audio tracks over auto-dubbed tracks.
- Single video downloads save directly in selected destination (no playlist subfolder).
- Playlist downloads save under `<selected folder>/<playlist name>/`.
- Mode-aware downloaded checkmarks (audio/video tracked separately).
- Chunked parallel downloads with resume; single-stream retry/resume on resets.
- CI/CD builds APK on push and publishes GitHub releases.

## Build
- `./build_apk.sh`
- Manual: `ANDROID_HOME=... ./gradlew assembleDebug`

## Notes
- Keep PII/secrets out of repo (no device serials, tokens, cookies, personal paths).
- Test on real device before release when possible.
