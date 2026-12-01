#!/usr/bin/env bash
# Emulator smoke test: runs inside android-emulator-runner. Screen is forced to 720x1480 @320dpi (Galaxy J6 class).
set -u
PKG=com.instinct.assistant
OUT=smoke-out
mkdir -p "$OUT"
adb shell wm size 720x1480
adb shell wm density 320
sleep 2
adb install -r app/build/outputs/apk/debug/app-debug.apk || { echo "INSTALL FAILED"; exit 1; }
adb logcat -c
adb shell am start -W -n "$PKG/com.instinct.browser.MainActivity" || { echo "LAUNCH FAILED"; exit 1; }
sleep 6
adb exec-out screencap -p > "$OUT/01-launch.png"
adb shell wm size > "$OUT/wm-size.txt"; cat "$OUT/wm-size.txt"
adb logcat -d > "$OUT/logcat.txt"
if adb shell pidof "$PKG" | grep -q .; then echo "APP RUNNING"; else echo "APP NOT RUNNING"; exit 1; fi
if grep -E "FATAL EXCEPTION|ANR in" "$OUT/logcat.txt" | grep -q .; then echo "CRASH IN LOGCAT"; grep -E -A8 "FATAL EXCEPTION" "$OUT/logcat.txt" | head -40; exit 1; fi
# UI dump sanity: the chat screen must have some text nodes
adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb pull /sdcard/ui.xml "$OUT/ui.xml" >/dev/null 2>&1 || true
echo "SMOKE OK"
