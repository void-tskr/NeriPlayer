#!/usr/bin/env bash
set -euo pipefail
apk_dir="${1:-emulator-input}"
apk="$(find "$apk_dir" -type f -name '*.apk' | head -n 1)"
[[ -n "${apk}" ]] || { echo "no APK"; exit 1; }
mkdir -p emulator-output
tap_text() {
  local label="$1"
  adb shell uiautomator dump /sdcard/window.xml >/dev/null 2>&1 || return 1
  adb pull /sdcard/window.xml emulator-output/tmp-window.xml >/dev/null 2>&1 || return 1
  local coord
  coord="$(python3 .github/scripts/prologue_1_8_0_tap_text.py "$label" emulator-output/tmp-window.xml)" || return 1
  echo "tap_text '$label' at $coord"
  adb shell input tap $coord || return 1
}
snap() {
  local n="$1"
  adb exec-out screencap -p > "emulator-output/screen-${n}.png" || true
  adb shell uiautomator dump /sdcard/window.xml >/dev/null 2>&1 || true
  adb pull /sdcard/window.xml "emulator-output/window-${n}.xml" >/dev/null 2>&1 || true
}
adb install -r "${apk}"
adb shell am force-stop com.void.prologue.debug || true
adb shell monkey -p com.void.prologue.debug -c android.intent.category.LAUNCHER 1 || true
sleep 15
tap_text "Wait" || tap_text "等待" || true
sleep 5
adb shell am start -W -n com.void.prologue.debug/moe.ouom.neriplayer.activity.MainActivity || true
sleep 12
tap_text "Wait" || tap_text "等待" || true
sleep 5
adb shell dumpsys package com.void.prologue.debug | grep -E 'versionName|versionCode' > emulator-output/package.txt || true
snap 1
tap_text "继续" || tap_text "Continue" || true
sleep 8
snap 2
tap_text "继续" || tap_text "Continue" || true
sleep 8
snap 3
tap_text "我已阅读并同意" || tap_text "I have read and agree" || tap_text "Continue" || true
sleep 8
snap 4
tap_text "暂不授予" || tap_text "Not now" || true
sleep 8
snap 5
tap_text "Don't allow" || tap_text "Don’t allow" || true
sleep 8
snap 6
tap_text "仍然跳过" || tap_text "Skip anyway" || true
sleep 8
snap 7
tap_text "进入序" || tap_text "Enter 序" || true
sleep 10
# The onboarding button is the right-hand footer button; tap its center as a fallback.
adb shell input tap 650 2200 || true
sleep 8
snap 8
tap_text "确定" || tap_text "Confirm" || tap_text "OK" || true
sleep 10
snap main
adb shell dumpsys activity activities > emulator-output/activities.txt || true
adb logcat -d -t 2000 > emulator-output/logcat.txt || true
if grep -q 'FATAL EXCEPTION' emulator-output/logcat.txt; then
  grep -A20 -B2 'FATAL EXCEPTION' emulator-output/logcat.txt >&2 || true
  exit 1
fi
echo "EMULATOR_SMOKE_OK"
