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
  adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS > /dev/null 2>&1
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
  local at
  at=$(adb shell cat /sdcard/ui.xml | tr '>' '\n' | grep -E "(text|content-desc)=\"$1\"" | head -1 \
    | sed -E 's/.*bounds="\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]".*/\1 \2 \3 \4/' | awk 'NF==4 {print int(($1+$3)/2), int(($2+$4)/2)}')
  if [ -n "$at" ]; then adb shell input tap $at; else echo "not on screen: $1"; fi
}
# The emulator's own apps stall now and then, and their dialog covers ours.
adb shell settings put global hide_error_dialogs 1
# A clip of somebody talking with pauses of 1, 1.5 and 2 seconds, in place of
# the silent one, so the Silences tool has something to find.
if { sudo apt-get update -q && sudo apt-get install -y -q espeak-ng ffmpeg; } > /tmp/apt.log 2>&1; then
  n=0
  for line in "Hola, bienvenidos a un nuevo video del canal." "Hoy vamos a hablar de las hormigas y de sus cultivos." "Espero que les guste, nos vemos en el próximo."; do
    n=$((n + 1)); espeak-ng -v es-419 -s 150 -w "/tmp/voz$n.wav" "$line"
  done
  ffmpeg -v error -y -i /tmp/voz1.wav -i /tmp/voz2.wav -i /tmp/voz3.wav -f lavfi -i testsrc2=s=540x960:r=30 -filter_complex \
    "[0]aresample=44100,adelay=1000,apad=pad_dur=1.5[a];[1]aresample=44100,apad=pad_dur=2[b];[2]aresample=44100[c];[a][b][c]concat=n=3:v=0:a=1[s]" \
    -map 3:v -map "[s]" -shortest -pix_fmt yuv420p -c:v libx264 -c:a aac /tmp/voz.mp4
  ffmpeg -hide_banner -i /tmp/voz.mp4 -af silencedetect=noise=-40dB:d=0.4 -f null - 2>&1 | grep -E "Duration|silence_"
  scripts/ci/smoke-android.sh --out "$out/voz" --no-install --export /tmp/voz.mp4 apk/Concat-*.apk > /dev/null || echo "the talking clip did not export"
else
  echo "no voice to test with:"; tail -5 /tmp/apt.log
fi
adb shell am force-stop $package
adb shell cmd locale set-app-locales $package --locales es > /dev/null 2>&1
adb shell am start -W -n $package/app.concat.editor.MainActivity --es open "$files/Concat/smoke"
shot 12 editor
tap Silencios; shot 12 silencios
adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
adb shell cat /sdcard/ui.xml | grep -oE 'text="[^"]+"' | tr '\n' ' '; echo
tap "Quitar [0-9]+"; shot 6 silencios-quitados
adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
adb shell cat /sdcard/ui.xml | grep -oE 'text="[^"]+"' | tr '\n' ' '; echo
adb logcat -d | grep -E "pauses:|AndroidRuntime: [A-Z]+ EXCEPTION" | tail -20
adb shell input keyevent KEYCODE_HOME; sleep 3
adb shell am force-stop $package
adb shell am start -W -n $package/app.concat.editor.MainActivity --es open "$files/Concat/smoke"
sleep 10
for panel in Efectos Filtros; do tap "$panel"; shot 6 "panel-$panel"; adb shell input keyevent KEYCODE_BACK; sleep 2; done
adb shell am force-stop $package
adb shell "rm -f $files/smoke-export.* /sdcard/Android/media/$package/smoke-export.*"
adb shell am start -W -n $package/app.concat.editor.MainActivity
shot 8 inicio
adb shell input tap 960 2230; shot 4 ajustes
for n in 2 3; do adb shell input swipe 540 1800 540 600 400; shot 3 "ajustes-$n"; done
exit 0
