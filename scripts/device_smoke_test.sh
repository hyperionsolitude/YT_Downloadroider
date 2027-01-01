#!/usr/bin/env bash
set -euo pipefail

# Repeatable device smoke test for YT_Downloadroider.
# Covers core flows: launch, fetch video, mode switch, download pause/resume/stop,
# temp-file cleanup on stop, saved-playlists screen, and fatal-logcat check.
#
# Usage:
#   scripts/device_smoke_test.sh [--serial <adb-serial>] [--url <youtube-url>] [--capture-listing]
#
# --capture-listing copies launch/About/fetched/library screenshots to
# docs/play/screenshots/ (for the Play listing) before cleaning artifacts.
#
# Requires: adb, python3, a connected device/emulator with USB debugging.

SERIAL=""
TEST_URL="https://www.youtube.com/watch?v=jNQXAC9IVRw" # "Me at the zoo" (short, stable)
CAPTURE_LISTING=0
while [[ $# -gt 0 ]]; do
  case "$1" in
    --serial) SERIAL="${2:-}"; shift 2 ;;
    --url) TEST_URL="${2:-}"; shift 2 ;;
    --capture-listing) CAPTURE_LISTING=1; shift ;;
    -h|--help) sed -n '1,40p' "$0"; exit 0 ;;
    *) echo "Unknown arg: $1" >&2; exit 2 ;;
  esac
done
LISTING_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)/docs/play/screenshots"

PKG="com.ytmusicdl.app"
ACTIVITY="com.ytmusicdl.app/.MainActivity"
PROJECT="YT_Downloadroider"
HOST="$(hostname 2>/dev/null || echo unknown)"
LOCK="/sdcard/.android_smoke_test.lock"
LOCKD="/sdcard/.android_smoke_test.lock.d"
QUEUE="/sdcard/.android_smoke_test.queue"
TICKET=""
LOCAL_LOCK=""
LOCK_OWNED=0

adb_cmd() {
  if [[ -n "$SERIAL" ]]; then adb -s "$SERIAL" "$@"; else adb "$@"; fi
}
ash() { adb_cmd shell "$@"; }

log() { printf '[smoke] %s\n' "$*"; }
fail() { printf '[smoke] FAIL: %s\n' "$*" >&2; exit 1; }

need_cmd() { command -v "$1" >/dev/null 2>&1 || fail "missing required command: $1"; }
need_cmd adb
need_cmd python3

pick_serial() {
  if [[ -n "$SERIAL" ]]; then return; fi
  local count
  count="$(adb devices | awk 'NR>1 && $2=="device"{print $1}' | wc -l | tr -d ' ')"
  [[ "$count" == "1" ]] || fail "expected exactly 1 connected device (or pass --serial); found $count"
  SERIAL="$(adb devices | awk 'NR>1 && $2=="device"{print $1; exit}')"
}

pick_serial
LOCAL_LOCK="${TMPDIR:-/tmp}/android-smoke-${SERIAL}.lock"

