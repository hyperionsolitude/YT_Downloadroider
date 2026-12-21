# Code and release review (v1.9)

A snapshot audit of the app at version 1.9 (versionCode 11). It lists what
was verified, what is known to be weak, and what to do next.

## Verdict

The app is in good shape: it builds reproducibly, the full QA gate and
on-device smoke tests pass, and it is ready for a Play internal testing
upload. The main risks are external (YouTube extraction changes and Play
policy) rather than internal correctness.

## Build and tooling

- AGP 9.5.x with built-in Kotlin (2.3.21), Gradle 9.9.3, JDK 17, compile and
  target SDK 37, min SDK 26.
- R8 minify + resource shrink + English-only locale filter; release APK
  ~2.33 MB, Play AAB ~5.4 MB.
- `assembleRelease` is debug-signed for direct installs; `bundlePlay` is
  signed with the upload key kept outside the repo.
- No unused declared dependencies; `desugar_jdk_libs_nio` is current.

## Correctness and reliability

Strengths:

- Downloads resume from `.parts` chunks and `.single` partial files; a stale
  416 range restarts cleanly.
- Publishing never overwrites another track's file (history-aware, unique
  fallback names) and writes MediaStore entries with `IS_PENDING`.
- The queue is persisted and restored as paused after a process kill, with
  partial data reused.
- Atomic writes for the UI snapshot, playlist library and queue prevent
  half-written state.
- Foreground-service timeouts pause the queue instead of crashing; the wake
  lock is renewed per track.

Known weak spots:

- **Android 8/9 runtime is untested.** The pre-Q code paths (path-based media
  scan, direct file publishing, legacy permissions) are reviewed and fixed but
  no API 26-28 device has run this version.
- **MediaMuxer interleaving:** adaptive mux writes all video samples and then
  all audio samples. It works on tested devices but is not optimal for strict
  players.
- **Single-video metadata** uses the channel name as artist, so recognition of
  those files relies on the title-only path.
- **Restored queue edge cases:** if a snapshot and a queue disagree (a new
  playlist fetched after a queue was paused), the UI shows the snapshot while
  the queue belongs to older tracks. The queue is still stoppable.
- Legacy history entries without a mode are guessed from the file extension.

## Security and privacy

- Only `MainActivity` is exported; incoming links are validated against an
  allowlist of YouTube hosts, `autodownload` is capped, and `open_library`
  is a boolean-only extra.
- Pending intents are immutable; no dynamic receivers; no WebView.
- Cleartext traffic is disabled; all requests use HTTPS through OkHttp.
- SAF document ids are canonicalised to prevent `..` escapes; LIKE wildcards
  in media queries are escaped.
- No analytics, ads or tracking SDKs; `allowBackup` is off.
- Playlist URLs, download history and settings are stored unencrypted in
  app-private storage. That is normal for this data, but worth knowing.
- OkHttp is 4.12.1 (includes the 2026 CA blocklist). The certificate-pinning
  CVE does not apply (no pinning). No other known relevant advisories; the
  bundled Rhino runs only the JS needed for YouTube stream URLs.

## Performance and battery

Implemented:

- OkHttp dispatcher allows 64 requests per host so parallel chunk downloads
  are not serialized.
- Progress updates are throttled (~4/s per track), notifications 1/s,
  post-track media rescans 5 s, and download-bar derived state is memoized.
- Compose UI state models are `@Immutable`, so subtrees skip recomposition.
- The wake lock is only held while downloading and is renewed per track.
- Startup history pruning is skipped when there is no history.

Measured: cold start 338-742 ms on a low-end RMX2001 (Android 11). Frame
statistics are not available on that device (`dumpsys gfxinfo` reports no
frames), so jank could not be profiled there.

Remaining ideas: per-track cancellation/retry, a persisted speed history for
a more accurate ETA, and a tablet two-pane layout.

## Test coverage

- JVM: models/helpers, matching heuristics, settings estimates, playlist
  library URL handling, queue snapshot JSON, and a real-HTTP downloader suite
  (chunking, chunk resume, single resume, no-range fallback).
- Device smoke (`scripts/device_smoke_test.sh`): launch, About/licenses/theme,
  fetch, recheck, select all/clear, landscape rotation and panel scrolling,
  1.5x font, audio/video mode, download + pause/resume/stop, temp cleanup,
  saved playlists, delete confirmation, back, session restore assertion and a
  VIEW intent. It cleans up and sleeps the device.
- Manual checks this cycle: 14-track parallel download with pause/resume, queue
  restore after force-stop, filter/sort, shortcut, open-in-player, speed/ETA.

Gaps: no instrumented Compose tests, no Robolectric tests of the media scan,
and no API 26-28 device run.

## Google Play readiness

- Signed AAB, mapping file, privacy policy (in-app and docs), data-safety and
  content-rating answers, permission rationales, listing text, icon, feature
  graphic and screenshots are prepared (`docs/play/`).
- Policy risk: downloading YouTube content can conflict with YouTube's Terms
  of Service and Play's intellectual-property policy regardless of code
  quality. A neutral name/icon and clear in-app rights notice lower the risk;
  expect review questions.
- Existing direct-install users are debug-signed, so a Play install requires an
  uninstall first (app data lost, downloaded media unaffected).

## Recommended next steps

1. Upload `app-play.aab` + `mapping.txt` to internal testing and run the
   pre-launch report.
2. Run the manual matrix in `docs/play/testing.md`, especially on Android 8/9
   and a tablet if available.
3. Add per-track cancel/retry to the queue if users ask for it.
4. Consider a tablet two-pane layout and translations (the string resources
   are ready).
