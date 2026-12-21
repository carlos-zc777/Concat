#!/usr/bin/env bash
# Screenshots of Corte with a project in it, for a person to look at: the
# editor, a clip selected, home and settings. Runs after smoke-android.sh
# --export, which leaves the project "smoke". Never fails the run.
set -uo pipefail
out=${1:?}; package=app.corte.editor; files=/sdcard/Android/data/$package/files
mkdir -p "$out"
shot() { sleep "$1"; adb exec-out screencap -p > "$out/$2.png" || true; }
# The middle of the first thing on screen whose text or description is $1.
spot() {
  adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS > /dev/null 2>&1
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
  adb shell cat /sdcard/ui.xml | tr '>' '\n' | grep -E "(text|content-desc)=\"$1\"" | head -1 \
    | sed -E 's/.*bounds="\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]".*/\1 \2 \3 \4/' | awk 'NF==4 {print int(($1+$3)/2), int(($2+$4)/2)}'
}
# Taps it.
tap() { local at; at=$(spot "$1"); if [ -n "$at" ]; then adb shell input tap $at; else echo "not on screen: $1"; fi; }
# A tool of the editor's bar, which runs past the screen's edge.
tool() {
  for _ in 1 2 3 4 5 6 7 8 9; do [ -n "$(spot "$1")" ] && { tap "$1"; return; }; adb shell input swipe 950 2226 250 2226 300; sleep 1; done
  for _ in 1 2 3 4 5 6 7 8 9; do adb shell input swipe 250 2226 950 2226 200; done; sleep 1; tap "$1"
}
# The keyboard away, when there is one.
keys_away() { adb shell dumpsys input_method | grep -q 'mInputShown=true' && { adb shell input keyevent KEYCODE_BACK; sleep 2; }; }
# Holds a finger on it.
hold() { local at; at=$(spot "$1"); if [ -n "$at" ]; then adb shell input swipe $at $at 900; else echo "not on screen: $1"; fi; }
# The guide that opens by itself on the home screen, left.
no_guide() { sleep 4; [ -n "$(spot '(Saltar|Skip)')" ] && { shot 1 guia-primera; tap '(Saltar|Skip)'; sleep 2; }; }
# Everything written on screen, a line each.
says() { adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1; adb shell cat /sdcard/ui.xml | tr '\n' ' ' | grep -oE '(text|content-desc)="[^"]+"' | cut -d'"' -f2 | sed 's/&#10;/\n/g' | grep -vE '^ *$'; }
# The emulator's own apps stall now and then, and their dialog covers ours.
adb shell settings put global hide_error_dialogs 1
api=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
# Before Android 13 an app's language is the phone's: the whole phone in Spanish.
if [ "$api" -lt 33 ]; then
  adb root > /dev/null; sleep 5; adb wait-for-device
  adb shell "setprop persist.sys.locale es-US; setprop sys.boot_completed 0; stop; sleep 3; start"
  for _ in $(seq 1 60); do [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ] && break; sleep 5; done
  # Not root any more: a file it pushes is one the app may not open.
  adb unroot > /dev/null; sleep 5; adb wait-for-device
  sleep 15; adb shell settings put global hide_error_dialogs 1; adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard
fi
sudo apt-get update -q > /dev/null; sudo apt-get install -y -q ffmpeg > /tmp/apt.log 2>&1
adb shell am force-stop $package
adb shell cmd locale set-app-locales $package --locales es > /dev/null 2>&1
adb shell am start -W -n $package/app.concat.editor.MainActivity; sleep 8; no_guide
# Real talk with "eh" and "este" in it (Tele con Ciencia, UNAM, CC BY-SA 4.0),
# fetched for the run and kept nowhere, for the Fillers tool.
python3 - <<'PY'
import json, time, urllib.request
want = ["este libro eh cuando lo publicaron", "que luego eh pueden afectar", "bien es un s", "pues platiquenos que este este"]
got = {}
for q in ("eh", "este%20platiquenos"):
    u = f"https://datasets-server.huggingface.co/search?dataset=ciempiess/tele_con_ciencia&config=tele_con_ciencia&split=train&query={q}&length=65"
    for _ in range(10):
        try:
            d = json.load(urllib.request.urlopen(u, timeout=60))
            if d.get("rows"): break
        except Exception as e: print("again:", e)
        time.sleep(10)
    else: continue
    for r in d["rows"]:
        for i, w in enumerate(want):
            t = r["row"]["normalized_text"]
            if t.startswith(w) and i not in got:
                got[i] = t; open(f"/tmp/mul{i}", "wb").write(urllib.request.urlopen(r["row"]["audio"][0]["src"], timeout=60).read())
print("said:", [got[i] for i in sorted(got)])
PY
n=$(ls /tmp/mul[0-9] 2>/dev/null | wc -l)
if [ "$n" -gt 0 ]; then
  # The first words said twice, for the Repeats tool: a false start, then the take.
  ffmpeg -v error -y -i /tmp/mul0 -t 2.2 -c:a pcm_s16le -f wav /tmp/false.wav && ffmpeg -v error -y -i /tmp/false.wav -i /tmp/mul0 -filter_complex "[0]aresample=16000[a];[1]aresample=16000[b];[a][b]concat=n=2:v=0:a=1" -f wav /tmp/twice.wav && mv /tmp/twice.wav /tmp/mul0
  ffmpeg -v error -y $(for f in /tmp/mul[0-9]; do echo "-i $f"; done) -f lavfi -i testsrc2=s=540x960:r=30 -filter_complex \
    "concat=n=$n:v=0:a=1[s]" -map $n:v -map "[s]" -shortest -pix_fmt yuv420p -c:v libx264 -c:a aac /tmp/mul.mp4
  scripts/ci/smoke-android.sh --out "$out/mul" --no-install --export /tmp/mul.mp4 apk/Corte-*.apk > /dev/null || echo "the filler clip did not export"
  adb shell am force-stop $package
  adb shell am start -W -n $package/app.concat.editor.MainActivity --es open "$files/Concat/smoke"
  sleep 10
  words() { adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1; adb shell cat /sdcard/ui.xml | grep -oE 'text="[^"]+"' | tr '\n' ' '; echo; }
  tap Muletillas; shot 4 muletillas-1
  tap Descargar
  for _ in $(seq 1 40); do sleep 5; words | grep -q '%' || break; done
  shot 2 muletillas-2
fi
. scripts/ci/pantallas-27.sh
exit 0
