# Changelog

## 1.10 (versionCode 12)

Safety fixes around checking for already-downloaded files.

### Fixes

- Download, retry, resume, destination, rename, recheck and saved-playlist
  actions are disabled (and guarded in the queue/UI logic) while the app is
  fetching metadata or scanning the destination for downloaded files. No more
  silent taps or starting a queue while a scan is still running.
- Track selections made while a scan runs are preserved instead of being
  overwritten when the scan finishes; a cleared selection stays clear.
- Starting a new fetch cancels the previous fetch/scan so stale metadata can no
  longer overwrite the list, saved playlist or auto-download.
- The download service ignores duplicate start/resume taps and stale
  notification actions, always promotes foreground starts (no Android
  foreground-service timeout crash), and pause/stop during the initial
  destination scan no longer leaves a ghost running queue. Wi-Fi-only waiting
  queues are persisted.
- The pause-triggered folder recheck now also counts as "checking", keeping
  Resume blocked until it completes.
- A queue restored in the background can no longer overwrite a playlist fetch
  started at launch or a download started immediately after launch (race
  between queue restore and service start).
- Local release script `scripts/release.sh` builds, gates, optionally
  smoke-tests and publishes GitHub releases (pruning to the 5 newest), matching
  the previous release format without waiting for the scheduled workflow.

## 1.9 (versionCode 11)

Download reliability and Google Play readiness.

### Downloads

- Pause/resume/stop hardened: paused tracks keep their progress and partial
  data, stop clears only incomplete temp files, and retry backoff is now
  cancellable so pause/stop reacts immediately.
- Foreground-service timeouts (Android 15+ dataSync limit) pause the queue
  gracefully instead of crashing; the wake lock is renewed per track.
- Very large playlists no longer risk the Binder intent limit.
- The download queue survives a process kill (up to 24 hours): relaunching
  shows it paused with Resume/Stop, reusing partial files.
- Files are only overwritten when they belong to the same track; tracks with
  identical artist/title get a free `name (1)` name instead of destroying each
  other.
- Existing-file detection now works on Android 8/9 too (path column fallback)
  and only scans the app's media roots.

### UI

- About dialog with version, data-handling summary, rights notice, privacy
  policy link and open source license notices.
- Branded splash screen.
- Back from the saved-playlists page returns to the main page.
- Download panel scrolls and caps at half the screen height, so controls stay
  reachable in landscape or with large fonts.
- Track filter for large playlists (title or artist); select all/clear
  follows the filtered list.
- Tap a downloaded track to open it in your media player; the running panel
  shows download speed and an estimated time remaining.
- Playlist owner is shown under the playlist name; a refresh action re-checks
  downloaded files on demand.
- Theme selector (system/light/dark) in the About dialog.
- Wi-Fi-only downloads option: the queue waits on metered networks.
- All user-facing text moved to `strings.xml` (with plurals), ready for
  translation.
- Red-derived Material 3 container colors for chips.
- Duration formatting supports hours.

### Performance

- OkHttp allows 64 requests per host so chunked parallel downloads are not
  serialized by the default 5-per-host limit.
- Download-bar derived state is memoized; post-track media rescans are
  throttled to once per 5 seconds.
- R8 no longer keeps every app class; nested license resources are excluded
  and unused library translations are filtered (English-only UI).
  Release APK ~2.33 MB.

### Google Play

- Upload-key signing (`bundlePlay`) with Play App Signing, privacy policy,
  data-safety and content-rating notes, permission rationale, store listing
  draft, 512px icon and 1024x500 feature graphic under `docs/play/`.

## Earlier builds

See the GitHub releases for build-by-build notes:
https://github.com/hyperionsolitude/YT_Downloadroider/releases
