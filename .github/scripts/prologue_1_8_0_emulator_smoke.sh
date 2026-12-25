#!/usr/bin/env bash
set -euo pipefail

apk_dir="${1:-emulator-input}"
apk="$(find "$apk_dir" -type f -name '*.apk' | head -n 1)"
if [[ -z "${apk}" ]]; then
  echo "no APK found under ${apk_dir}" >&2
  exit 1
fi
mkdir -p emulator-output
echo "Installing ${apk}"
adb install -r "${apk}"
adb shell am force-stop com.void.prologue.debug || true
adb shell monkey -p com.void.prologue.debug -c android.intent.category.LAUNCHER 1
sleep 12
# Cold emulator boot may raise a launcher ANR dialog; dismiss it and foreground the app.
adb shell input tap 540 1355 || true
sleep 3
adb shell am start -W -n com.void.prologue.debug/moe.ouom.neriplayer.activity.MainActivity || true
sleep 8
adb shell dumpsys package com.void.prologue.debug | grep -E 'versionName|versionCode' > emulator-output/package.txt || true
pid="$(adb shell pidof com.void.prologue.debug 2>/dev/null | tr -d '\r' || true)"
echo "PID=${pid}"
if [[ -z "${pid}" ]]; then
  echo "app process not running after launch" >&2
  adb logcat -d -t 2000 > emulator-output/logcat.txt || true
  exit 1
fi
adb shell dumpsys activity activities > emulator-output/activities.txt || true
grep -E 'mResumedActivity|topResumedActivity' emulator-output/activities.txt || true
adb exec-out screencap -p > emulator-output/screen.png
adb shell uiautomator dump /sdcard/window.xml >/dev/null 2>&1 || true
adb pull /sdcard/window.xml emulator-output/window-1.xml >/dev/null 2>&1 || true
# Language-agnostic onboarding taps: Continue -> motion -> privacy -> notification dialog(s) -> main app.
for step in 2 3 4; do
  adb shell input tap 540 2200 || true
  sleep 4
  adb exec-out screencap -p > emulator-output/screen-$step.png || true
  adb shell uiautomator dump /sdcard/window.xml >/dev/null 2>&1 || true
  adb pull /sdcard/window.xml emulator-output/window-$step.xml >/dev/null 2>&1 || true
done
# Dismiss first notification permission dialog (left button).
adb shell input tap 350 1400 || true
sleep 4
adb exec-out screencap -p > emulator-output/screen-5.png || true
adb shell uiautomator dump /sdcard/window.xml >/dev/null 2>&1 || true
adb pull /sdcard/window.xml emulator-output/window-5.xml >/dev/null 2>&1 || true
# Dismiss second confirmation (left button), then enter main app.
adb shell input tap 350 1537 || true
sleep 4
adb exec-out screencap -p > emulator-output/screen-6.png || true
adb shell uiautomator dump /sdcard/window.xml >/dev/null 2>&1 || true
adb pull /sdcard/window.xml emulator-output/window-6.xml >/dev/null 2>&1 || true
adb shell input tap 540 2200 || true
sleep 8
adb exec-out screencap -p > emulator-output/screen-7.png || true
adb shell uiautomator dump /sdcard/window.xml >/dev/null 2>&1 || true
adb pull /sdcard/window.xml emulator-output/window-7.xml >/dev/null 2>&1 || true
# Dismiss the DEBUG-build notice and capture the actual application page.
adb shell input tap 540 1373 || true
sleep 8
adb exec-out screencap -p > emulator-output/screen-8.png || true
adb shell uiautomator dump /sdcard/window.xml >/dev/null 2>&1 || true
adb pull /sdcard/window.xml emulator-output/window-8.xml >/dev/null 2>&1 || true
adb logcat -d -t 2000 > emulator-output/logcat.txt || true
if grep -q 'FATAL EXCEPTION' emulator-output/logcat.txt; then
  echo "fatal exception detected" >&2
  grep -A20 -B2 'FATAL EXCEPTION' emulator-output/logcat.txt >&2 || true
  exit 1
fi
echo "EMULATOR_SMOKE_OK"
