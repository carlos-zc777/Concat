# Sound effects, the pictures an agent asks for, and the notice that it is
# done. Sourced by pantallas-corte.sh after pantallas-voz.sh, with its project.
type photo > /dev/null 2>&1 || photo() { adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1; adb shell cat /sdcard/ui.xml | tr '>' '\n' | grep -iE 'content-desc="(Photo|Foto|Media item|.*taken on|.*tomada)[^"]*"|text="foto\.jpg"' | head -1 | sed -E 's/.*bounds="\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]".*/\1 \2 \3 \4/' | awk 'NF==4 {y=int(($2+$4)/2); if ($4-$2<120) y-=210; print int(($1+$3)/2), y}'; }
ffmpeg -v error -y -f lavfi -i "gradients=s=1280x720:c0=orange:c1=green" -frames:v 1 /tmp/foto.jpg; adb shell mkdir -p /sdcard/Pictures; adb push /tmp/foto.jpg /sdcard/Pictures/foto.jpg > /dev/null
adb shell content call --uri content://media --method scan_volume --arg external_primary > /dev/null 2>&1; sleep 2
KEY="$key" BASE="$files" PYTHONPATH=/tmp python3 - <<'PY'
from puerta import *
ask("title_add", path=path, start=0.0, duration=8.0, above=True, style={"content": "El título queda encima", "fontSize": 0.06, "color": "#ffd400"})
print("apoyo: asked:", ask("support_pictures", path=path, pictures=[{"start": 2.0, "duration": 2.5, "what": "hormigas cargando hojas"}, {"start": 6.0, "duration": 3, "what": "un hongo creciendo"}]))
ask("project_save", path=path)
PY
adb shell am force-stop $package; adb shell am start -W -n $package/app.concat.editor.MainActivity --es open "$files/Concat/voces"; sleep 10
tool "Imágenes de apoyo"; shot 3 apoyo-1; says | tr '\n' ' '; echo
tap Elegir; sleep 7; at=$(photo); [ -z "$at" ] && { tap Imágenes; sleep 4; at=$(photo); }; echo "photo at: $at"; if [ -n "$at" ]; then adb shell input tap $at; else shot 1 galeria-sin-foto; adb shell input keyevent KEYCODE_BACK; fi; shot 8 apoyo-2; says | tr '\n' ' '; echo; adb shell am force-stop com.google.android.documentsui; tap Cerrar; sleep 2
tool Audio; sleep 2; tool "Efectos de sonido"; shot 3 sonidos-1; says | tr '\n' ' '; echo; tap Golpe; sleep 1
for _ in 1 2; do at=$(spot Poner); adb shell input tap $at; sleep 4; done; shot 1 sonidos-2
KEY="$key" BASE="$files" OUT="$out" PYTHONPATH=/tmp python3 - <<'PY'
import base64
from puerta import *
view = ask("timeline_read", path=path)["timeline"]
print("apoyo: lanes, top first:", [track.get("id") for track in view["tracks"]])
for clip in view["clips"]: print("apoyo:", clip["kind"], clip["track"], clip["start"], clip["end"], clip.get("name"), clip.get("text"))
print("apoyo: left:", ask("support_pictures", path=path))
for part in raw("preview_frame", {"path": path, "time": 3.0}).get("content", []):
    if part.get("type") == "image": open(os.environ["OUT"] + "/apoyo-cuadro.png", "wb").write(base64.b64decode(part["data"]))
PY
adb logcat -d | grep -E "corte-editor|concat-editor|AndroidRuntime: [A-Z]+ EXCEPTION|Fatal signal" | grep -vE "D concat" | tail -12
