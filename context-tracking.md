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
| Validate playlist extraction on desktop | completed | yt-dlp latest + NewPipeExtractor v0.27.1 both extract 380 tracks and audio URLs | — |
| Build Android app | completed | Kotlin + Compose app in `~/Projects/YtMusicDL`, debug APK builds | — |
| On-device download + tagging | completed | remuxed, tagged files publish with valid metadata and cover | — |
| Retry for 403/aborts | completed | 3 attempts per track with fresh stream URL; per-chunk retries | — |
| Parallel downloads | completed | 3 tracks at once, 4 range connections per track; 3-track run ~15 s | — |
| Folder picker + playlist folder | completed | SAF picker persists grant; default `Music/<playlist>`; SAF files also MediaStore-scanned | — |
| Volume label in destination | completed | path shows `Phone/...` or `SD card/...` (SAF volume or primary) | — |
| Skip already-downloaded tracks | completed | history (videoId -> file name) + `Artist - Title` filename fallback; green check, unselected, skipped | — |
| Size estimate vs free space | completed | `N selected • ~X GB needed` + `free of total`; button disabled if it does not fit | — |
| Background / screen-off run | completed | FGS + wake lock; 9 tracks finished with home screen shown and screen locked | — |
| Row alignment for downloaded tracks | completed | leading checkbox stays in a 48 dp box; green check restored in the trailing status slot | — |
| Resume interrupted tracks | completed | per-range chunk files; force stop at 1.67/3.01 MB, next run resumed from 1,670,689 bytes | — |
| Unavailable track handling | completed | ContentNotAvailableException / UNPLAYABLE classified as UNAVAILABLE; no retry; grey icon + message; title-only file matching | — |
| Saved playlist library | completed | HorizontalPager (main + library); auto-save on fetch; owner/name label; tap re-fetches with restored destination; delete | — |
| Larger playlist run (all 380) | pending | not attempted (bandwidth/time) | user decision |
| Release build / signing | pending | only debug APK built | configure signing if distributing |

## Experiment log
1. **yt-dlp 2025.10.14 (Python 3.9) on playlist** — succeeded for flat playlist, FAILED for watch pages ("The page needs to be reloaded", bot check). Fix: latest yt-dlp 2026.11.23 on Python 3.12 via uv.
2. **NewPipeExtractor v0.27.1 on desktop JVM** — succeeded: 380 items with pagination, audio streams (itag 140 m4a 128 kbps), HTTP 206 stream test.
3. **jaudiotagger 3.0.1 on desktop** — succeeded writing MP4 tags + `covr` to YouTube's fragmented M4A.
4. **jaudiotagger 3.0.1 on Android** — FAILED: `CannotWriteException: Unable to make changes to Mp4 file, incorrect offsets written difference was -137,152` on the fMP4 file (`moov` before `moof/mdat`). Desktop worked on the same bytes, so it is Android-specific (file-channel/offset verification path). Superseded by Mp4Tagger.
5. **MediaMuxer remux + custom ilst writer** — first attempt produced a file whose tags mutagen could not see. Cause: MediaMuxer adds a `moov/meta` (mdta) box; readers picked that instead of `udta/meta/ilst`. Fix: drop `moov/meta` while rebuilding `moov`. Verified title/artist/album artist/cover + valid audio.
6. **On-device sequential queue of 3** — 2 saved, 1 correctly failed (`ContentNotAvailableException` for `chinatown!` / `RwRi24WVV1k`; yt-dlp agrees). Took ~2.5 min, dominated by one slow connection.
7. **Per-connection throttle measurement (desktop curl)** — first single-connection fetch of a track ran at 32 KB/s (87 s), then repeated probes ran at ~4.2 MB/s (~35 Mbps) regardless of 1/2/4/8/16 connections. Conclusion: throttling is intermittent/URL-specific, so chunking is a safety net rather than a universal speedup; parallel tracks are the main win.
8. **Parallel tracks + 4-way range downloads (on device)** — 3-track queue (2 playable) completed in ~15 s including playlist fetch, files in `Music/yoyoyo1/`. Tags verified with mutagen.
9. **SAF folder picker** — `ACTION_OPEN_DOCUMENT_TREE` + persisted grant works. Android refuses some roots ("Can't use this folder", e.g. top-level `Download`); choosing a subfolder works. File written through the provider had correct tags; `MediaScannerConnection.scanFile` on the mapped real path added it to MediaStore.
10. **Repeat-run detection** — after downloading 2 tracks, deleting `download_history.xml` still marked them downloaded via the `Artist - Title` file-name fallback; history is re-recorded on match. Fetch shows `380 tracks • 378 selected • 2 downloaded`, downloaded rows have green checks and disabled checkboxes.
11. **MediaStore duplicates** — a second download with the same display name produced `(1)` files. Fix: delete any existing entry with the same `RELATIVE_PATH` + `DISPLAY_NAME` before insert.
12. **Space estimate** — 380 tracks ≈ 1.5 GB using duration × 16 KB/s + 220 KB; device reported 46.8 GB free of 105.5 GB. StatFs works on both primary storage and the SAF-mapped path.
13. **Background / screen-off download** — start with `autodownload 8`, immediately press HOME and POWER. Service was foreground (`isForeground=true`) throughout; 9 `.m4a` files completed in ~26 s with the screen locked. A separate run started the service only after HOME (playlist fetch still in progress) and also completed.
14. **Row alignment** — uiautomator showed identical checkbox bounds for all rows; the visual offset came from Material's checkbox dropping its 48 dp minimum-interactive slot when `onCheckedChange == null` (20 dp glyph vs 48 dp box). Fix: wrap both states in a fixed `Box(48.dp)` and keep the original design — normal checkbox on the left, green check icon on the right.
15. **Resume mid-track** — download with `autodownload 6`, poll `run-as ... cache/*.parts`, force stop at 1,670,689 of 3,012,739 bytes (chunks 557056/753185/327680/32768). Restarting the same command logged `Resuming raw_mkhRRLRUqLY.m4a: 1670689 of 3012739 bytes already on disk`, finished `DJ Anemia - archangel (Slowed).m4a`, removed the part directory and recorded history. Pulled file: valid AAC 44.1 kHz stereo, 185.99 s, cover + title/artist intact. Chunk files therefore serve as the resume journal; a partial track is never published.

