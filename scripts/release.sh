#!/usr/bin/env bash
set -euo pipefail

# Local release script: runs the QA gate, builds the release APK (and Play AAB
# when the upload key is configured), smoke-tests a real device, pushes the
# verified commit to origin/main, then publishes a GitHub release like the
# scheduled workflow and prunes old releases so only the 5 newest remain.
#
# Usage:
#   scripts/release.sh --serial <adb-serial> [--skip-gate] [--skip-smoke]
#
# The working tree must be clean and on main. Unless --skip-smoke is given a
# device smoke test must pass before anything is pushed or published.
# Tag format matches the workflow: build-<next-number>-<short-sha>.

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

REPO="hyperionsolitude/YT_Downloadroider"
SERIAL=""
RUN_GATE=1
SKIP_SMOKE=0
while [[ $# -gt 0 ]]; do
  case "$1" in
    --serial) SERIAL="${2:-}"; shift 2 ;;
    --skip-gate) RUN_GATE=0; shift ;;
    --skip-smoke) SKIP_SMOKE=1; shift ;;
    -h|--help) sed -n '1,16p' "$0"; exit 0 ;;
    *) echo "Unknown arg: $1" >&2; exit 2 ;;
  esac
done
if [[ "$SKIP_SMOKE" != "1" && -z "$SERIAL" ]]; then
  echo "ERROR: --serial <adb-serial> is required for a verified release (or pass --skip-smoke explicitly)" >&2
  exit 2
fi

APK="$ROOT/app/build/outputs/apk/release/app-release.apk"
AAB="$ROOT/app/build/outputs/bundle/play/app-play.aab"
MAPPING="$ROOT/app/build/outputs/mapping/play/mapping.txt"
NOTES_TMP=""

cleanup() {
  if [[ -n "$NOTES_TMP" ]]; then
    rm -f "$NOTES_TMP" >/dev/null 2>&1 || true
  fi
}
trap cleanup EXIT

log() { printf '[release] %s\n' "$*"; }
fail() { printf '[release] ERROR: %s\n' "$*" >&2; exit 1; }
need_cmd() { command -v "$1" >/dev/null 2>&1 || fail "missing required command: $1"; }

need_cmd git
need_cmd gh
need_cmd python3
need_cmd java

# --- preconditions ---
if [[ -n "$(git status --porcelain)" ]]; then
  git status --short >&2
  fail "working tree is dirty; commit or discard changes before releasing"
fi
BRANCH="$(git rev-parse --abbrev-ref HEAD)"
[[ "$BRANCH" == "main" ]] || fail "must release from main (current: $BRANCH)"
ORIGIN_URL="$(git remote get-url origin 2>/dev/null || true)"
case "$ORIGIN_URL" in
  *github.com[:/]hyperionsolitude/YT_Downloadroider*) ;;
  *) fail "origin is not $REPO ($ORIGIN_URL)" ;;
esac
gh auth status >/dev/null 2>&1 || fail "gh is not authenticated"

git fetch origin --tags --quiet
HEAD_SHA="$(git rev-parse HEAD)"
SHORT_SHA="$(git rev-parse --short HEAD)"

# Use the upload key for the Play bundle when configured.
HAS_UPLOAD_KEY=0
if [[ -f "$HOME/.android/ytmusicdl-keystore.properties" || -f "$ROOT/keystore.properties" ]]; then
  HAS_UPLOAD_KEY=1
fi

if [[ -z "${ANDROID_HOME:-}" && -z "${ANDROID_SDK_ROOT:-}" ]]; then
  for candidate in "$HOME/Library/Android/sdk" "$HOME/Android/Sdk" "/opt/android-sdk"; do
    if [[ -d "$candidate" ]]; then
      export ANDROID_HOME="$candidate"
      break
    fi
  done
fi

VERSION_NAME="$(sed -n 's/^[[:space:]]*versionName = "\(.*\)"/\1/p' app/build.gradle.kts | head -1)"
VERSION_CODE="$(sed -n 's/^[[:space:]]*versionCode = \([0-9][0-9]*\)/\1/p' app/build.gradle.kts | head -1)"
log "releasing version ${VERSION_NAME:-unknown} (versionCode ${VERSION_CODE:-unknown}) from $SHORT_SHA"

# --- QA gate and build ---
if [[ "$RUN_GATE" == "1" ]]; then
  TASKS=(testDebugUnitTest lintDebug lintRelease ktlintCheck detekt assembleRelease)
  if [[ "$HAS_UPLOAD_KEY" == "1" ]]; then TASKS+=(bundlePlay); fi
  log "running QA gate: ./gradlew --no-daemon ${TASKS[*]}"
  ./gradlew --no-daemon "${TASKS[@]}"
else
  log "skipping QA gate (--skip-gate); building release APK only"
  ./gradlew --no-daemon assembleRelease
