# Privacy Policy for YT Music DL

Last updated: 2026-12-21

YT Music DL ("the app") is an on-device YouTube / YouTube Music downloader.
This policy explains what the app does with data.

## Summary

- No account is required.
- No analytics, advertising, tracking or crash-reporting SDKs are included.
- The developer does not operate a server that receives your data.
- Everything the app stores stays on your device.

## Data the app processes

| Data | Where it is stored | Why |
|---|---|---|
| YouTube playlist/video URLs you paste or share | On-device app storage (saved playlists, last input) | To fetch and download the playlist again |
| Download history (title, artist, video id, mode, file name) | On-device app storage | To show which tracks are already downloaded |
| Download settings (destination folder, quality, parallel downloads) | On-device app storage | To remember your preferences |
| Downloaded audio/video files and metadata | The folder you choose (or the app's private folder) | The files you asked to download |
| Temporary download files | App cache directory | Resume / part files while downloading; removed on stop |

## Network connections

The app connects directly from your device to:

- YouTube / YouTube Music pages and APIs (to read playlist and track metadata), and
- Google's media servers (to download the audio/video streams).

Those services are operated by Google/YouTube and are subject to their own
privacy policies and terms. The app does not send your data to the developer.

## Permissions

- **Internet**: fetch metadata and download media.
- **Notifications**: show download progress. Optional; downloads still work
  without it.
- **Media read access** (`READ_MEDIA_AUDIO`, `READ_MEDIA_VIDEO`, legacy
  `READ_EXTERNAL_STORAGE`): detect files already downloaded on this device so
  the checkmarks are accurate. The app never uploads or modifies other media.
- **Foreground service (data sync)**: keep downloads running while the screen
  is off.
- **Storage access (SAF)**: only the folder you explicitly pick.

## Data sharing and retention

The developer does not collect, sell or share your data. Data stays on your
device until you delete it (clear app data, delete files, or uninstall the app).

## Children

The app is not directed at children and does not knowingly collect data from
anyone.

## Changes

Any change to this policy will be published in the app's repository.

## Contact

Questions: open an issue at
<https://github.com/hyperionsolitude/YT_Downloadroider/issues>.
