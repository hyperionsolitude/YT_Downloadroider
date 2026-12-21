# Testing plan before Play production

## Automated (this repo)

```bash
./gradlew testDebugUnitTest lintDebug lintRelease ktlintCheck detekt assembleRelease bundlePlay
scripts/device_smoke_test.sh --serial <device>            # core flows
scripts/device_smoke_test.sh --serial <device> --capture-listing
```

The smoke script covers launch, About/licenses, fetch, audio/video mode
switch, download + pause/resume/stop, temp cleanup, saved playlists, delete
confirmation, back navigation, landscape layout and fatal logcat. It cleans up
after itself and puts the device to sleep.

## Play internal testing track

1. Upload `app-play.aab` to Internal testing, add testers, install from the
   Play link (this also validates the bundle and signing).
2. Check the pre-launch report (crashes, ANRs, accessibility, deep links).
3. Promote to Closed testing, then Production when clean.

## Manual matrix

- [ ] Android 8.0/9 (minSdk 26): storage permissions, MediaStore publish
- [ ] Android 11, 12L, 13, 14, 15, 16/17 (whichever available)
- [ ] Phone, tablet/foldable, landscape, large font scale, dark/light theme
- [ ] Wi-Fi-only switch: on mobile data the queue waits (paused notification),
      then downloads after tapping Resume on Wi-Fi
- [ ] Theme selector: System / Light / Dark persists across restarts
- [ ] Notification permission denied: download still works, no crash
- [ ] Media read permission denied: app works, checkmarks may be incomplete
- [ ] SAF folder on SD card; folder deleted while downloading (fallback)
- [ ] Pause -> kill app -> relaunch: the queue is restored as paused and
      Resume continues from the partial files (entries expire after 24h)
- [ ] Share a link from a browser and from YouTube Music; VIEW intent from
      a browser
- [ ] Long playlist (300+ tracks): filter field, select all, parallel count
- [ ] Stop during download: no temp files, downloaded files stay
- [ ] Video download (progressive and adaptive mux) and audio tagging with
      cover art

## Known limitations to disclose to testers

- English-only UI for now.
- Some videos are unavailable without login (age-restricted/members-only).
- A restored queue older than 24 hours is discarded; partial files are cleaned
  up by the next download of the same tracks.
