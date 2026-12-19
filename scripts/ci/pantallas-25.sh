# Corte 2.5: a recipe saved and run with one tap, the before held to
# compare, and the history with every change by its name. Sourced by
# pantallas-corte.sh after 2.4's.
adb shell am force-stop $package; adb shell am start -W -n $package/app.concat.editor.MainActivity --es open "$files/Concat/seguir"; sleep 10
tool Limpieza; sleep 3; shot 1 receta-1
# Only the quick steps and two extras, so the run is short: no voice, levels or colour.
# A switch is on the right of its words: tapping the words does nothing.
flip() {
  local at; for _ in 1 2 3 4; do at=$(spot "$1"); [ -n "$at" ] && break; adb shell input swipe 540 2000 540 1500 300; sleep 1; done
  if [ -n "$at" ]; then adb shell input tap 985 "${at#* }"; sleep 1; else echo "not on screen: $1"; fi
}
for step in 'Ruido de fondo' 'Volúmenes' 'Color' 'Muletillas y repeticiones'; do flip "$step"; done
for extra in 'Zoom automático' 'Barra de progreso'; do flip "$extra"; done
for _ in 1 2 3; do [ -n "$(spot 'Guardar esto como receta')" ] && break; adb shell input swipe 540 2000 540 1500 300; sleep 1; done
tap 'Guardar esto como receta'; sleep 2; tap 'Nombre de la receta.*'; sleep 1; adb shell "input text 'Prueba'"; sleep 1; keys_away
tap 'Guardar'; sleep 2; shot 1 receta-2
echo "receta: saved $(says | grep -cE '^Prueba$')"
for _ in 1 2 3 4 5 6; do [ -n "$(spot 'Prueba')" ] && break; adb shell input swipe 540 1500 540 2000 300; sleep 1; done
tap 'Prueba'; for _ in $(seq 1 60); do [ -n "$(spot 'Mantén presionado.*')" ] && break; sleep 3; done
shot 1 receta-3; echo "receta: $(says | grep -E 'silencio|Zoom|zoom|barra|Barra|frases' | head -5 | tr '\n' '|')"
adb logcat -d | grep -E "concat-editor: recipe|AndroidRuntime: [A-Z]+ EXCEPTION|Fatal signal" | tail -3
# The before, held: the switch says so while the finger is down.
at=$(spot 'Mantén presionado.*')
if [ -n "$at" ]; then
  adb shell input swipe $at $at 6000 &
  sleep 3; shot 0 antes-sostenido; echo "antes: $(says | grep -E 'Así estaba antes' | head -1)"
  wait; sleep 3; echo "antes after: $(says | grep -E 'Mantén presionado' | head -1)"
else echo "not on screen: Mantén presionado"; fi
tap Cerrar; sleep 2
# The history: every change by its name, the latest first.
tap Historial; sleep 3; shot 1 historial-1
echo "historial: $(says | grep -vE '^(Volver a antes|Rehacer)$' | sed -n '/Cada cambio/,$p' | head -10 | tr '\n' '|')"
tap 'Volver a antes'; sleep 4; shot 1 historial-2
echo "historial after: $(says | grep -cE '^Rehacer$') to redo"
tap Cerrar; sleep 1
