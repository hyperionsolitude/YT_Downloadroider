#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$ROOT"

# Use ANDROID_HOME / ANDROID_SDK_ROOT if set; otherwise try common locations.
if [[ -z "${ANDROID_HOME:-}" && -z "${ANDROID_SDK_ROOT:-}" ]]; then
  for candidate in "$HOME/Library/Android/sdk" "$HOME/Android/Sdk" "/opt/android-sdk"; do
    if [[ -d "$candidate" ]]; then
      export ANDROID_HOME="$candidate"
      break
    fi
  done
fi

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [[ -z "$SDK" || ! -d "$SDK" ]]; then
  echo "Android SDK not found." >&2
  echo "Set ANDROID_HOME or ANDROID_SDK_ROOT to your Android SDK path." >&2
  echo "Required: JDK 17, Android platform 37, build-tools 37." >&2
  exit 1
fi

if ! command -v java >/dev/null 2>&1; then
  echo "Java not found. Install JDK 17 and ensure java is on PATH." >&2
  exit 1
fi

echo "Using Android SDK: $SDK"
echo "Building release APK (minified)..."

./gradlew --no-daemon assembleRelease

APK="$ROOT/app/build/outputs/apk/release/app-release.apk"
if [[ ! -f "$APK" ]]; then
  echo "Build finished but APK not found at $APK" >&2
  exit 1
fi

echo ""
echo "APK ready: $APK"
