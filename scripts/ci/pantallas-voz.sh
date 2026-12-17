# A voice of one's own: taken from a clip, saved, its model downloaded, and
# read with by hand and by an agent. Sourced by pantallas-corte.sh, with its
# functions. The voice is a public domain reading the engine carries.
curl -fsSL -o /tmp/lector.flac "https://raw.githubusercontent.com/$GITHUB_REPOSITORY/$GITHUB_SHA/src/crates/concat-speech/voices/mark-f-smith.flac"
ffmpeg -v error -y -i /tmp/lector.flac -f lavfi -i testsrc2=s=406x720:r=30 -map 1:v -map 0:a -t 14 -shortest -c:v libx264 -pix_fmt yuv420p -c:a aac /tmp/lector.mp4
hand /tmp/lector.mp4 lector.mp4
cat > /tmp/puerta.py <<'PY'
import json, os, time, urllib.request
base = os.environ["BASE"]; path = base + "/Concat/voces"
def raw(tool, arguments):
    request = urllib.request.Request("http://127.0.0.1:47321/mcp", json.dumps({"jsonrpc": "2.0", "id": 9, "method": "tools/call", "params": {"name": tool, "arguments": arguments}}).encode(), {"Content-Type": "application/json", "Authorization": "Bearer " + os.environ["KEY"]})
    with urllib.request.urlopen(request, timeout=180) as reply: result = json.load(reply).get("result", {})
    if result.get("isError"): print("voz:", tool, "error:", str(result.get("content"))[:300])
    return result
def ask(tool, /, **arguments): return raw(tool, arguments).get("structuredContent") or {}
PY
KEY="$key" BASE="$files" PYTHONPATH=/tmp python3 - <<'PY'
from puerta import *
made = ask("project_create", location=base + "/Concat", name="voces", video={"width": 406, "height": 720, "rateNum": 30, "rateDen": 1})
media = ask("media_import", path=path, file="/data/local/tmp/corte/lector.mp4").get("createdId")
ask("clips_add_sequence", path=path, mediaIds=[media], start=0.0)
print("voz: before:", ask("voices_list")); ask("speech_say", path=path, text="Hola.", voice="Nadie")
ask("project_save", path=path); ask("project_close", path=path)
PY
adb shell pm grant $package android.permission.RECORD_AUDIO
adb shell am force-stop $package; adb shell am start -W -n $package/app.concat.editor.MainActivity --es open "$files/Concat/voces"; sleep 10
tool Audio; sleep 2; tool "Mis voces"; shot 3 voz-1; says | tr '\n' ' '; echo
tap Grabar; shot 4 voz-grabando; sleep 8; tap Terminar; shot 3 voz-grabada; tap "Volver a empezar"; sleep 2
tap "Usar la voz del clip"; sleep 2; tap "Nombre de la voz"; sleep 1; adb shell input text Lector; keys_away; shot 1 voz-2; says | tr '\n' ' '; echo
tap "Es mi voz, o .*"; sleep 1; shot 1 voz-2b; tap "Guardar mi voz"; shot 8 voz-3; says | tr '\n' ' '; echo
began=$(date +%s)
# The only one left to download in the list.
tap Descargar; shot 5 voz-descargando
for _ in $(seq 1 120); do says | grep -qE '^[0-9]+%$' || break; sleep 5; done; echo "voz: model in $(($(date +%s) - began)) s"
tap "Qué se debe decir"; sleep 1; adb shell "input text 'Hola%sa%stodos,%shoy%svamos%sa%shablar%sde%slas%shormigas%sy%sde%ssus%scultivos.'"; keys_away; shot 1 voz-4; began=$(date +%s); tap Leer; shot 3 voz-leyendo
for _ in $(seq 1 60); do says | grep -qE 'Leyendo|Preparando' || break; sleep 2; done; echo "voz: read in $(($(date +%s) - began)) s"; shot 1 voz-opcion-1; says | tr '\n' ' '; echo
# A second take of the same text, both listed, and the second one used.
tap "Otra opción"; sleep 3
for _ in $(seq 1 60); do says | grep -qE 'Leyendo|Preparando' || break; sleep 2; done; shot 1 voz-opciones; echo "voz: takes: $(says | grep -cE '^Opción [0-9]+$')"
at=$(adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1; adb shell cat /sdcard/ui.xml | tr '>' '\n' | grep -E 'text="Usar"' | sed -n 2p | sed -E 's/.*bounds="\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]".*/\1 \2 \3 \4/' | awk 'NF==4 {print int(($1+$3)/2), int(($2+$4)/2)}')
if [ -n "$at" ]; then adb shell input tap $at; else echo "not on screen: the second Usar"; fi
shot 3 voz-5; says | tr '\n' ' '; echo
adb logcat -d | grep -E "tts:|voice:|voices failed|not saved|AndroidRuntime: [A-Z]+ EXCEPTION|Fatal signal" | tail -20
KEY="$key" BASE="$files" PYTHONPATH=/tmp python3 - <<'PY'
from puerta import *
print("voz: voices:", ask("voices_list"))
for voice, text in (("lector", "¿Sabías que las hormigas cultivan su propia comida? Llevan millones de años haciéndolo."), ("phone", "Esta es la voz del teléfono.")):
    began = time.time(); found = ask("speech_say", path=path, text=text, voice=voice, start=16.0)
    while found.get("state") == "running": found = ask("speech_say", path=path, job=found["job"])
    print(f"voz: {voice}: {time.time() - began:.1f} s", found)
view = ask("timeline_read", path=path)
for media in view.get("media", []): print("voz: media:", media.get("name"), media.get("duration"), media.get("path"))
PY
