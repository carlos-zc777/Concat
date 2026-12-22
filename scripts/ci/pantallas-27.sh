# Corte 2.7: two pictures on screen (split, reaction, before and after), the
# pacing check and captions in English. Sourced by pantallas-corte.sh after
# 2.6.1's, which leaves somebody talking in "smoke" and a model that hears.
# A name of its own: over a file of the same name Android may hand out the new
# picture cut at the old one's length. In Descargas too, where Android 11's
# picker opens after a copy was saved there.
photo() { adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1; adb shell cat /sdcard/ui.xml | tr '>' '\n' | grep -iE 'content-desc="(Photo|Foto|Media item|.*taken on|.*tomada)[^"]*"|text="foto[0-9]*\.jpg"' | head -1 | sed -E 's/.*bounds="\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]".*/\1 \2 \3 \4/' | awk 'NF==4 {y=int(($2+$4)/2); if ($4-$2<120) y-=210; print int(($1+$3)/2), y}'; }
# The picker is another app: left open, it stays over Corte.
no_photo() { echo "layout: no photo to pick"; shot 1 dos-sin-foto; for each_app in com.google.android.documentsui com.android.documentsui; do adb shell am force-stop $each_app; done; adb shell input keyevent KEYCODE_BACK; }
if [ -f /tmp/mul.mp4 ]; then
  ffmpeg -v error -y -f lavfi -i "gradients=s=1280x720:c0=orange:c1=green" -frames:v 1 /tmp/foto.jpg; adb shell mkdir -p /sdcard/Pictures /sdcard/Download; adb push /tmp/foto.jpg /sdcard/Pictures/foto27.jpg > /dev/null; adb push /tmp/foto.jpg /sdcard/Download/foto28.jpg > /dev/null
  adb shell content call --uri content://media --method scan_volume --arg external_primary > /dev/null 2>&1; sleep 2
  reopen() { adb shell am force-stop $package; adb shell am start -W -n $package/app.concat.editor.MainActivity --es open "$files/Concat/smoke" > /dev/null; sleep 10; }
  reopen
  # Pacing first: a talk with nothing over it has something to say.
  tool Ritmo; sleep 2; shot 1 ritmo27-1; echo "pacing: $(says | grep -E 'sin cambios|Empieza sin|se ve bien' | tr '\n' '|')"
  tap Zoom; sleep 2; echo "pacing to zoom: $(says | grep -c 'Zoom automático')"; tap Cerrar; sleep 1
  for each in "Pantalla dividida:dividida" "Reacción:reaccion" "Antes y después:antes"; do
    reopen; tool "Dos en pantalla"; sleep 2; [ "${each#*:}" = dividida ] && shot 1 dos-panel
    tap "${each%%:*}"; sleep 7; at=$(photo); [ -z "$at" ] && { tap Imágenes; sleep 4; at=$(photo); }
    if [ -n "$at" ]; then adb shell input tap $at; else no_photo; fi
    sleep 9; shot 1 "dos-${each#*:}"; tap Deshacer; sleep 3; shot 1 "dos-${each#*:}-deshecho"
  done
  # The same over a talk already cut into pieces (2.3's): every one takes its half.
  if adb shell ls "$files/Concat/seguir/concat.json" > /dev/null 2>&1; then
    adb shell am force-stop $package; adb shell am start -W -n $package/app.concat.editor.MainActivity --es open "$files/Concat/seguir" > /dev/null; sleep 10
    tool "Dos en pantalla"; sleep 2; tap "Pantalla dividida"; sleep 7; at=$(photo); [ -z "$at" ] && { tap Imágenes; sleep 4; at=$(photo); }
    if [ -n "$at" ]; then adb shell input tap $at; else no_photo; fi
    sleep 10; shot 1 dos-cortado; tap Deshacer; sleep 3
  fi
  # The best model in Limpieza: offered where it is downloaded, and off.
  reopen; tool Limpieza; sleep 2; for _ in 1 2 3 4 5 6; do [ -n "$(spot 'Oír con Muy preciso')" ] && break; adb shell input swipe 900 2000 900 1650 400; sleep 1; done
  shot 1 limpieza27; echo "clean with the best: $(says | grep -c 'Oír con Muy preciso')"; tap Cerrar; sleep 1
  # Captions in English, with the model that can.
  reopen; tool Subtítulos; sleep 3
  up27() { adb shell input swipe 900 2000 900 1650 400; sleep 1; }
  for _ in $(seq 1 14); do [ -n "$(spot 'Preciso .varios idiomas.')" ] && break; up27; done; tap 'Preciso .varios idiomas.'; sleep 1
  for _ in $(seq 1 14); do [ -n "$(spot 'Subtítulos en inglés')" ] && break; up27; done; up27
  at=$(spot 'Subtítulos en inglés'); [ -n "$at" ] && adb shell input tap 960 "${at#* }"; sleep 1; shot 1 ingles-1
  for _ in $(seq 1 14); do [ -n "$(spot Transcribir)" ] && break; up27; done
  tap Transcribir; for _ in $(seq 1 80); do [ -n "$(spot Colocar)" ] && break; sleep 4; done; shot 1 ingles-2
  echo "english: $(says | grep -vE '^[0-9:. ]+$' | sed -n '/Se oy/,$p' | head -8 | tr '\n' '|')"
  tap Colocar; sleep 5; shot 1 ingles-3
  adb logcat -d | grep -E "layout [A-Z]|captions:|concat-editor.*(failed|could not)|AndroidRuntime: [A-Z]+ EXCEPTION|Fatal signal" | tail -14
fi
