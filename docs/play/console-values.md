# Play Console values (copy/paste sheet)

## App setup

| Field | Value |
|---|---|
| App name | YT Music DL |
| Package name | `com.ytmusicdl.app` |
| Default language | English (United States) |
| App or game | App |
| Free or paid | Free |
| Category | Music & Audio |
| Contact email | your developer email (required by Play) |
| Privacy policy URL | link to `docs/play/privacy-policy.md` (public URL) |
| Website (optional) | https://github.com/hyperionsolitude/YT_Downloadroider |

## Release 1.10

| Field | Value |
|---|---|
| Version name | 1.10 |
| Version code | 12 |
| AAB | `app/build/outputs/bundle/play/app-play.aab` |
| Mapping file | `app/build/outputs/mapping/play/mapping.txt` |
| Min SDK | 26 |
| Target SDK | 37 |
| Native ABIs | arm64-v8a, armeabi-v7a, x86, x86_64 (one small Compose path lib; Play splits per device) |
| Upload signature | upload key `~/.android/ytmusicdl-upload.jks` (Play App Signing enabled) |
| Release notes | `docs/play/whats-new-1.10.txt` |

## App content declarations

- Ads: no ads
- App access: all functionality available without login
- Content rating: Everyone / utility (see `content-rating.md`)
- Target audience: 13+
- News app: no
- Data safety: no data collected or shared (see `data-safety.md`)
- Government app: no
- Financial features: none
- Health: none
- Foreground service (`dataSync`) + media read permissions: see
  `permissions-declarations.md`

## Assets

| Asset | File |
|---|---|
| App icon 512x512 | `docs/play/assets/play-icon-512.png` |
| Feature graphic 1024x500 | `docs/play/assets/play-feature-graphic-1024x500.png` |
| Phone screenshots | `docs/play/screenshots/*.png` (1220x2400, 2:1) |

Regenerate icon/feature graphic with `python3 scripts/render_play_icon.py`.
