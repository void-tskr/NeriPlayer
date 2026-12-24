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
adb logcat -d -t 2000 > emulator-output/logcat.txt || true
if grep -q 'FATAL EXCEPTION' emulator-output/logcat.txt; then
  echo "fatal exception detected" >&2
  grep -A20 -B2 'FATAL EXCEPTION' emulator-output/logcat.txt >&2 || true
  exit 1
fi
echo "EMULATOR_SMOKE_OK"
