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
- CI/CD runs unit tests, lint (debug/release), ktlint, detekt; builds APK and publishes GitHub releases.
- Build tooling: AGP 9.5.3, Gradle 9.9.3 (wrapper), compile/target SDK 37.
- Google Play ready (v1.10 / versionCode 12): `./gradlew bundlePlay` produces the upload-key-signed AAB; declarations, listing text, icon, feature graphic and screenshots live in `docs/play/`.

## Build
- `./build_apk.sh`
- Manual: `ANDROID_HOME=... ./gradlew assembleDebug`

## Key Stages
| Stage | Result | Notes |
|---|---|---|
| Core playlist download + metadata/tagging | Done | NewPipeExtractor + OkHttp + MediaMuxer remux + MP4 ilst tags. |
| Parallel downloads / folder picker / space / skip existing | Done | 3 parallel tracks, 4 range connections/stream, SAF destination, space estimate, history-based skip. |
| Unavailable track handling | Done | `UNPLAYABLE`/ContentNotAvailable treated as unavailable (no retry, grey UI). |
| Login/cookies/SAPISIDHASH/WebView/import experiments | Reverted | Tried for restricted/unplayable tracks; did not reliably fix YouTube-side unplayable cases. Reverted by request. |
| Saved playlist dedup fix | Done | Normalize playlist URL (`list=`), dedup by label+URL+destination. |
| Single video audio/podcast download | Done | Video URL fetches as single track; metadata uses channel/title. |
| Video download mode + quality | Done | Progressive video+audio preferred; adaptive video-only+audio mux fallback. |
| Mode-aware checkmarks | Done | Download history records mode; UI refreshes on mode switch. |
| Original audio selection fix | Done | Preferred ORIGINAL audio track type over dubbed tracks. |
| Download resilience | Done | Keep chunk `.parts` on transient failures; single-stream Range resume/retries; parallel adaptive A/V download. |
| Download detection/publish hardening | Done | Mode-keyed history, canonical name matching, sync history writes, stale prune, actual provider filename recording, MediaStore audio->Music/video->Movies. |
| QA/static analysis in CI | Done | Android lint debug/release clean, ktlint, detekt, QA report artifacts; GitHub Actions updated to Node 24-compatible versions. |
| Gradle/AGP upgrade | Done | Upgraded wrapper 8.13->8.14.8->9.9.3; migrated AGP 8.13.2->9.5.0 with AGP 9 built-in Kotlin (removed `org.jetbrains.kotlin.android`). Full QA build and device smoke tests passed. |
| Unit tests baseline | Done | Added JUnit 4 test setup and `ModelsTest` covering `sanitizeFileName`, `playlistFolder`, `canonicalName`, and `videoIdFromUrl`. |
| Orientation refetch fix | Done | Guarded `MainActivity` playlist intent hook with `savedInstanceState == null` to avoid unnecessary refetch on config changes. |
| Cross-mode checkmark/permission fix | Done | Tagged `DownloadService` progress with `DownloadMode` and filtered UI progress by current mode; added `READ_MEDIA_AUDIO/VIDEO` and `READ_EXTERNAL_STORAGE` (max 32) for MediaStore existing-file detection. |
| Session restore semantics + notification reopen | Done | UI snapshot is restored only when the same Android task survived (system kill/standby); user swipe-away/back removes the task, so the next launch starts clean. Notification now has a single-top `contentIntent` that resumes the existing activity with live download state. |
| HarmonyOS smoke test | Done | Verified on HUAWEI DBY-W09 (HarmonyOS 3.0 / EMUI 13, Android 12 SDK 31): playlist fetch, single audio download/tagging, single 144p video download, orientation no-refetch, and cross-mode checkmark behavior passed. |
| Existing-file recognition fallback | Done | Added a conservative title/artist similarity pass plus Unicode separator normalization, so files downloaded before the history existed are recognised even when NewPipe exposes the YouTube channel name instead of the song artist. Exact full-name matches always take priority; ambiguous candidates are rejected. |
| QA warning cleanup | Done | Cleared lint/QA warnings: upgraded to compile/target SDK 37, added `READ_MEDIA_VISUAL_USER_SELECTED` for Android 14 selected-photos access, bumped lifecycle Compose deps to 2.11.1, kept `libandroidx.graphics.path.so` debug symbols to silence strip warning, enabled Gradle configuration cache, and updated build script/README/CI SDK versions. Full QA and device smoke checks passed. |
| Pause/resume/stop downloads | Done | Added queue controls: Pause keeps partial temp/.parts for resume; Resume restarts pending items; Stop cancels and clears incomplete temp/cache partial files only (published/downloaded files untouched). UI shows Pause/Resume/Stop + paused/stopped statuses. Added publish guard to avoid publishing if user stopped/paused during blocking IO. Verified locally (unit tests, lintDebug, ktlintCheck, detekt, assembleDebug) and on RMX2001 (Android 11): start video download -> Pause showed paused state -> Resume restarted -> Stop cleared temp raw/.single cache files and left no published/history entry. |
| Configurable parallel downloads | Done | Added user-configurable simultaneous download count (default 3, min 1, max based on device CPU cores capped at 16). Stored in DownloadSettings; DownloadService uses configured value for semaphore. UI shows +/- control in download bar. Verified locally (compile/tests/lint/ktlint/detekt) and on RMX2001: control visible, +/- updates value. |
| APK size reduction + minified release | Done | Removed `material-icons-extended` (replaced 4 icons with local vector drawables), enabled R8 minify+resource shrinking for release (debug-signed for direct install), added conservative ProGuard rules (Rhino/NewPipe/OkHttp/Android desugaring). Switched build script/CI/README to release APK. Release APK: ~2.3MB (was ~19MB debug). Verified release APK installs and fetch works on RMX2001 (API 30); fixed URLDecoder desugaring issue by keeping `desugar_jdk_libs_nio`. QA passed. |
| Smoke test script | Done | Added `scripts/device_smoke_test.sh` with device/local lock, wake/mute, UI dump retries, artifact cleanup, and core-flow assertions (fetch/mode/download controls/saved playlists/logcat). Handles no-SD-card default storage and fast-download timing best-effort. PASS on RMX2001 after share-intent changes (2026-12-13). |
| Share/View intent handling | Done | Added ACTION_SEND text/plain and VIEW YouTube intent filters; MainActivity extracts YouTube URL from share/view/extra and auto-fetches. Added unit tests for URL extraction. ADB-verified on RMX2001 (VIEW + SEND auto-populated URL and fetched track). |
| Download blocking during checks + race hardening | Done | Download/Retry/Resume/destination/rename/recheck/saved-playlist actions disabled (and guarded in ViewModel/Service) while `loading`/`checkingDownloads`; pause recheck counts as checking; selection edits during a scan win; new fetch cancels stale fetch/scan; service ignores duplicate START/RESUME/PAUSE/STOP, always promotes foreground starts, and a restored queue cannot overwrite a fetch or intercept a fresh start; pause/stop during initial scan cannot leave a ghost queue; Wi-Fi-only waiting queue persisted. Local release script `scripts/release.sh` mirrors CI release format and prunes to 5 newest. Verified by full gate + RMX2001 smoke and release `build-38-08094a6`. |

