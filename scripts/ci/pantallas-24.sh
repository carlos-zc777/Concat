# Corte 2.4: emojis by what is said, keywords in the captions, the other
# shape exported too, and photos from the internet (without a key here:
# its screen that asks for one). Sourced by pantallas-corte.sh after 2.3's.
adb shell am force-stop $package; adb shell am start -W -n $package/app.concat.editor.MainActivity --es open "$files/Concat/smoke"; sleep 10
tool Emojis; shot 2 emojis-1; tap "Escuchar y buscar"; for _ in $(seq 1 40); do [ -n "$(spot 'Escuchar y buscar')" ] && break; sleep 3; done
shot 1 emojis-2; echo "emojis: $(says | grep -E 'Poner [0-9]+|[0-9]:[0-9]{2} ·|No se dijo' | head -8 | tr '\n' '|')"
tap "Poner [0-9]+"; sleep 5; shot 1 emojis-3; echo "emojis: $(says | grep -E 'Se pusieron' | head -1)"; tap Cerrar; sleep 2
adb logcat -d | grep -E "concat-editor: emojis|AndroidRuntime: [A-Z]+ EXCEPTION|Fatal signal" | tail -3
# Captions with keywords: the switch is there and on.
tool Subtítulos; sleep 3; for _ in 1 2 3 4 5 6; do [ -n "$(spot 'Resaltar palabras clave')" ] && break; adb shell input swipe 900 2000 900 1450 300; sleep 1; done
shot 1 claves-1; echo "keywords switch: $(says | grep -c 'Resaltar palabras clave')"; tap Cerrar; sleep 2
# Photos from the internet: with no key, how to get one.
KEY="$key" BASE="$files" PYTHONPATH=/tmp python3 - <<'PY'
import os
from puerta23 import ask
try: ask("support_pictures", path=os.environ["BASE"] + "/Concat/smoke", pictures=[{"start": 1.0, "duration": 3.0, "what": "una montaña con nieve al amanecer"}])
except Exception as error: print("internet: failed:", repr(error))
PY
tool "Imágenes de apoyo"; sleep 3; shot 1 internet-1; tap Internet; sleep 3; shot 1 internet-2
echo "internet: $(says | grep -E 'Pexels|clave' | head -3 | tr '\n' '|')"; adb shell input keyevent KEYCODE_BACK; sleep 2; tap Cerrar; sleep 1
# Both shapes: the switch in Export, and the second project made.
tap Exportar; sleep 3; for _ in 1 2 3; do [ -n "$(spot 'También en .*')" ] && break; adb shell input swipe 540 2000 540 1200 300; sleep 1; done
shot 1 ambos-1; echo "both: $(says | grep -E 'También en' | head -1)"; adb shell input keyevent KEYCODE_BACK; sleep 2
