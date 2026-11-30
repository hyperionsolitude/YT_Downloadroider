# Context Tracking — YT Music DL

## Objective
Android app that downloads audio from a YouTube Music playlist with proper metadata (title, artist, cover art) and saves it to the device. Test playlist: `https://music.youtube.com/playlist?list=PLLjKkGgqACF3RywAjUp_5ngZn4-LrShfL`.

## Environment
- macOS 27.2.1 (arm64), no Homebrew.
- JDK 17 (Temurin) at `~/Library/Java/JavaVirtualMachines/jdk-17.0.21.1+2/Contents/Home`.
- Android SDK at `~/Library/Android/sdk` (platform 36, build-tools 36.0.0, cmdline-tools 13114758).
- Gradle 8.13 at `~/tools/gradle-8.13` and wrapper in project.
- Device: Samsung SM-M346B (`R6CWA02V4YJ`), Android 16 / SDK 36, connected via ADB at `~/Library/Android/sdk/platform-tools/adb`.
- Desktop test venv (Python 3.12) at `~/Projects/ytmusic-dl/.venv312` with yt-dlp + mutagen.

## Tasks
| Title | Status | Last known state | Next action |
|---|---|---|---|
| Validate playlist extraction on desktop | completed | yt-dlp latest (2026.11.23) + NewPipeExtractor v0.27.1 both extract 380 tracks and audio URLs | — |
| Build Android app | completed | Kotlin + Compose app in `~/Projects/YtMusicDL`, debug APK builds | — |
| On-device download test | completed | 2 tracks downloaded, remuxed, tagged, published to `Music/YtMusicDL` | — |
| Add retry for 403/abort | completed | 3 attempts per track with fresh stream URL | — |
| Larger playlist run (all 380) | pending | not attempted (bandwidth/time) | user decision |
| Release build / signing | pending | only debug APK built | configure signing if distributing |

## Experiment log
1. **yt-dlp 2025.10.14 (Python 3.9) on playlist** — succeeded for flat playlist, FAILED for watch pages ("The page needs to be reloaded", bot check). Fix: latest yt-dlp 2026.11.23 on Python 3.12 via uv.
2. **NewPipeExtractor v0.27.1 on desktop JVM** — succeeded: 380 items with pagination, audio streams (itag 140 m4a 128 kbps), HTTP 206 stream test.
3. **jaudiotagger 3.0.1 on desktop** — succeeded writing MP4 tags + `covr` to YouTube's fragmented M4A.
4. **jaudiotagger 3.0.1 on Android** — FAILED: `CannotWriteException: Unable to make changes to Mp4 file, incorrect offsets written difference was -137,152` on the fMP4 file (`moov` before `moof/mdat`). Desktop worked on the same bytes, so it is Android-specific (file-channel/offset verification path). Superseded by Mp4Tagger.
5. **MediaMuxer remux + custom ilst writer** — first attempt produced a file whose tags mutagen could not see. Cause: MediaMuxer adds a `moov/meta` (mdta) box; readers picked that instead of `udta/meta/ilst`. Fix: drop `moov/meta` while rebuilding `moov`. Verified: title/artist/album artist/cover present, audio 175 s AAC valid.
6. **On-device queue of 3** — 2 saved, 1 correctly failed (`ContentNotAvailableException: This video is not available` for `chinatown!` / `RwRi24WVV1k`; yt-dlp showed the same on desktop).

## Decisions
- Use NewPipeExtractor (GPLv3) rather than re-implementing InnerTube + signature deciphering.
- Prefer `audio/mp4` (AAC) so M4A tagging is possible; fall back to WebM without tags.
- Remux fMP4 → regular MP4 with MediaMuxer, then append `udta/meta/ilst` to the trailing `moov` so no offsets move.
- Output via MediaStore to `Music/YtMusicDL`, no storage permission needed on API 29+.
- Sequential downloads (simple, polite); retries re-resolve the stream URL.

## Key files
- `~/Projects/YtMusicDL/app/src/main/java/com/ytmusicdl/app/Mp4Tagger.kt` — remux + tag writer.
- `~/Projects/YtMusicDL/app/src/main/java/com/ytmusicdl/app/DownloadService.kt` — queue, retries, MediaStore publish.
- `~/Projects/YtMusicDL/app/src/main/java/com/ytmusicdl/app/MainActivity.kt` — Compose UI.
- Debug APK: `~/Projects/YtMusicDL/app/build/outputs/apk/debug/app-debug.apk`.
- Test artifacts: `~/Projects/ytmusic-dl/` (desktop harness, jvmtest Gradle project).