## Experiments / Findings
- **Unplayable YouTube tracks:** Some tracks return `UNPLAYABLE` with no audio streams across clients; treated as unavailable, not app failure.
- **Auto-dubbed audio:** YouTube can expose multiple audio languages with same bitrate; selecting by bitrate alone picked dubbed audio. Fix: prefer `audioTrackType == ORIGINAL`, then bitrate.
- **Connection resets / slow downloads:** Chunked failures previously discarded parts and fell back to single from-zero; single path had no resume. Fix: keep `.parts` for retry resume, add Range resume/retry in single path, download adaptive video+audio in parallel.
- **Download recognition mismatch:** Filename/history mismatches can leave files on disk unrecognized. Title-only fallback and history reconciliation help; verify destination scan carefully after history changes.
- **Cross-mode progress bleed:** `DownloadService` progress was keyed by `videoId` only; DONE state from one mode could show as downloaded in another. Fix: include `DownloadMode` in `ItemProgress` and filter by current mode in UI.
- **MediaStore scan permissions:** On scoped storage (API 29+), existing-file detection needs read media permissions; missing `READ_EXTERNAL_STORAGE`/`READ_MEDIA_*` caused empty MediaStore scans. SAF/DocumentFile detection unaffected.
- **User-close detection:** Samsung One UI (Android 16) kills the process on swipe-away without calling `Activity.onDestroy` or `Service.onTaskRemoved`, so callback-based clearing failed. Reliable signal: persist the activity `taskId` with the snapshot and restore only when the same task id is present next launch (a system kill keeps the task; swipe/back removes it). A monotonic `SystemClock.elapsedRealtime()` stamp guards against task-id reuse after reboot. Verified on SM-M346B: `am kill` restores, recents swipe/back starts fresh.
- **Unrecognised existing files (history gap):** A 381-track playlist showed 302 downloaded while its folder held 344 valid files. 42 files had no history entry because they pre-dated history tracking. The old fallback compared the playlist artist/title with the file name; NewPipe returns the YouTube channel (e.g. a channel-style uploader name) as `Track.artist`, so the comparison failed even when the title was identical. Fix: keep exact name matching first, then run a conservative similarity pass with Unicode-aware tokens, noise-word removal (`feat`/`official`/`video`/...), compact artist matching, and a unique-best margin. An exact distinctive title is accepted when the artist is a channel alias; generic single-word titles still require an artist match. Verified on the real library: `381 tracks • 37 selected • 344 downloaded`, and all 344 history entries had >=50% title-token overlap with their track (no false assignments).

