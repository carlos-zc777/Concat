# Corte 2.6.1: captions with the video's own words, and with the largest
# model, which is downloaded here as a person would. Sourced by
# pantallas-corte.sh, with its functions; /tmp/mul.mp4 is somebody talking.
# The button "$2" nearest the row that says "$1".
beside() {
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1; adb shell cat /sdcard/ui.xml > /tmp/ui261.xml
  python3 - "$1" "$2" <<'PY'
import re, sys
said = [(t, (int(a) + int(c)) // 2, (int(b) + int(d)) // 2) for t, a, b, c, d in re.findall(r'text="([^"]+)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', open("/tmp/ui261.xml", encoding="utf-8").read())]
row = next((y for t, x, y in said if re.fullmatch(sys.argv[1], t)), None)
near = sorted((abs(y - row), x, y) for t, x, y in said if row is not None and re.fullmatch(sys.argv[2], t))
if near and near[0][0] < 260: print(near[0][1], near[0][2])
PY
}
if [ -f /tmp/mul.mp4 ]; then
  adb shell am force-stop $package
  scripts/ci/smoke-android.sh --out "$out/letras" --no-install --export /tmp/mul.mp4 apk/Corte-*.apk > /dev/null || echo "the clip to caption did not export"
  up() { adb shell input swipe 900 2000 900 "${1:-1650}" 400; sleep 1; }
  lines() {
    for _ in $(seq 1 14); do [ -n "$(spot Transcribir)" ] && break; up 1500; done
    began=$(date +%s); tap Transcribir; for _ in $(seq 1 "$2"); do [ -n "$(spot Colocar)" ] && break; sleep 5; done
    shot 1 "letras-$1"; echo "letras $1: $(($(date +%s) - began)) s; $(says | grep -vE '^[0-9:. ]+$' | sed -n '/Se oy/,$p' | head -14 | tr '\n' '|')"
  }
  open_captions() {
    adb shell am force-stop $package; adb shell am start -W -n $package/app.concat.editor.MainActivity --es open "$files/Concat/smoke" > /dev/null; sleep 10
    # Far along the bar, past where `tool` looks.
    for _ in $(seq 1 12); do [ -n "$(spot Subtítulos)" ] && break; adb shell input swipe 900 2226 400 2226 400; sleep 1; done
    tap Subtítulos; sleep 3
  }
  open_captions; shot 1 letras-panel; echo "letras models: $(says | grep -E 'preciso|Preciso|Normal|Rápido' | tr '\n' '|')"
  # The words of this video, written once and kept for the next time.
  for _ in $(seq 1 14); do [ -n "$(spot 'Palabras de este video.*')" ] && break; up; done
  tap 'Palabras de este video.*'; sleep 2; adb shell input text "libro,platiquenos"; sleep 1; keys_away; shot 1 letras-palabras
  lines palabras 60
  open_captions; for _ in $(seq 1 14); do [ -n "$(spot 'libro,platiquenos')" ] && break; up; done
  echo "letras kept: $(says | grep -c 'libro,platiquenos')"
  # The largest model.
  open_captions; for _ in $(seq 1 14); do at=$(beside 'Muy preciso .*' Descargar); [ -n "$at" ] && break; up; done
  if [ -n "$at" ]; then
    adb shell input tap $at; shot 5 letras-descarga
    for _ in $(seq 1 200); do sleep 5; [ -z "$(beside 'Muy preciso .*' '.*%.*|Descargar|Cancelar')" ] && break; done
    [ -n "$(beside 'Muy preciso .*' '.*%.*|Descargar|Cancelar')" ] && echo "letras: the largest model did not finish downloading"
    tap 'Muy preciso .*'; sleep 1; shot 1 letras-grande; lines grande 150
  else echo "letras: the largest model is not offered"; fi
  adb logcat -d | grep -E "captions:|fillers:|AndroidRuntime: [A-Z]+ EXCEPTION|Fatal signal|lowmemorykiller.*corte" | tail -10
fi
