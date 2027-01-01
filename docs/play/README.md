# Google Play preparation

Everything needed to publish this app on Google Play, in one place.

| File | Purpose |
|---|---|
| [release-checklist.md](release-checklist.md) | Signing, AAB build, mapping file, versioning and upload checklist |
| [console-values.md](console-values.md) | Copy/paste values for Play Console fields |
| [privacy-policy.md](privacy-policy.md) | Privacy policy to publish and link in Play Console / in-app |
| [data-safety.md](data-safety.md) | Data safety form answers |
| [permissions-declarations.md](permissions-declarations.md) | Copy-ready permission/foreground-service rationale |
| [content-rating.md](content-rating.md) | Content rating questionnaire notes |
| [store-listing.md](store-listing.md) | App name, short/full description, category, tags |
| [testing.md](testing.md) | Automated + manual test plan and internal-testing checklist |
| [whats-new-1.10.txt](whats-new-1.10.txt) | Release notes for the Play "What's new" field (under 500 chars) |
| [assets/](assets/) | Play icon (512x512) and feature graphic (1024x500) |
| [screenshots/](screenshots/) | Phone screenshots (1220x2400, 2:1) captured by the smoke script |

## Assets

`python3 scripts/render_play_icon.py` regenerates the 512x512 app icon and the
1024x500 feature graphic from the adaptive launcher icon vector.

## Signing

The upload key lives outside the repository:
`~/.android/ytmusicdl-upload.jks` with
`~/.android/ytmusicdl-keystore.properties` (chmod 600). Back both up.

```bash
./gradlew bundlePlay        # signed AAB for the Play Console
./gradlew assembleRelease   # debug-signed APK for direct installs
```

## Remaining manual steps (Play Console)

1. Create the app, enable Play App Signing and upload `app-play.aab`.
2. Fill in App content (privacy policy URL, data safety, content rating,
   target audience, ads declaration, foreground-service and media permission
   declarations).
3. Upload the listing assets and screenshots.
4. Run internal testing, then closed testing, then production.
5. Keep only the 5 newest GitHub releases and save `mapping.txt` per upload.