- **Dependency audit (2026-12-21):** newer versions exist (okhttp 5.5.1, Compose BOM 2026.12.00, core-ktx 1.20.0, documentfile 1.1.0, lifecycle 2.12 RCs), but the pinned set is stable and Play does not require the latest libraries. Not upgraded: major-version churn (okhttp 5, Coil 3) outweighs the benefit without a user-visible fix. `desugar_jdk_libs_nio` 2.1.5 is current.
- **OkHttp security review (2026-12-21):** upgraded 4.12.0 -> 4.12.1, which blocks the CA certificates affected by the 2026 key leak (CVE-2026-111943 mitigation). CVE-2026-129482 (CertificatePinner trailing-dot bypass) does not apply: the app uses no certificate pinning.
- **NewPipeExtractor v0.27.2 experiment:** it is compiled with Kotlin 2.5.0 metadata, which the project's Kotlin 2.3.21 compiler rejects ("incompatible metadata", stdlib 2.5.0). Reverted to v0.27.1; upgrading needs a full Kotlin/Compose toolchain bump first.

## Batch log
- 2026-12-13: Full gate (testDebugUnitTest, lintDebug, ktlintCheck, detekt, assembleRelease) passes; release R8 minify active; release APK ~2.3MB.
- 2026-12-13: Commit follow-ups (fetchJob cancel + CancellationException rethrow, Models.kt URL helper extraction with ModelsTest coverage, .gitignore `.kotlin/` cache) verified by clean-tree check; all gates pass.
- 2026-12-13: Dependency audit: all declared dependencies (Coil, DocumentFile, coroutines, activity-compose, lifecycle, core-ktx, OkHttp) are used in sources; no unused dependencies found.
- 2026-12-13 14:37:19+03:00: Long-run session started (user-requested 10 hours). Stop condition: 2026-12-14T00:37:19+03:00. Will work in verified batches until stop time.
- 2026-12-13 14:45+03: Committed `42825e3` README release-APK wording + tracking update. Full gate green before commit.
- 2026-12-13 14:55+03: Committed `73c795e` removed unused `DownloadHistory.fileNameOf` and `FileDownloader.discardParts`. Full gate green.
- 2026-12-13 15:05+03: Committed `6ac438f` fixed pause/stop queue accounting: canceled tasks no longer increment finished count or overwrite paused/stopped notification; added shared `checkCanceled()` guard. Full gate green.
- 2026-12-13 15:10+03: Device smoke on RMX2001 (DIPR65LFFQEM9PP7, Android 11) initially failed on false-positive fatal logcat from `svc power stayon` shell crash (not app). Fixed smoke script; rerun PASS.
- 2026-12-13 15:12+03: Committed `f26b369` smoke script builds release APK and filters fatal logcat to app-specific lines. Smoke PASS on RMX2001.
- 2026-12-13 15:18+03: Committed `be244ac` FileDownloader resets oversized chunk .part files before resume. Full gate green.
- 2026-12-13 15:22+03: Committed `52febe3` PlaylistLibrary.normalizeUrl unit tests. Full gate green.
- 2026-12-13 15:25+03: Committed `a49a5a0` stale orphaned cache temp cleanup on fresh download start (>24h raw/muxed/tagged/cover). Full gate green.
- 2026-12-13 15:35+03: Committed `09b5d24` disabled Download/Retry while a queue is active (UI + ViewModel guard). Smoke PASS on RMX2001 after install.
- 2026-12-13 15:42+03: Committed `e014707` DownloadSettings.estimateBytes unit tests. Full gate green.
- 2026-12-13 15:50+03: Committed `3adafe5` videoIdFromUrl handles shorts/live/embed/v and case-insensitive markers; added tests. Full gate green.
- 2026-12-13 15:53+03: Committed `8487e30` canonicalName decodes &nbsp;/&#160;; added tests. Full gate green.
- 2026-12-13 15:55+03: Committed `2c83285` extractYouTubeUrl angle-bracket test. Full gate green.
- 2026-12-13 16:00+03: Device smoke PASS on RMX2001 (release APK) after videoIdFromUrl/canonicalName/Models test batches; artifacts cleaned.
- 2026-12-13 16:05+03: Committed `65346f5` and `c596649`: tightened looksLikeYouTubeUrl to parsed http(s) host allowlist (youtube.com/*.youtube.com/youtu.be), blocking spoofed hosts/schemes; regression tests added. Full gate green.
- 2026-12-13 16:10+03: Committed `837d335` startForeground uses ServiceCompat with FOREGROUND_SERVICE_TYPE_DATA_SYNC. Smoke PASS on RMX2001.
- 2026-12-13 16:15+03: Committed `558e892` stale-cache cleanup skips unknown mtime (0). Full gate green.
- 2026-12-13 16:18+03: Committed `1979e56` filename base avoids blank artist/title separators. Full gate green.
- 2026-12-13 16:20+03: Smoke PASS on RMX2001 after foreground-type/filename batches.
- 2026-12-13 16:22+03: Committed `2c904b0` initial queue notification uses indeterminate progress. Full gate green.
- 2026-12-13 16:23+03: Committed `33cc8e8` clearer "Nothing new to download" completion message. Full gate green.
- 2026-12-13 16:23+03: Committed `8937e85` README feature updates (retry/share intent/notification actions). 
- 2026-12-13 16:23+03: Smoke PASS on RMX2001 (release APK) after latest batches; artifacts cleaned.
- 2026-12-13 16:28+03: Committed `86cf528` extractYouTubeUrl unescapes &amp; in shared URLs; test added. Full gate green.
- 2026-12-13 16:30+03: Committed `63e2499` youtu.be si-param videoId test. Full gate green.
- 2026-12-13 16:31+03: Committed `0c777c7` smoke script uses TMPDIR for local lock/build log; syntax+smoke PASS.
- 2026-12-13 16:36+03: Committed `0c665bf` restored READ_MEDIA_VISUAL_USER_SELECTED (Android 14 selected-access compat), suppressed false-positive lint warnings, annotated ServiceInfo dataSync constant. Full gate green; smoke PASS on RMX2001.
- 2026-12-13 16:50+03: Committed `79fd5f5` smoke script logs installed app version. Smoke PASS.
- 2026-12-13 16:52+03: Committed `8b3deef` cleanArtist unit test. Full gate green.
- 2026-12-13 16:55+03: Committed `8bee65a` unicode sanitizeFileName test. Full gate green.
- 2026-12-13 17:00+03: Periodic smoke PASS on RMX2001; full gate green (cache). No new code issues found in audit.
- 2026-12-13 18:55+03: Re-synced canonical Agent_Instructions (`1c76fd7`); found unapplied smoke-cleanup directive (`0544b3e`). Updated `scripts/device_smoke_test.sh` to force-stop app and send sleep keyevent on exit (`065fe24`); smoke PASS and device confirmed asleep.
- 2026-12-13 20:42+03: Fixed smoke timeout hang (macOS timeout) with python3/shell watcher (`220cb10`,`eb08499`,`71e871b`); smokes PASS.
- 2026-12-13 21:39+03: Synced canonical repo (`f0d8061` "Block redundant rebuild and smoke loops"). Committed onDestroy foreground cleanup (`f79a226`, gate green). Updated smoke script to skip rebuild when APK is current (`bac130f`); RMX2001 smoke PASS.
- 2026-12-13 22:20+03: Updated canonical instructions/skill for FIFO device smoke queue (`e44f799`, pushed). Implemented FIFO queue tickets in `scripts/device_smoke_test.sh` (`d2f3abe`); bash -n and RMX2001 smoke PASS.
- 2026-12-13 22:28+03: Fixed smoke local-lock cleanup leak on non-owned exit paths (`dd0c5c4`); bash -n and RMX2001 smoke PASS.
- 2026-12-13 23:05+03: Guarded notification publish against SecurityException (`32d3a3d`), skipped autodownload when queue active (`1425c38`), made notification throttle volatile (`760dd65`), pushed.
- 2026-12-13 23:30+03: UI: show current track name in download controls (`7704b0c`).
- 2026-12-13 23:45+03: Made download notification lockscreen-visible/silent (new channel `downloads_progress`, PUBLIC/PROGRESS) (`3f3ab78`), hid timestamp (`bc180b7`), showed failed counts in controls/notifications (`436df86`), pushed; RMX2001 smokes PASS.
- 2026-12-13 23:55+03: Clarified empty-state copy for video links (`3483d46`); removed stale legacy notification channel (`90786d2`).
- 2026-12-14 00:05+03: Simplified smoke wake sequence (removed menu/swipe-up flake) (`2ed2638`); bash -n + RMX2001 smoke PASS. Added selected-duration summary and predictive back (`4bbe33d`); gate + RMX2001 smoke PASS. Pushed verified commits.
- 2026-12-14 01:15+03: Handled stale HTTP 416 resume ranges in FileDownloader (`e61f4be`) + ktlint formatting fixes; full gate + RMX2001 smoke PASS; pushed.
- 2026-12-21 16:40+03: Long-run session (stop 2026-12-22 02:35:19+03). checkout_directives: Agent_Instructions synced (45acb43, already up to date), skills linked (6 ok), ~/.claude/CLAUDE.md already matched. Installed latest release on SM_M346B2/DBY_W09 earlier. Added regression tests for download-match duration tolerance/title-token identity (`a2aaa21`); full gate PASS. No push (no explicit confirmation this session).
- 2026-12-21 16:55+03: Improved DownloadHistory similarity fallback to retry full candidate pool when duration-filtered pool has no confident match (`170f7f6`); full gate PASS.
- 2026-12-21 17:00+03: Investigated pause/resume bug report. Fixed FileDownloader single-download cancellation deleting partial temp (broke pause/resume byte resume); now keeps partial on cancel and relies on service stop-cleanup (`5fe1192`). Fixed MainActivity downloaded-marker refresh to run on pause and finished-count progress (preserve selection, no checking flicker). Full gate PASS. Not pushed (no explicit confirmation).
- 2026-12-21 17:06+03: Preserved paused item progress on resume (`98f41f4`) and reset paused flag on service destroy + extended duration-match tests (`019d153`). Full gates PASS. Pushed verified commits to origin/main with user confirmation.
- 2026-12-21 17:20+03: SAF publish now overwrites existing document in place to avoid delete-before-write loss (`482802d`); small test/doc/refactor batches (`4ff535b`, README/tracking). Consolidated download cancellation checks (`ec27a20`). Full gates PASS; pushed verified code commits.
- 2026-12-21 18:45+03: Long-run session started (stop 2026-12-22 14:00+03), goal: Google Play readiness + optimization. CI run 50836741889 finished successfully and published `build-36-9682195` (versionCode 10 / 1.8), so no duplicate manual release.
- 2026-12-21 18:46+03: Generated upload key outside the repo (`~/.android/ytmusicdl-upload.jks`, properties chmod 600); release signing config added (`f458ce4`). Play docs written (`c459ca4`) and in-app About/privacy dialog added (`169f85f`). Splash screen + 48dp rename touch target + `MainTopBar` extraction (`fbcf50c`); back handling on the library page and cancellable retry backoff (`c813e65`). Added upload-key-signed `play` build type (`83f74bc`), rendered the 512px Play listing icon (`008fb6b`), and extended the smoke script to check the About dialog and recover from signature mismatches (`72dc75a`). `bundlePlay` produced a signed `app-play.aab`; full gate green.
- 2026-12-21 19:30+03: OkHttp dispatcher raised to 64 requests/host so 4 chunk connections x parallel tracks are not serialized. Extracted all user-facing UI/notification text into `strings.xml` (plurals for track counts), moved `formatBytes`/`formatDuration` to `Models.kt` (adds hours), added unit tests, throttled post-track media rescans to 5s, fixed destination state after loading saved playlists, and capped the download panel to a scrollable 50% of screen height for landscape/large fonts.
- 2026-12-21 19:50+03: Final Play batches: startup history prune checks history before scanning (`2892a0c`), shared text/html accepted, progress updates throttled to ~4/s per track (`2ba5b1d`), matching-confidence tests added. Smoke now verifies About/licenses/delete-confirm/back and captures stable Play screenshots; cold-start time is logged. Full gate and RMX2001 smoke PASS on v1.9 (versionCode 11).
- 2026-12-21 20:20+03: Added a filter field for playlists with >8 tracks (`filterTracks` pure helper + unit tests). Smoke now checks real landscape rotation (`wm set-user-rotation`), proves the capped download panel scrolls to the Download button, restores portrait, and cold start measured 357ms. Added `docs/play/testing.md` (automated + manual matrix). Pinned dependencies audited: newer majors available but not upgraded (no user-visible fix).
- 2026-12-21 20:45+03: Final verification round: smoke covers 1.5x font scale, session-restore after `am kill` (restore assertion passes; pid check warns when the process survived) and a VIEW intent from an external link; all PASS with cold starts 357-742ms. Escaped LIKE wildcards in the pre-Android-10 media scan (`0e65027`). NewPipeExtractor v0.27.2 tried and reverted (needs Kotlin 2.5). Final artifacts: APK 2.42MB (debug-signed), `app-play.aab` 5.47MB (upload-key signed), mapping 39MB.
- 2026-12-21 21:15+03: Feature batch: Theme selector (System/Light/Dark, persisted) in the About dialog and Wi-Fi-only downloads (download-bar switch; the service waits with a paused notification on metered networks). Small fixes: pre-Android-10 DURATION projection, SAF \"wt\" fallback, resolved cover thumbnail, duplicate setOnlyAlertOnce. Added @Immutable to UI state models for Compose skipping and ThemeMode parsing tests.
- 2026-12-21 21:25+03: Added track sorting (Playlist order / Title / Duration) next to the filter, with `sortTracks` unit tests, and 4 JVM tests for the HTTP downloader (chunking, chunk resume, single-stream resume, no-range fallback). Manually device-verified on RMX2001 with a 14-track playlist: filter narrows to the matching track, Title sort reorders alphabetically; device restored to portrait/default font and put to sleep. Wi-Fi-only waiting branch remains device-unverified (needs a metered network).
- 2026-12-21 21:40+03: Multi-track queue verified on RMX2001 (14-track playlist, autodownload 3): parallel downloads ran, Pause showed "Paused • 0/3 done" with Resume, Resume continued without deadlock (join handoff), and all 3 tagged M4A files were published to `Music/<playlist>`. Test files removed; device asleep.
- 2026-12-21 22:10+03: Persisted download queue (was the last known limitation): `DownloadQueueStore` saves tracks/mode/status atomically (24h max age) on start, pause, timeout and each track completion, and clears it on stop/completion. On relaunch the queue is restored as paused with its tracks and Resume/Stop; RUNNING items become PAUSED. Track JSON codecs moved to `Models` (tests), snapshot round-trip tests use a real `org.json` test dependency. Device-verified on RMX2001: 14-track autodownload -> pause -> force-stop -> relaunch restored the paused queue -> Resume continued.
- 2026-12-21 22:40+03: Notification updates throttled to 1/s (was 400ms) to cut SystemUI wake-ups; CHANGELOG/testing docs updated for queue restore. RMX2001 smoke PASS (cold start 579ms).
- 2026-12-21 22:35+03: Added a launcher shortcut for saved playlists (`open_library` extra -> pager request) and the current track title as the download notification subtext. Device-verified: `dumpsys shortcut` lists the shortcut and it opens the library page; the notification subText showed the active track during a 3-parallel download.
- 2026-12-21 22:50+03: About dialog content scrolls for landscape/large fonts. Smoke retries `am kill` for up to 30s and reports whether the process was actually killed (RMX2001 still refuses, so the restore assertion remains best-effort there; queue restore is verified separately). Smoke PASS.
- 2026-12-21 23:00+03: Downloaded tracks can be tapped to open in a media player (SAF or MediaStore URI with read grant; snackbar when unresolvable) and the running panel shows a remaining-time estimate from the current session rate (`estimateRemainingMs` + tests). Device-verified on RMX2001: 14-track parallel download completed, ETA showed "~<1 min left" at 11/14, and tapping a downloaded row opened the system chooser (Music/VLC/YouTube Music).
- 2026-12-21 23:20+03: Added a manual "Recheck downloads" action next to the playlist name; opening a downloaded file now resolves the URI and MIME off the main thread. Device-verified on RMX2001: recheck kept the track recognized and tapping a downloaded row still opened the system player chooser. Smoke PASS.
- 2026-12-21 23:15+03: Long-run session started (stop 2026-12-22 14:00+03), continuing features/audits/optimizations on v1.9. Only RMX2001 is connected (Android 11).
- 2026-12-21 23:40+03: Added download-speed reporting (`FileDownloader.Progress` with bytes/s -> `ItemProgress.bytesPerSecond` -> UI) and the playlist owner line. Extracted the SAF/MediaStore publishing, cover and A/V mux code into `MediaPublisher` and the per-track queue body into `runTrack` (DownloadService back under detekt size/length limits); shared user agent in `Models`.
- 2026-12-21 23:55+03: Added `androidResources.localeFilters` (English-only UI) - release APK 2.46MB -> 2.33MB. Smoke now stops a queue restored from an earlier run at launch and wakes the device on every dump retry (this device sleeps aggressively). RMX2001 smoke PASS.
- 2026-12-21 23:55+03: Validated the signed Play AAB with bundletool 1.18.3 (`validate` OK), generated device APKs (per-ABI 2.22-2.23MB) and installed/launched them on RMX2001 - the exact Play delivery path works.
- Known limitation: restored queue entries expire after 24h and a user Stop/completion clears them; in-flight chunks still resume from `.parts`/`.single`.
- 2027-01-02 00:50+03: Released v1.10 (versionCode 12) locally via `scripts/release.sh`: full gate green, RMX2001 smoke PASS (cold start 371 ms; `am kill` restore assertion still warns because the process survives), pushed `08094a6`, published `build-38-08094a6` with `app-release.apk` (2,331,035 bytes, sha256 `63b4c727ff45e4d74cda43638ebc1bffd2b31ff71cb9734daeeea1099ddc37f4`) and pruned `build-26` to keep the 5 newest releases. AAB `app/build/outputs/bundle/play/app-play.aab` and mapping built for Play upload.
- 2026-12-22: Implemented checking-state download blocking and race hardening (ViewModel/Service/UI + pure can* guards and selectionAfterScan tests). Release 1.10 (versionCode 12) prepared; local release script `scripts/release.sh` runs gate/build/device smoke, pushes the verified commit, publishes `build-<n>-<sha>` with the APK and prunes old releases. Also closed the restore-vs-start race (restored queue no longer overwrites an in-flight fetch or intercepts a queued ACTION_START).

## Play Readiness To-Do
| Task | Status | Last state | Next action |
|---|---|---|---|
| Release/upload signing (keystore outside repo) | completed | Upload key at `~/.android/ytmusicdl-upload.jks`; `play` build type signed with it; `release` stays debug-signed for direct installs | Back up keystore/password |
| AAB build (`bundlePlay`) + mapping upload docs | completed | `app/build/outputs/bundle/play/app-play.aab` verified signed; mapping at `outputs/mapping/play/mapping.txt` | Upload mapping with each Play version |
| Privacy policy + Data safety + listing docs | completed | `docs/play/*` written; in-app About dialog links the policy | Publish privacy policy URL |
| Permissions declarations rationale | completed | `docs/play/permissions-declarations.md` | Fill Play Console declaration |
| Accessibility (content descriptions, touch targets) | completed | 48dp rename target, all UI text externalized, download panel scrolls within half the screen | Keep audit on new UI |
| Edge-to-edge/splash/predictive back polish | completed | Splash screen added; BackHandler on library page; edge-to-edge already on; device-verified | - |
| Performance: recomposition, IO, wake lock | completed | Retry backoff cancellable, wake lock renewed per track, FGS timeout handled, dispatcher raised to 64/host, post-track scans throttled, download-bar state memoized | Measure on a long playlist if needed |
| APK/AAB size optimization | completed | R8 app keep removed, nested licenses excluded: APK ~2.4MB, play AAB ~5.4MB | - |
| Security intent hardening | completed | playlist extra validated, autodownload capped, SAF path canonicalized, pending intents immutable | - |
| More unit tests | completed | Added formatBytes/formatDuration/uniqueFileName/entity/confidence tests | Keep adding per bug fix |
| Version bump + release | completed | v1.10 (12 / 1.10) released locally as `build-38-08094a6` via `scripts/release.sh` (APK 2,331,035 bytes; AAB + mapping built for Play) | Upload the v1.10 AAB + mapping to Play Console and fill declarations |

## Notes
- Keep PII/secrets out of repo (no device serials, tokens, cookies, personal paths).
- Test on real device before release when possible.

## Session handoff (2026-12-21)
- `main` is pushed; the user authorized pushing verified commits. v1.9 includes Play readiness, new features and optimizations.
- Final artifacts: `app/build/outputs/apk/release/app-release.apk` (debug-signed, direct install) and `app/build/outputs/bundle/play/app-play.aab` (upload-key signed, versionCode 11 / 1.9); mapping at `app/build/outputs/mapping/play/mapping.txt`.
- Verified: full gate (unit tests, lintDebug, lintRelease, ktlint, detekt, assembleRelease, bundlePlay) and repeated RMX2001 smoke runs plus manual checks (multi-track parallel download with pause/resume, queue restore after force-stop, landscape + large font, filter/sort, launcher shortcut, open in player, notification subtext).
- Pending on the user: upload the AAB + mapping to Play Console (internal testing first) and fill the declarations from `docs/play/`.

