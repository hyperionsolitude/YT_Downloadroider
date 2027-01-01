# Development notes

## Toolchain

- JDK 17, Android SDK platform `android-37.2`, build-tools `37.0.0`
- AGP 9.5.x (built-in Kotlin), Kotlin Compose plugin, ktlint, detekt
- `ANDROID_HOME`/`ANDROID_SDK_ROOT` or `local.properties`

## Common commands

```bash
./build_apk.sh                                   # release APK (debug-signed)
./gradlew assembleRelease                        # same, manual
./gradlew bundlePlay                             # signed AAB for Play (needs upload key)
./gradlew testDebugUnitTest lintDebug lintRelease ktlintCheck detekt
scripts/device_smoke_test.sh --serial <serial>    # on-device core flows
scripts/release.sh --serial <serial>              # gate, build, smoke, GitHub release
python3 scripts/render_play_icon.py               # Play icon + feature graphic
```

The upload key lives outside the repo (`~/.android/ytmusicdl-upload.jks`);
see `docs/play/release-checklist.md`.

## Architecture

```text
MainActivity.kt        Compose UI, link input, track list/filter/sort, About
MainViewModel.kt       UI state, fetch, selection, session snapshot restore
MusicExtractor.kt      NewPipeExtractor wrapper + OkHttp client
OkHttpDownloader.kt    NewPipe downloader backed by OkHttp
FileDownloader.kt      Chunked/resumable HTTP download with retries
DownloadService.kt     Foreground queue, pause/resume/stop, notifications
MediaPublisher.kt      SAF/MediaStore publishing, cover art, A/V mux
Mp4Tagger.kt           Remux M4A and write iTunes-style tags
DownloadHistory.kt     Downloaded-file history and name matching
DownloadQueueStore.kt  Persisted queue so a process kill does not lose it
DownloadSettings.kt    Destination, space estimate, prefs
PlaylistLibrary.kt     Saved playlists
Models.kt              Data models and shared helpers
```

## Download pipeline

1. `MainViewModel.fetch` resolves playlist/video metadata and canonicalizes the
   link (`normalizeYouTubeLink`).
2. `DownloadService` runs a queue (`runTrack` per track, semaphore-limited) and
   persists it (`DownloadQueueStore`).
3. Per track, `MusicExtractor.resolve` picks the stream(s); `FileDownloader`
   downloads chunks with `.parts` resume.
4. `Mp4Tagger` tags audio, or `MediaPublisher` muxes adaptive video+audio.
5. `MediaPublisher` publishes to the SAF tree or MediaStore and
   `DownloadHistory` records the final file name.

## Conventions

- Keep user-facing text in `res/values/strings.xml` (plurals for counts).
  Only English is shipped (`androidResources.localeFilters` in
  `app/build.gradle.kts`); add a locale there when translating.
- Pure logic goes in `Models.kt` (or a small helper object) with JUnit tests.
- Run ktlintFormat after edits; the full gate must be green before a release.
- Device work: check the shared smoke lock, never overlap another project's
  smoke; the smoke script acquires/releases it itself.
