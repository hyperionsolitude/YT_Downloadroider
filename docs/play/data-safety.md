# Data safety form answers (draft)

Use these when filling in Play Console > App content > Data safety.

## Does your app collect or share any of the required user data types?

**No.**

The app processes playlist URLs, download history and media files locally on
the device. Nothing is sent to the developer or to third parties beyond the
direct requests to YouTube/Google servers needed to fetch the content the user
asked for. There are no analytics, ads, crash reporting or tracking SDKs.

- Data collected: none
- Data shared: none
- Data processed ephemerally: playlist URLs are sent to YouTube to resolve
  metadata, but the developer never receives them
- Is all data encrypted in transit? Yes (HTTPS only; cleartext traffic is
  disabled in the manifest)
- Can users request data deletion? Yes - clearing app data / uninstalling
  removes everything stored by the app

## Security practices

- Data is encrypted in transit: yes
- Users can request data deletion: yes (local data, via app settings/uninstall)
- Independent security review: no

## Ads

No ads.

## App access

All functionality is available without login.

## Content rating questionnaire notes

- No user-generated content, no social features, no ads.
- Downloads are initiated by the user from links they provide.