fi
[[ -f "$APK" ]] || fail "release APK not found: $APK"

# --- device smoke verification ---
if [[ "$SKIP_SMOKE" == "1" ]]; then
  log "WARN: skipping device smoke (--skip-smoke); commit is not device-verified"
else
  log "running device smoke on $SERIAL"
  scripts/device_smoke_test.sh --serial "$SERIAL"
fi

if [[ -n "$(git status --porcelain)" ]]; then
  git status --short >&2
  fail "build/smoke dirtied the working tree; refusing to publish"
fi

# --- push verified commit (fast-forward only) ---
ORIGIN_SHA="$(git rev-parse origin/main)"
if [[ "$HEAD_SHA" != "$ORIGIN_SHA" ]]; then
  if ! git merge-base --is-ancestor "$ORIGIN_SHA" "$HEAD_SHA"; then
    fail "HEAD ($HEAD_SHA) diverged from origin/main ($ORIGIN_SHA); reconcile before releasing"
  fi
  if [[ "$SKIP_SMOKE" == "1" ]]; then
    fail "refusing to push an unverified commit; rerun without --skip-smoke"
  fi
  log "pushing device-verified commit $SHORT_SHA to origin/main"
  git push origin main
fi

# --- compute next build number and notes ---
REMOTE_TAGS="$(git ls-remote --tags --refs origin 'build-*' | awk -F'refs/tags/' '{print $2}' || true)"
RELEASES_JSON="$(gh release list --repo "$REPO" --limit 100 --json tagName,createdAt)"
eval "$(python3 - "$REMOTE_TAGS" "$RELEASES_JSON" <<'PY'
import json, re, sys, shlex
tags = set(t.strip() for t in sys.argv[1].splitlines() if t.strip())
try:
    releases = json.loads(sys.argv[2])
except Exception:
    releases = []
for r in releases:
    if r.get("tagName"):
        tags.add(r["tagName"])
releases_sorted = sorted(releases, key=lambda r: r.get("createdAt") or "", reverse=True)
prev = next((r.get("tagName") for r in releases_sorted if r.get("tagName")), "")
numbers = []
for t in tags:
    m = re.match(r"build-(\d+)-", t)
    if m:
        numbers.append(int(m.group(1)))
next_num = max(numbers or [0]) + 1
print(f"BUILD_NUM={next_num}")
print(f"PREV_TAG={shlex.quote(prev)}")
PY
)"
TAG="build-${BUILD_NUM}-${SHORT_SHA}"
NAME="Build ${BUILD_NUM} (${SHORT_SHA})"
if git ls-remote --tags origin "refs/tags/$TAG" | grep -q .; then
  fail "tag $TAG already exists on origin"
fi
if [[ -n "$PREV_TAG" ]]; then
  COMMITS="$(git log --pretty=format:'- %s (%h)' "${PREV_TAG}..HEAD" || true)"
else
  COMMITS="$(git log --pretty=format:'- %s (%h)' -n 20 || true)"
fi
[[ -n "$COMMITS" ]] || COMMITS="- No new commits detected."

NOTES_TMP="$(mktemp "${TMPDIR:-/tmp}/ytdl-release-notes.XXXXXX")"
{
  echo "APK build for commit \`$HEAD_SHA\` on \`main\`, published locally with \`scripts/release.sh\`."
  echo
  echo "Version \`${VERSION_NAME}\` (versionCode \`${VERSION_CODE}\`)."
  echo
  if [[ -n "$PREV_TAG" ]]; then
    echo "## Changes since ${PREV_TAG}"
  else
    echo "## Included commits"
  fi
  echo
  echo "$COMMITS"
} > "$NOTES_TMP"

# --- publish and prune ---
log "creating release $TAG ($NAME)"
gh release create "$TAG" "$APK" \
  --repo "$REPO" \
  --title "$NAME" \
  --notes-file "$NOTES_TMP" \
  --target "$HEAD_SHA"

gh release list --repo "$REPO" --limit 100 --json tagName,createdAt \
  --jq 'sort_by(.createdAt) | reverse | .[5:] | .[].tagName' |
while read -r old; do
  [[ -n "$old" ]] || continue
  log "deleting old release and tag: $old"
  gh release delete "$old" --repo "$REPO" --yes --cleanup-tag || true
done

git fetch origin --tags --quiet || true

log "published: https://github.com/${REPO}/releases/tag/${TAG}"
log "APK: $APK ($(wc -c < "$APK" | tr -d ' ') bytes, sha256 $(shasum -a 256 "$APK" | awk '{print $1}'))"
if [[ "$HAS_UPLOAD_KEY" == "1" && -f "$AAB" ]]; then
  log "Play AAB: $AAB"
  [[ -f "$MAPPING" ]] && log "mapping: $MAPPING"
fi
