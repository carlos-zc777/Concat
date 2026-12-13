#!/usr/bin/env bash
# Screenshots of Corte with a project in it, for a person to look at: the
# editor, a clip selected, home and settings. Runs after smoke-android.sh
# --export, which leaves the project "smoke". Never fails the run.
set -uo pipefail
out=${1:?}; package=app.corte.editor; files=/sdcard/Android/data/$package/files
mkdir -p "$out"
shot() { sleep "$1"; adb exec-out screencap -p > "$out/$2.png" || true; }
adb shell am force-stop $package
adb shell "rm -f $files/smoke-export.* /sdcard/Android/media/$package/smoke-export.*"
adb shell cmd locale set-app-locales $package --locales es > /dev/null 2>&1
adb shell am start -W -n $package/app.concat.editor.MainActivity --es open "$files/Concat/smoke"
shot 12 editor
adb shell input tap 700 1560; shot 4 editor-clip
adb shell input keyevent KEYCODE_BACK; sleep 2; adb shell input keyevent KEYCODE_BACK; sleep 3
adb shell am force-stop $package
adb shell am start -W -n $package/app.concat.editor.MainActivity
shot 8 inicio
adb shell input tap 960 2230; shot 4 ajustes
exit 0
