#!/usr/bin/env bash
set -euo pipefail

apk_dir="${1:-emulator-input}"
apk="$(find "$apk_dir" -type f -name '*.apk' | head -n 1)"
if [[ -z "${apk}" ]]; then
  echo "no APK found under ${apk_dir}" >&2
  exit 1
fi
mkdir -p emulator-output

tap_text() {
  local label="$1"
  adb shell uiautomator dump /sdcard/window.xml >/dev/null 2>&1 || return 1
  adb pull /sdcard/window.xml emulator-output/tmp-window.xml >/dev/null 2>&1 || return 1
  local coord
  coord="$(python3 .github/scripts/prologue_1_8_0_tap_text.py "$label" emulator-output/tmp-window.xml)" || return 1
  adb shell input tap $coord || return 1
}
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
# A cold emulator may show "Pixel Launcher isn't responding"; choose Wait and re-foreground.
for _ in 1 2 3; do
  tap_text "Wait" || tap_text "等待" || true
  sleep 3
  adb shell am start -W -n com.void.prologue.debug/moe.ouom.neriplayer.activity.MainActivity >/dev/null 2>&1 || true
  sleep 3
done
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
# Advance onboarding with text-aware taps supported in both Chinese and English.
tap_text "继续" || tap_text "Continue" || adb shell input tap 540 2200 || true
sleep 4
tap_text "继续" || tap_text "Continue" || adb shell input tap 540 2200 || true
sleep 4
adb shell input tap 540 2200 || true
sleep 4
# Skip notification explanation and optional system prompt.
tap_text "暂不授予" || tap_text "Not now" || true
sleep 3
tap_text "Don't allow" || tap_text "Don’t allow" || true
sleep 3
tap_text "仍然跳过" || tap_text "Skip anyway" || true
sleep 3
# Enter onboarding final action, then dismiss the DEBUG-build notice.
tap_text "进入序" || tap_text "Enter Prologue" || tap_text "Continue" || true
sleep 6
adb exec-out screencap -p > emulator-output/screen-6.png || true
adb shell uiautomator dump /sdcard/window.xml >/dev/null 2>&1 || true
adb pull /sdcard/window.xml emulator-output/window-6.xml >/dev/null 2>&1 || true
tap_text "确定" || tap_text "OK" || true
sleep 8
adb exec-out screencap -p > emulator-output/screen-main.png || true
adb shell uiautomator dump /sdcard/window.xml >/dev/null 2>&1 || true
adb pull /sdcard/window.xml emulator-output/window-main.xml >/dev/null 2>&1 || true
adb logcat -d -t 2000 > emulator-output/logcat.txt || true
if grep -q 'FATAL EXCEPTION' emulator-output/logcat.txt; then
  echo "fatal exception detected" >&2
  grep -A20 -B2 'FATAL EXCEPTION' emulator-output/logcat.txt >&2 || true
  exit 1
fi
echo "EMULATOR_SMOKE_OK"
