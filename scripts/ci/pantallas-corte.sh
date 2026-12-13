#!/usr/bin/env bash
# Screenshots of Corte with a project in it, for a person to look at: the
# editor, a clip selected, home and settings. Runs after smoke-android.sh
# --export, which leaves the project "smoke". Never fails the run.
set -uo pipefail
out=${1:?}; package=app.corte.editor; files=/sdcard/Android/data/$package/files
mkdir -p "$out"
shot() { sleep "$1"; adb exec-out screencap -p > "$out/$2.png" || true; }
# Taps the first thing on screen whose text or description is $1.
tap() {
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
  local at
  at=$(adb shell cat /sdcard/ui.xml | tr '>' '\n' | grep -E "(text|content-desc)=\"$1\"" | head -1 \
    | sed -E 's/.*bounds="\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]".*/\1 \2 \3 \4/' | awk 'NF==4 {print int(($1+$3)/2), int(($2+$4)/2)}')
  if [ -n "$at" ]; then adb shell input tap $at; else echo "not on screen: $1"; fi
}
adb shell am force-stop $package
adb shell "rm -f $files/smoke-export.* /sdcard/Android/media/$package/smoke-export.*"
adb shell cmd locale set-app-locales $package --locales es > /dev/null 2>&1
adb shell am start -W -n $package/app.concat.editor.MainActivity --es open "$files/Concat/smoke"
shot 12 editor
for panel in Efectos Filtros; do tap "$panel"; shot 6 "panel-$panel"; adb shell input keyevent KEYCODE_BACK; sleep 2; done
adb shell am force-stop $package
adb shell am start -W -n $package/app.concat.editor.MainActivity
shot 8 inicio
adb shell input tap 960 2230; shot 4 ajustes
for n in 2 3; do adb shell input swipe 540 1800 540 600 400; shot 3 "ajustes-$n"; done
exit 0
