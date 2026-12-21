# Google Play release checklist

## Signing

- Upload key: `~/.android/ytmusicdl-upload.jks`
  (properties: `~/.android/ytmusicdl-keystore.properties`, chmod 600).
  A project-local `keystore.properties` also works and is gitignored.
- `app/build.gradle.kts` uses that key for `release` when present, and falls
  back to debug signing for local installs.
- Keep the keystore and passwords backed up outside the repository. Losing the
  upload key means requesting a key reset from Play (Play App Signing keeps the
  app signing key safe).
- Enable **Play App Signing** when creating the app in Play Console.

## Build artifacts

```bash
./gradlew assembleRelease   # APK for local/device testing
./gradlew bundleRelease     # AAB for Play upload
```

- AAB: `app/build/outputs/bundle/release/app-release.aab`
- Mapping (deobfuscation) file: `app/build/outputs/mapping/release/mapping.txt`
  - Upload it in Play Console or let the Play plugin do it if configured.
  - Keep it for every uploaded version; without it crash reports are unreadable.
- Verify the AAB signature:

```bash
$ANDROID_HOME/build-tools/<ver>/jarsigner -verify -verbose -certs \
  app/build/outputs/bundle/release/app-release.aab
```

## Version

- Bump `versionCode` (must always increase) and `versionName` in
  `app/build.gradle.kts` for every Play upload.
- The GitHub release workflow tags builds by run number and SHA, not by
  `versionName`; keep the two in sync when publishing Play releases.

## Play Console setup (one-time)

- App content: privacy policy, data safety, content rating, target audience,
  ads declaration, news app declaration.
- Privacy policy URL: publish `docs/play/privacy-policy.md` (e.g. GitHub Pages
  or a gist) and use that URL.
- Permissions declarations:
  - Foreground service (`dataSync`) - explain that the user starts a download
    and it must continue with the screen off.
  - Media read permissions (`READ_MEDIA_AUDIO/VIDEO`) - explain that they are
    only used to detect already-downloaded files for checkmarks.
- Store listing: `docs/play/store-listing.md`, phone/tablet screenshots,
  feature graphic 1024x500, app icon 512x512 PNG (export from the adaptive
  icon).
- Choose internal testing first, then closed/open testing before production.

## Policy notes

- The app downloads content from YouTube. YouTube's Terms of Service prohibit
  downloading except where explicitly allowed, and Play's intellectual
  property policy can reject or remove such apps even when the code is
  technically compliant. Present the app as a personal media tool, include the
  in-app note that users must only download content they have rights to, and
  expect review questions.
- No tracking SDK means no "Data safety" complexity.

## Pre-upload verification

- [ ] Full gate green: `./gradlew testDebugUnitTest lintDebug ktlintCheck detekt assembleRelease`
- [ ] `./gradlew bundleRelease` succeeds and is signed with the upload key
- [ ] Smoke test on a real device (`scripts/device_smoke_test.sh`)
- [ ] Version bumped and mapping file saved
- [ ] Privacy policy URL live
- [ ] Release notes written
