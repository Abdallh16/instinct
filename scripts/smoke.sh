#!/usr/bin/env bash
# Emulator smoke test (runs inside android-emulator-runner). Screen forced to 720x1480 @320dpi (Galaxy J6 class), Android 10.
set -u
PKG=com.instinct.assistant
OUT=smoke-out
mkdir -p "$OUT"
adb shell wm size 720x1480
adb shell wm density 320
sleep 3
adb shell wm size | tee "$OUT/wm-size.txt"
grep -q "Override size: 720x1480" "$OUT/wm-size.txt" || { echo "::error::SCREEN SIZE NOT 720x1480"; exit 1; }
adb install -r app/build/outputs/apk/debug/app-debug.apk || { echo "::error::INSTALL FAILED"; exit 1; }
adb logcat -c
adb shell am start -W -n "$PKG/com.instinct.browser.MainActivity" || { echo "::error::LAUNCH FAILED"; exit 1; }
sleep 5

dump() { adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb pull /sdcard/ui.xml "$OUT/$1.xml" >/dev/null 2>&1; }
tap_text() { # tap center of first node whose text contains $1
  dump cur
  python3 - "$1" <<'PY' > "$OUT/tap.txt"
import re,sys
x=open("smoke-out/cur.xml",encoding="utf-8").read()
for m in re.finditer(r'<node[^>]*?text="([^"]*)"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',x):
    if sys.argv[1] in m.group(1):
        a=list(map(int,m.groups()[1:])); print((a[0]+a[2])//2,(a[1]+a[3])//2); break
PY
  read -r X Y < "$OUT/tap.txt" || true
  if [ -z "${X:-}" ]; then echo "::error::TAP TARGET NOT FOUND: $1"; return 1; fi
  adb shell input tap "$X" "$Y"; sleep 2
}
shot() { adb exec-out screencap -p > "$OUT/$1.png"; }

shot 01-chat
dump chat
grep -q "AI agent" "$OUT/chat.xml" || { echo "::error::BRANDING TEXT MISSING (expected AI agent)"; exit 1; }
tap_text "الإعدادات" && shot 02-settings
tap_text "الأدوات" && sleep 6 && shot 03-browser-tab
tap_text "شات" && shot 04-back-chat
tap_text "الأدوات" && tap_text "الملفات" && shot 05-files
dump files
adb logcat -d > "$OUT/logcat.txt"
if adb shell pidof "$PKG" | grep -q .; then echo "APP RUNNING"; else echo "::error::APP NOT RUNNING"; exit 1; fi
if grep -E "FATAL EXCEPTION|ANR in" "$OUT/logcat.txt" | grep -q .; then echo "::error::CRASH IN LOGCAT"; grep -E -A8 "FATAL EXCEPTION" "$OUT/logcat.txt" | head -40; exit 1; fi
echo "SMOKE OK"
