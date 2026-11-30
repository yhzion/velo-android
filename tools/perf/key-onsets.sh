#!/bin/bash
# key-onsets.sh MODE [PRESSES] [HOLD_MS]
#
# Measures when each key press's face, vibration and sound start (#386, docs/perf.md "Key press feel"), on the
# device, with no sound: the key bar preview of a debug build measures (`-e measure on`), and the core writes silence
# meanwhile. MODE is `on` (the senses as the core plans them on this phone) or `off` (each sense at once, as a phone
# the core does not align does). Each of the four key groups (Escape, Tab, Control, Up) is pressed PRESSES times
# (30), each press held HOLD_MS (150), and a held Backspace makes repeats. The rows go to
# $VELO_PERF_OUT/key-onsets/<MODE>.csv and the sum to the screen (key-onsets.py).
#
# VELO_PKG is the measuring build's package (a debug build installed beside a release one is
# io.github.yhzion.velo.dev). VELO_PERF_GUARD, if set, is a command run before each batch of input that must
# succeed (a device lock).
set -euo pipefail
source "$(dirname "$0")/perf.env"
MODE=$1
N=${2:-30}
HOLD=${3:-150}
case "$MODE" in on) ALIGN="" ;; off) ALIGN="-e align off" ;; *) echo "MODE is on or off" >&2; exit 2 ;; esac
ACT=$VELO_PKG/io.github.yhzion.velo.ui.KeyBarPreviewActivity
FILES=/sdcard/Android/data/$VELO_PKG/files
OUT=$VELO_PERF_OUT/key-onsets
mkdir -p "$OUT"
guard() { if [ -n "${VELO_PERF_GUARD:-}" ]; then bash -c "$VELO_PERF_GUARD" || { echo "key-onsets: guard refused" >&2; exit 3; }; fi; }

guard
"$ADB" shell "input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard; cmd window user-rotation lock 0; rm -f $FILES/key-onsets.csv $FILES/key-onsets-accel.csv; logcat -c"
"$ADB" shell "am start -W -n $ACT -e measure on $ALIGN" >/dev/null
# The key sounds' stream opens and is judged in the first second and a half.
sleep 3
"$ADB" shell "uiautomator dump /sdcard/key-onsets-ui.xml" >/dev/null
"$ADB" shell "cat /sdcard/key-onsets-ui.xml" > "$OUT/ui.xml"
center() {
  python3 - "$OUT/ui.xml" "$1" <<'PY'
import re, sys
s = open(sys.argv[1]).read()
m = re.search(r'content-desc="%s"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"' % re.escape(sys.argv[2]), s)
if not m: sys.exit("no key named " + sys.argv[2])
x1, y1, x2, y2 = map(int, m.groups())
print((x1 + x2) // 2, (y1 + y2) // 2)
PY
}
for name in Escape Tab Control Up; do
  read -r x y < <(center "$name")
  guard
  "$ADB" shell "for i in \$(seq $N); do input swipe $x $y $x $y $HOLD; sleep 0.45; done"
done
# A hold: the long-press timeout, then a repeat every 60 ms.
read -r x y < <(center Backspace)
guard
"$ADB" shell "input swipe $x $y $x $y 1800"
sleep 2
"$ADB" shell "am start -n $ACT -e measure report" >/dev/null
sleep 1
"$ADB" shell "logcat -d -s VeloKeyOnset:*" > "$OUT/$MODE.log"
"$ADB" shell "cat $FILES/key-onsets.csv" > "$OUT/$MODE.csv"
"$ADB" shell "cat $FILES/key-onsets-accel.csv" > "$OUT/$MODE-accel.csv"
"$ADB" shell "am start -n $ACT -e measure off; cmd window user-rotation free" >/dev/null
python3 "$PERF_DIR/key-onsets.py" "$OUT/$MODE.csv"