## Decisions
- Use NewPipeExtractor (GPLv3) rather than re-implementing InnerTube + signature deciphering.
- Prefer `audio/mp4` (AAC) so M4A tagging is possible; fall back to WebM without tags.
- Remux fMP4 → regular MP4 with MediaMuxer, then append `udta/meta/ilst` to the trailing `moov` so no offsets move.
- Download: probe range support, then 4 concurrent byte ranges written into one `RandomAccessFile`; fall back to one connection on any problem.
- Run up to 3 tracks concurrently (`Semaphore`), progress aggregated over the whole queue.
- Destination: default MediaStore `Music/<playlist>` (indexed, no permission on API 29+); optional SAF tree stored in `SharedPreferences`, with playlist subfolder auto-created. Scan the mapped real path after SAF writes so players see the files.
- Volume label: `Phone` for `primary:` (or the MediaStore default), `SD card` for a removable SAF volume, `Storage` otherwise.
- Skip logic: one folder listing per run, matched against a videoId → file-name history, with a `sanitize("Artist - Title")` filename fallback for files from older versions; service re-checks before downloading.
- Size estimate is duration-based (128 kbps + cover), compared with `StatFs` free bytes; download disabled when the selection exceeds free space.
- Sequential/incremental remains simple; retries re-resolve stream URLs.

## Key files
- `~/Projects/YtMusicDL/app/src/main/java/com/ytmusicdl/app/FileDownloader.kt` — chunked parallel download.
- `~/Projects/YtMusicDL/app/src/main/java/com/ytmusicdl/app/DownloadSettings.kt` — destination preference, volume label, space.
- `~/Projects/YtMusicDL/app/src/main/java/com/ytmusicdl/app/DownloadHistory.kt` — downloaded-track detection.
- `~/Projects/YtMusicDL/app/src/main/java/com/ytmusicdl/app/DownloadService.kt` — parallel queue, retries, publish.
- `~/Projects/YtMusicDL/app/src/main/java/com/ytmusicdl/app/Mp4Tagger.kt` — remux + tag writer.
- `~/Projects/YtMusicDL/app/src/main/java/com/ytmusicdl/app/MainActivity.kt` — Compose UI + folder picker.
- Debug APK: `~/Projects/YtMusicDL/app/build/outputs/apk/debug/app-debug.apk`.
- Test artifacts: `~/Projects/ytmusic-dl/` (desktop harness, jvmtest Gradle project).
