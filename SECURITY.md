# Security policy

## Supported versions

Only the latest release of YT Music DL receives security fixes.

## Reporting a vulnerability

Please do not open a public issue for security problems. Use GitHub's
private vulnerability reporting:

https://github.com/hyperionsolitude/YT_Downloadroider/security/advisories/new

Include the app version, Android version/device, steps to reproduce and any
logs or proof-of-concept files. You can expect an initial reply within a few
days; keep the report private until a fix is released.

## Scope

In scope: the app itself (intent handling, storage/publishing, download
queue, metadata handling) and its bundled dependencies as used by the app.
Out of scope: YouTube/Google server behavior, content availability, and the
legality of downloading specific content.

## Hardening notes

- `allowBackup` is disabled and no analytics/tracking SDKs are included.
- Only `MainActivity` is exported; incoming links are validated against
  YouTube hosts and auto-download counts are capped.
- Cleartext traffic is disabled; all network traffic is HTTPS.
- Download temp files live in the app cache and are cleaned on stop/timeout.