cleanup() {
  local status=$?
  set +e
  ash "rm -f /sdcard/__smoke_ui.xml" >/dev/null 2>&1 || true
  # Close the tested app so the device is not left with it in foreground.
  ash "am force-stop $PKG" >/dev/null 2>&1 || true
  if [[ -n "$TICKET" ]]; then
    ash "rm -f $TICKET" >/dev/null 2>&1 || true
  fi
  if [[ "$LOCK_OWNED" == "1" ]]; then
    ash "rm -f $LOCK; rmdir $LOCKD 2>/dev/null" >/dev/null 2>&1 || true
    log "released device lock"
  fi
  if [[ -n "$LOCAL_LOCK" ]]; then
    rmdir "$LOCAL_LOCK" >/dev/null 2>&1 || true
  fi
  # best-effort restore rotation/font scale and put device to sleep
  ash "wm set-user-rotation lock 0" >/dev/null 2>&1 || true
  ash "wm set-user-rotation free" >/dev/null 2>&1 || true
  if [[ -n "${FONT_SCALE:-}" ]]; then ash "settings put system font_scale $FONT_SCALE" >/dev/null 2>&1 || true; fi
  ash "svc power stayon false" >/dev/null 2>&1 || true
  ash "input keyevent 223" >/dev/null 2>&1 || true
  log "device sleep requested"
  # Keep artifacts on failure for debugging; clean on success.
  if [[ "$status" == "0" && -d "${ARTDIR:-}" ]]; then
    if [[ "$CAPTURE_LISTING" == "1" ]]; then
      mkdir -p "$LISTING_DIR"
      # Stable set: drop stale screenshots from earlier runs first.
      rm -f "$LISTING_DIR"/*.png
      local f base
      for f in "$ARTDIR"/*.png; do
        case "$f" in
          *-launch.png) base="launch" ;;
          *-about.png) base="about" ;;
          *-fetched.png) base="fetched" ;;
          *-saved-playlists.png) base="saved-playlists" ;;
          *) continue ;;
        esac
        cp "$f" "$LISTING_DIR/$base.png"
      done
      log "copied listing screenshots to $LISTING_DIR"
    fi
    rm -rf "$ARTDIR" >/dev/null 2>&1 || true
    log "cleaned local smoke artifacts"
  elif [[ -d "${ARTDIR:-}" ]]; then
    log "kept local smoke artifacts for debugging: $ARTDIR"
  fi
  exit "$status"
}
trap cleanup EXIT INT TERM

# --- local lock (same-machine guard) ---
acquire_local_lock() {
  local start now
  start="$(date +%s)"
  while ! mkdir "$LOCAL_LOCK" 2>/dev/null; do
    now="$(date +%s)"
    if [[ $((now - start)) -gt 1800 ]]; then
      fail "local lock stale/busy: $LOCAL_LOCK"
    fi
    log "local lock busy ($LOCAL_LOCK), waiting 15s..."
    sleep 15
  done
}

# --- device lock (cross-agent guard) ---
lock_is_stale() {
  # stale after 30 minutes based on epoch in lock if present; otherwise conservative: non-stale
  local content epoch now age
  content="$(ash "cat $LOCK 2>/dev/null" || true)"
  epoch="$(printf '%s\n' "$content" | awk -F= '/^epoch=/{print $2; exit}')"
  [[ "$epoch" =~ ^[0-9]+$ ]] || return 1
  now="$(date +%s)"
  age=$((now - epoch))
  [[ $age -gt 1800 ]]
}

queue_ticket_name() {
  printf '%s-%s-%s-%s.ticket' "$(date +%s)" "$HOST" "$$" "$RANDOM"
}

write_ticket() {
  local ticket="$1"
  printf 'pkg=%s\nproject=%s\nhost=%s\npid=%s\ntime=%s\nepoch=%s\nnote=%s\n' \
    "$PKG" "$PROJECT" "$HOST" "$$" "$(date -u +%FT%TZ)" "$(date +%s)" "device smoke" \
    | ash "cat > $ticket"
}

oldest_ticket() {
  ash "ls -1 $QUEUE 2>/dev/null | sort | head -n 1" | tr -d '\r'
}

clear_stale_queue_tickets() {
  local names now name epoch
  names="$(ash "ls -1 $QUEUE 2>/dev/null" | tr -d '\r' || true)"
  [[ -n "$names" ]] || return 0
  now="$(date +%s)"
  while IFS= read -r name; do
    [[ -n "$name" ]] || continue
    epoch="$(printf '%s' "$name" | awk -F- '{print $1}')"
    [[ "$epoch" =~ ^[0-9]+$ ]] || continue
    if (( now - epoch > 2700 )); then
      log "stale queue ticket detected (>45m): $name"
      ash "cat $QUEUE/$name 2>/dev/null" || true
      ash "rm -f $QUEUE/$name" >/dev/null 2>&1 || true
    fi
  done <<< "$names"
}

acquire_device_lock() {
  local start now oldest
  ash "mkdir -p $QUEUE" >/dev/null 2>&1 || true
  TICKET="$QUEUE/$(queue_ticket_name)"
  write_ticket "$TICKET"
  log "queued smoke ticket: $(basename "$TICKET")"
  start="$(date +%s)"
  while :; do
    clear_stale_queue_tickets
    if ash "test -f $LOCK" >/dev/null 2>&1; then
      if lock_is_stale; then
        log "stale device lock detected (>30m); details:"
        ash "cat $LOCK 2>/dev/null" || true
        ash "rm -f $LOCK; rmdir $LOCKD 2>/dev/null" >/dev/null 2>&1 || true
      else
        now="$(date +%s)"
        if [[ $((now - start)) -gt 2700 ]]; then
          fail "timed out waiting for device smoke lock queue"
        fi
        log "device busy with smoke test; waiting 15s..."
        ash "cat $LOCK 2>/dev/null" || true
        sleep 15
        continue
      fi
    fi

    oldest="$(oldest_ticket)"
    if [[ -z "$oldest" ]]; then
      # no tickets found (unexpected) - recreate ours
      write_ticket "$TICKET"
      sleep 1
      continue
    fi
    if [[ "$(basename "$TICKET")" != "$oldest" ]]; then
      now="$(date +%s)"
      if [[ $((now - start)) -gt 2700 ]]; then
        fail "timed out waiting for device smoke queue turn"
      fi
      log "device smoke queue: waiting for turn (my=$(basename "$TICKET") oldest=$oldest)"
      sleep 15
      continue
    fi

    # It's our turn: acquire atomically.
    if ! ash "mkdir $LOCKD" >/dev/null 2>&1; then
      log "lock race detected; retrying"
      sleep 1
      continue
    fi
    printf 'pkg=%s\nproject=%s\nhost=%s\npid=%s\ntime=%s\nepoch=%s\nnote=%s\n' \
      "$PKG" "$PROJECT" "$HOST" "$$" "$(date -u +%FT%TZ)" "$(date +%s)" "device smoke" \
      | ash "cat > $LOCK"
    ash "rm -f $TICKET" >/dev/null 2>&1 || true
    LOCK_OWNED=1
    log "acquired device lock on $SERIAL"
    break
  done

  log "device: $(adb_cmd shell getprop ro.product.model 2>/dev/null || echo unknown) / $(adb_cmd shell getprop ro.build.version.release 2>/dev/null || echo unknown)"
  log "app version: $(adb_cmd shell dumpsys package "$PKG" 2>/dev/null | grep versionName | head -1 | sed 's/.*versionName=//' || echo unknown)"
}

acquire_local_lock
acquire_device_lock

# --- device prep ---
wake_device() {
  ash "input keyevent 224" >/dev/null 2>&1 || true
  ash "wm dismiss-keyguard" >/dev/null 2>&1 || true
  ash "svc power stayon true" >/dev/null 2>&1 || true
}
mute_device() {
  ash "cmd media_session volume --stream 3 --set 0" >/dev/null 2>&1 || true
  ash "media volume --stream 3 --set 0" >/dev/null 2>&1 || true
  ash "settings put system volume_music 0" >/dev/null 2>&1 || true
}

wake_device
mute_device
FONT_SCALE="$(ash 'settings get system font_scale' 2>/dev/null | tr -d '\r')"

ARTDIR="${TMPDIR:-/tmp}/ytmusicdl-smoke-${SERIAL}"
mkdir -p "$ARTDIR"
SHOT=0

screenshot() {
  local name="$1"; SHOT=$((SHOT+1))
  local file="$ARTDIR/$(printf '%02d' "$SHOT")-${name}.png"
  adb_cmd exec-out screencap -p > "$file" || true
  log "screenshot: $file"
}

dump_ui() {
  local ok=0
  for i in 1 2 3 4 5; do
    # Keep waking: this device sleeps aggressively between dumps.
    wake_device
    if ash "uiautomator dump /sdcard/__smoke_ui.xml" >/dev/null 2>&1; then
      adb_cmd pull /sdcard/__smoke_ui.xml "$ARTDIR/ui.xml" >/dev/null 2>&1 || true
      # reject empty/zero-bounds dumps
      if python3 - "$ARTDIR/ui.xml" <<'PYCHK'
import sys, xml.etree.ElementTree as ET
try:
    tree = ET.parse(sys.argv[1])
    root = tree.getroot()
    nodes = list(root.iter('node'))
    texts = [n.attrib.get('text','') for n in nodes if n.attrib.get('text')]
    bounds = [n.attrib.get('bounds','') for n in nodes if n.attrib.get('bounds') not in ('', '[0,0][0,0]')]
    sys.exit(0 if (len(bounds) > 2 or len(texts) > 0) else 1)
except Exception:
    sys.exit(1)
PYCHK
      then
        ok=1; break
      fi
    fi
    sleep 2
  done
  [[ "$ok" == "1" ]] || fail "uiautomator dump failed (empty/invalid after retries)"
}

py_ui() {
  python3 - "$@" <<'PY'
import sys, re, xml.etree.ElementTree as ET
path = sys.argv[1]
cmd = sys.argv[2]
arg = sys.argv[3] if len(sys.argv) > 3 else ''
tree = ET.parse(path)
root = tree.getroot()
def walk(node, parents):
    yield node, parents
    for c in node:
        yield from walk(c, parents+[node])
def center(bounds):
    # [l,t][r,b]
    import re
    m = re.findall(r'\d+', bounds or '')
    if len(m) != 4: return None
    l,t,r,b = map(int,m)
    return ((l+r)//2, (t+b)//2)
if cmd == 'has_text':
    for n,_ in walk(root,[]):
        if arg in (n.attrib.get('text') or ''):
            print('yes'); sys.exit(0)
    print('no')
elif cmd == 'tap_text':
    # tap clickable ancestor of node whose text equals arg
    for n, parents in walk(root,[]):
        if (n.attrib.get('text') or '') == arg:
            for p in reversed(parents+[n]):
                if p.attrib.get('clickable') == 'true':
                    c = center(p.attrib.get('bounds'))
                    if c: print(f'{c[0]} {c[1]}'); sys.exit(0)
            c = center(n.attrib.get('bounds'))
            if c: print(f'{c[0]} {c[1]}'); sys.exit(0)
    sys.exit(1)
elif cmd == 'tap_text_contains':
    for n, parents in walk(root,[]):
        t = n.attrib.get('text') or ''
        if arg and arg in t:
            for p in reversed(parents+[n]):
                if p.attrib.get('clickable') == 'true':
                    c = center(p.attrib.get('bounds'))
                    if c: print(f'{c[0]} {c[1]}'); sys.exit(0)
            c = center(n.attrib.get('bounds'))
            if c: print(f'{c[0]} {c[1]}'); sys.exit(0)
    sys.exit(1)
elif cmd == 'is_enabled':
    for n, parents in walk(root,[]):
        if (n.attrib.get('text') or '') == arg:
            target = n
            for p in reversed(parents+[n]):
                if p.attrib.get('clickable') == 'true':
                    target = p
                    break
            print('yes' if target.attrib.get('enabled', 'true') == 'true' else 'no')
            sys.exit(0)
    print('missing')
elif cmd == 'orientation':
    rot = root.attrib.get('rotation', '')
    if rot in ('1', '3'):
        print('landscape')
    elif rot in ('0', '2'):
        print('portrait')
    else:
        m = re.findall(r'\d+', root.attrib.get('bounds',''))
        if len(m) == 4:
            l,t,r,b = map(int,m)
            print('landscape' if (r-l) > (b-t) else 'portrait')
        else:
            print('unknown')
elif cmd == 'texts':
    for n,_ in walk(root,[]):
        t = (n.attrib.get('text') or '').strip()
        if t: print(t)
else:
    print('unknown cmd', file=sys.stderr); sys.exit(2)
PY
}

has_text() { dump_ui; [[ "$(py_ui "$ARTDIR/ui.xml" has_text "$1")" == "yes" ]]; }
tap_text() {
  dump_ui
  local coords
  coords="$(py_ui "$ARTDIR/ui.xml" tap_text "$1")" || fail "could not find tappable text: $1"
  log "tap '$1' at $coords"
  ash "input tap $coords" >/dev/null
}
try_tap_text() {
  dump_ui
  local coords
  coords="$(py_ui "$ARTDIR/ui.xml" tap_text "$1" 2>/dev/null)" || return 1
  log "tap '$1' at $coords"
  ash "input tap $coords" >/dev/null
}
tap_text_when_enabled() {
  local text="$1" timeout_s="${2:-20}" start now enabled coords
  start="$(date +%s)"
  while true; do
    dump_ui
    enabled="$(py_ui "$ARTDIR/ui.xml" is_enabled "$text" 2>/dev/null || echo missing)"
    if [[ "$enabled" == "yes" ]]; then
      coords="$(py_ui "$ARTDIR/ui.xml" tap_text "$text")" || return 1
      log "tap '$text' at $coords"
      ash "input tap $coords" >/dev/null
      return 0
    fi
    now="$(date +%s)"
    if [[ $((now - start)) -ge $timeout_s ]]; then
      log "WARN: '$text' stayed disabled ($enabled)"
      return 1
    fi
    sleep 1
  done
}
tap_text_contains() {
  dump_ui
  local coords
  coords="$(py_ui "$ARTDIR/ui.xml" tap_text_contains "$1")" || fail "could not find tappable text containing: $1"
  log "tap contains '$1' at $coords"
  ash "input tap $coords" >/dev/null
}
tap_content_desc() {
  dump_ui
  local desc="$1" coords
  coords="$(python3 - "$ARTDIR/ui.xml" "$desc" <<'PYDESC'
import sys, re, xml.etree.ElementTree as ET
root = ET.parse(sys.argv[1]).getroot()
target = sys.argv[2]
def walk(n, ps):
    yield n, ps
    for c in n:
        yield from walk(c, ps+[n])
def center(bounds):
    m = re.findall(r'\d+', bounds or '')
    if len(m) != 4: return None
    l, t, r, b = map(int, m)
    return ((l+r)//2, (t+b)//2)
for n, ps in walk(root, []):
    if (n.attrib.get('content-desc') or '') == target:
        for p in reversed(ps+[n]):
            if p.attrib.get('clickable') == 'true':
                c = center(p.attrib.get('bounds'))
                if c: print(f"{c[0]} {c[1]}"); raise SystemExit(0)
        c = center(n.attrib.get('bounds'))
        if c: print(f"{c[0]} {c[1]}"); raise SystemExit(0)
raise SystemExit(1)
PYDESC
)" || return 1
  log "tap content-desc '$desc' at $coords"
  ash "input tap $coords" >/dev/null
}

wait_for_text() {
  local text="$1" timeout_s="${2:-30}" start now
  start="$(date +%s)"
  while true; do
    if has_text "$text"; then return 0; fi
    now="$(date +%s)"
    [[ $((now - start)) -ge $timeout_s ]] && return 1
    sleep 2
  done
}

assert_text() {
  local text="$1" timeout_s="${2:-30}"
  log "assert text: $text"
  wait_for_text "$text" "$timeout_s" || { screenshot "missing-${text//[^a-zA-Z0-9]/_}"; fail "missing expected text: $text"; }
}

assert_no_fatal_logcat() {
  local out
  out="$(adb_cmd logcat -d -t 400 2>/dev/null | grep -iE 'AndroidRuntime.*com\.ytmusicdl\.app|Process: com\.ytmusicdl\.app, PID|FATAL EXCEPTION.*com\.ytmusicdl\.app' || true)"
  if [[ -n "$out" ]]; then
    printf '%s\n' "$out" > "$ARTDIR/fatal-logcat.txt"
    screenshot "fatal-logcat"
    fail "fatal logcat detected (see $ARTDIR/fatal-logcat.txt)"
  fi
}

run_with_timeout() {
  local secs="$1"; shift
  "$@" &
  local cmd_pid=$!
  # Redirect the watcher so it does not hold the command-substitution pipe open.
  (
    sleep "$secs"
    kill "$cmd_pid" 2>/dev/null || true
    sleep 2
    kill -9 "$cmd_pid" 2>/dev/null || true
  ) >/dev/null 2>&1 &
  local watcher=$!
  local rc=0
  wait "$cmd_pid" 2>/dev/null || rc=$?
  kill "$watcher" 2>/dev/null || true
  wait "$watcher" 2>/dev/null || true
  return "$rc"
}

install_apk() {
  local apk="$1"
  log "installing $apk"
  wake_device
  local rc=0 out=""
  _adb_install() {
    if [[ -n "$SERIAL" ]]; then
      run_with_timeout 180 adb -s "$SERIAL" install -r -d "$apk"
    else
      run_with_timeout 180 adb install -r -d "$apk"
    fi
  }
  out="$(_adb_install 2>&1)" || rc=$?
  printf '%s\n' "$out"
  if [[ "$rc" != "0" ]] && printf '%s' "$out" | grep -q 'INSTALL_FAILED_UPDATE_INCOMPATIBLE'; then
    log "installed app has a different signature; uninstalling test app and reinstalling"
    adb_cmd uninstall "$PKG" >/dev/null 2>&1 || true
    rc=0
    out="$(_adb_install 2>&1)" || rc=$?
    printf '%s\n' "$out"
  fi
  if [[ "$rc" != "0" ]]; then
    log "install failed (rc=$rc), retrying once after adb reconnect"
    adb_cmd kill-server >/dev/null 2>&1 || true
    adb_cmd start-server >/dev/null 2>&1 || true
    sleep 2
    wake_device
    _adb_install || fail "adb install failed"
  fi
}

# --- build/install ---
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
APK="$ROOT/app/build/outputs/apk/release/app-release.apk"

apk_is_current() {
  [[ -f "$APK" ]] || return 1
  python3 - "$APK" <<'PYAPK'
import os, sys
apk = sys.argv[1]
apk_m = os.path.getmtime(apk)
# Test-only sources do not change the APK; ignore them to avoid pointless rebuilds.
roots = ["app/src/main", "app/build.gradle.kts", "build.gradle.kts", "settings.gradle.kts",
         "gradle.properties", "gradle/libs.versions.toml", "gradle/wrapper/gradle-wrapper.properties", "build_apk.sh"]
for root in roots:
    if not os.path.exists(root):
        continue
    if os.path.isfile(root):
        if os.path.getmtime(root) > apk_m:
            sys.exit(1)
    else:
        for d, _, files in os.walk(root):
            for f in files:
                p = os.path.join(d, f)
                try:
                    if os.path.getmtime(p) > apk_m:
                        sys.exit(1)
                except OSError:
                    pass
sys.exit(0)
PYAPK
}

if apk_is_current; then
  log "release APK is up to date; skipping build"
else
  log "building release APK"
  ./gradlew :app:assembleRelease >"${TMPDIR:-/tmp}/ytmusicdl-smoke-build.log" 2>&1 || {
    tail -40 "${TMPDIR:-/tmp}/ytmusicdl-smoke-build.log" >&2 || true
    fail "assembleRelease failed"
  }
fi
[[ -f "$APK" ]] || fail "APK not found: $APK"

install_apk "$APK"
adb_cmd logcat -c || true

# clean start (no SD card assumptions; default MediaStore destinations only)
cleanup_test_artifacts() {
  ash "run-as $PKG rm -f shared_prefs/download_history.xml cache/ui_state.json" >/dev/null 2>&1 || true
  # Remove known smoke-test media files if left from prior runs (best effort).
  ash "rm -f \
    '/storage/emulated/0/Music/jawed - Me at the zoo.m4a' \
    '/storage/emulated/0/Movies/jawed - Me at the zoo.mp4' \
    '/storage/emulated/0/Movies/jawed - Me at the zoo.webm' \
    '/storage/emulated/0/Download/jawed - Me at the zoo.m4a' \
    '/storage/emulated/0/Download/jawed - Me at the zoo.mp4'" >/dev/null 2>&1 || true
}
cleanup_test_artifacts
ash "am force-stop $PKG" >/dev/null 2>&1 || true
wake_device
start_out="$(ash "am start -W -n $ACTIVITY" 2>&1)" || fail "failed to launch activity"
cold_start_ms="$(printf '%s\n' "$start_out" | awk -F': ' '/TotalTime:/{print $2}' | tr -d '\r' | head -1)"
log "cold start TotalTime: ${cold_start_ms:-unknown} ms"
assert_text "YT Music DL" 20
# A queue persisted by an earlier run is restored as paused; stop it so the
# rest of the smoke starts from a clean download state.
if has_text "Resume" && has_text "Stop"; then
  log "stopping leftover restored queue"
  tap_text "Stop" || true
  sleep 2
fi
assert_text "Fetch link" 20
screenshot "launch"

# --- About/privacy entry ---
if tap_content_desc "About and privacy"; then
  sleep 1
  assert_text "About YT Music DL" 10
  assert_text "Privacy policy" 10
  assert_text "Theme" 10
  # Force light, then go back to following the system theme.
  try_tap_text "Light" || true
  sleep 1
  assert_text "About YT Music DL" 10
  try_tap_text "System" || true
  sleep 1
  screenshot "about"
  if try_tap_text "Open source licenses"; then
    assert_text "GPLv3" 10
    screenshot "licenses"
    try_tap_text "Close" || true
    sleep 1
  fi
  try_tap_text "Close" || ash "input keyevent 4" >/dev/null 2>&1 || true
  sleep 1
else
  fail "About/privacy action not found"
fi

# --- fetch a real video (network/YouTube dependency) ---
log "fetching test URL: $TEST_URL"
# Use intent extra for deterministic URL entry.
ash "am force-stop $PKG" >/dev/null 2>&1 || true
wake_device
ash "am start -n $ACTIVITY -e playlist '$TEST_URL'" >/dev/null 2>&1 || fail "failed to launch with playlist extra"
assert_text "Me at the zoo" 45
assert_text "Download 1 track" 20
assert_text "Simultaneous downloads" 10
screenshot "fetched"

# --- manual recheck of downloaded files ---
if tap_content_desc "Recheck downloads"; then
  sleep 1
  assert_text "Me at the zoo" 15
fi

# --- select all / clear ---
if has_text "Clear"; then
  tap_text "Clear"
  sleep 1
  assert_text "Download 0 tracks" 10
  tap_text "Select all"
  sleep 1
  assert_text "Download 1 track" 10
fi

# --- landscape layout (download panel must stay usable) ---
log "checking landscape layout"
ash "wm set-user-rotation lock 1" >/dev/null 2>&1 || true
sleep 3
dump_ui
orient="$(py_ui "$ARTDIR/ui.xml" orientation)"
if [[ "$orient" == "landscape" ]]; then
  assert_text "Fetch link" 15
  screenshot "landscape"
  # The download panel is capped and scrollable in landscape; prove the
  # download button is reachable with a swipe inside the panel.
  ash "input swipe 1200 900 1200 600 400" >/dev/null 2>&1 || true
  sleep 1
  if has_text "Download 1 track"; then
    log "landscape: download button reachable by scrolling"
  else
    log "WARN: download button not observed after landscape scroll"
  fi
else
  log "WARN: rotation did not apply (orientation=$orient); skipping landscape assertion"
fi
ash "wm set-user-rotation lock 0" >/dev/null 2>&1 || true
sleep 1
ash "wm set-user-rotation free" >/dev/null 2>&1 || true
sleep 2
assert_text "Fetch link" 15

# --- large font scale ---
log "checking large font scale"
ash "settings put system font_scale 1.5" >/dev/null 2>&1 || true
sleep 2
assert_text "Fetch link" 15
screenshot "large-font"
ash "settings put system font_scale ${FONT_SCALE:-1.0}" >/dev/null 2>&1 || true
sleep 2

# --- mode switch (video) ---
tap_text "Video"
sleep 1
assert_text "Quality (progressive video+audio)" 10
tap_text "360p"
sleep 1
assert_text "Download 1 track" 10
screenshot "video-mode"

# --- start download, pause, resume, stop ---
if has_text "Download 0 tracks"; then
  fail "Track already marked downloaded before smoke download (stale test artifact?)"
fi
tap_text_when_enabled "Download 1 track" 20 || tap_text "Download 1 track"
if wait_for_text "Pause" 20; then
  screenshot "downloading"
  # Pause/resume/stop are timing-sensitive on fast networks; treat as best-effort but verify what we can.
  if has_text "Pause"; then
    if try_tap_text "Pause"; then
      if wait_for_text "Resume" 10; then
        screenshot "paused"
        # The pause triggers a folder recheck; Resume stays disabled until that
        # check finishes, so retry until it is enabled (or the queue ends).
        resumed=0
        for _ in 1 2 3 4 5 6; do
          if tap_text_when_enabled "Resume" 4; then
            sleep 1
            if has_text "Pause"; then resumed=1; break; fi
            if ! has_text "Stop"; then break; fi
          fi
        done
        if [[ "$resumed" == "1" ]]; then
          screenshot "resumed"
        else
          wait_for_text "Pause" 5 || true
          screenshot "resumed"
        fi
      else
        log "WARN: pause tapped but Resume not observed (download may have finished)"
      fi
    else
      log "WARN: could not tap Pause (download may have finished)"
    fi
  fi

  sleep 2
  if has_text "Stop"; then
    try_tap_text "Stop" || true
    sleep 2
    screenshot "stopped"
    cache_list="$(ash "run-as $PKG ls cache/ 2>/dev/null" || true)"
    printf '%s\n' "$cache_list" > "$ARTDIR/cache-after-stop.txt"
    if printf '%s\n' "$cache_list" | grep -qE '^raw_.*jNQXAC9IVRw|^raw_audio_.*jNQXAC9IVRw|^muxed_.*jNQXAC9IVRw|^tagged_.*jNQXAC9IVRw'; then
      fail "temp raw files remained after Stop (see $ARTDIR/cache-after-stop.txt)"
    fi
    log "stop cleanup verified (no temp download files)"
  else
    log "download finished before Stop tap (acceptable on fast network/device)"
  fi
else
  log "WARN: download controls not observed (download may have completed very quickly)"
fi

# --- saved playlists screen ---
# Ensure we are back on main screen
ash "am start -n $ACTIVITY" >/dev/null 2>&1 || true
sleep 2
# If on saved playlists page, go back to main.
if has_text "Saved playlists" && ! has_text "Fetch link"; then
  ash "input keyevent 4" >/dev/null 2>&1 || true
  sleep 1
fi
# Open saved playlists via top-bar icon content-desc.
if tap_content_desc "Saved playlists"; then
  sleep 2
  assert_text "Saved playlists" 10
  screenshot "saved-playlists"
  if tap_content_desc "Remove"; then
    sleep 1
    assert_text "Delete saved playlist?" 10
    screenshot "delete-confirm"
    try_tap_text "Cancel" || true
    sleep 1
  fi
  # Back must return to the main page instead of leaving the app.
  ash "input keyevent 4" >/dev/null 2>&1 || true
  sleep 1
  assert_text "Fetch link" 10
else
  log "WARN: could not locate Saved playlists icon; skipping screen assertion"
fi

# --- session restore after a system kill (task must survive) ---
log "checking session restore after process kill"
pid_before="$(ash "pidof $PKG" 2>/dev/null | tr -d '\r' | awk '{print $1}')"
ash "input keyevent 3" >/dev/null 2>&1 || true
# am kill only kills cached processes; wait until the app is no longer
# perceptible so the restore path is really exercised.
pid_after="$pid_before"
for _ in $(seq 1 6); do
  sleep 5
  ash "am kill $PKG" >/dev/null 2>&1 || true
  pid_after="$(ash "pidof $PKG" 2>/dev/null | tr -d '\r' | awk '{print $1}')"
  [[ -z "$pid_after" ]] && break
done
ash "am start -n $ACTIVITY" >/dev/null 2>&1 || true
sleep 3
assert_text "Me at the zoo" 20
screenshot "restored"
if [[ -n "$pid_before" && "$pid_before" == "$pid_after" ]]; then
  log "WARN: process survived am kill; restore path not exercised"
else
  log "process was killed; session restore exercised"
fi

# --- VIEW intent from an external app/browser ---
log "checking VIEW intent"
ash "am force-stop $PKG" >/dev/null 2>&1 || true
ash "am start -a android.intent.action.VIEW -d 'https://youtu.be/jNQXAC9IVRw' -n $ACTIVITY" >/dev/null 2>&1 ||
  fail "failed to launch VIEW intent"
assert_text "Me at the zoo" 45
assert_text "Download 1 track" 20

assert_no_fatal_logcat
screenshot "final"

# cleanup app temp test artifacts (best effort)
cleanup_test_artifacts

log "PASS (artifacts: $ARTDIR)"
