# Permission declarations rationale

Copy-ready explanations for Play Console declarations.

## Foreground service - `dataSync`

> The app downloads media files the user explicitly requested (playlists or
> single tracks from links they provide). A foreground service with the
> `dataSync` type keeps the download running reliably while the screen is off
> or the user switches apps. The service starts only after the user taps
> Download, shows a progress notification with Pause/Stop actions, and stops
> when the queue finishes or is cancelled.

## `READ_MEDIA_AUDIO` / `READ_MEDIA_VIDEO` (and legacy `READ_EXTERNAL_STORAGE`)

> Used only to detect files that were already downloaded on this device, so
> the app can show downloaded checkmarks and avoid duplicate downloads. The app
> never uploads, edits or deletes other media. Users can also pick a folder via
> the system file picker (SAF) instead.

## `POST_NOTIFICATIONS`

> Shows download progress in the notification shade. Declining the permission
> does not prevent downloading.

## `WRITE_EXTERNAL_STORAGE` (maxSdkVersion 28)

> Only on Android 9 and below, where the app saves to the public Music/Movies
> folders through MediaStore. Newer versions use MediaStore/SAF without it.

## No other sensitive permissions

No location, camera, microphone, contacts, SMS, phone, calendar, health,
biometrics, `MANAGE_EXTERNAL_STORAGE`, or `QUERY_ALL_PACKAGES` access is
requested.
