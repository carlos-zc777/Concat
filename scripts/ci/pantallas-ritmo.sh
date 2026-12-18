# Corte 2.1 and 2.2: cuts on the beat, a progress bar, zooms by the phrase, a
# hook, words covered and chapters. Sourced by pantallas-corte.sh, with its
# functions, $key, $files, $out, $put and $package.
# A song of clicks at 120 a minute (one every half second from 0.25 s) and three stills.
python3 - <<'PY'
import math, struct, wave
rate = 44100; out = wave.open("/tmp/ritmo.wav", "wb"); out.setnchannels(1); out.setsampwidth(2); out.setframerate(rate)
frames = bytearray()
for i in range(rate * 20):
    t = i / rate; since = (t - 0.25) % 0.5 if t >= 0.25 else 1
    level = 0.8 * math.exp(-since * 40) if since < 0.12 else 0.0
    frames += struct.pack("<h", int(32767 * (level * math.sin(2 * math.pi * 110 * t) + 0.01 * math.sin(2 * math.pi * 440 * t))))
out.writeframes(bytes(frames)); out.close()
PY
for n in 1 2 3; do ffmpeg -v error -y -f lavfi -i "testsrc2=s=720x1280,hue=h=$((n * 100))" -frames:v 1 /tmp/foto$n.png; hand /tmp/foto$n.png foto$n.png; done
hand /tmp/ritmo.wav ritmo.wav
cat > /tmp/puerta21.py <<'PY'
import json, os, urllib.request
base = os.environ["BASE"]; path = base + "/Concat/ritmo"
def ask(tool, /, **arguments):
    request = urllib.request.Request("http://127.0.0.1:47321/mcp", json.dumps({"jsonrpc": "2.0", "id": 9, "method": "tools/call", "params": {"name": tool, "arguments": arguments}}).encode(), {"Content-Type": "application/json", "Authorization": "Bearer " + os.environ["KEY"]})
    with urllib.request.urlopen(request, timeout=180) as reply: result = json.load(reply).get("result", {})
    if result.get("isError"): print("ritmo:", tool, "error:", str(result.get("content"))[:400])
    return result.get("structuredContent") or {}
def clips(where):
    for clip in ask("timeline_read", path=where)["timeline"]["clips"]:
        print("ritmo: clip:", {k: clip.get(k) for k in ("kind", "name", "start", "end", "trackId")}, "keys:", json.dumps(clip.get("keys") or clip.get("keyframes"))[:300])
PY
KEY="$key" BASE="$files" PYTHONPATH=/tmp python3 - <<'PY'
from puerta21 import *
try:
    ask("project_create", location=base + "/Concat", name="ritmo", video={"width": 720, "height": 1280, "rateNum": 30, "rateDen": 1})
    stills = [ask("media_import", path=path, file=f"/data/local/tmp/corte/foto{n}.png").get("createdId") for n in (1, 2, 3)]
    ask("clips_add_sequence", path=path, mediaIds=stills, start=0.0)
    song = ask("media_import", path=path, file="/data/local/tmp/corte/ritmo.wav").get("createdId")
    ask("clips_add_sequence", path=path, mediaIds=[song], start=0.0)
    clips(path); ask("project_save", path=path); ask("project_close", path=path)
except Exception as error: print("ritmo: failed:", repr(error))
PY
# The bar of tools is long: run along it until the one asked for shows.
tool() {
  for _ in 1 2 3 4 5 6 7 8; do [ -n "$(spot "$1")" ] && { tap "$1"; return; }; adb shell input swipe 950 2226 350 2226 400; sleep 1; done
  for _ in 1 2 3 4 5 6 7 8; do adb shell input swipe 250 2226 950 2226 200; done; sleep 1; tap "$1"
}
# Waits while $1 is off the screen: the panel's button is hidden while it works.
until_back() { for _ in $(seq 1 "${2:-40}"); do sleep 3; [ -n "$(spot "$1")" ] && break; done; }
adb shell am force-stop $package; adb shell am start -W -n $package/app.concat.editor.MainActivity --es open "$files/Concat/ritmo"; sleep 10
shot 1 ritmo-0; tool "Al ritmo"; shot 2 ritmo-1; says | tail -10 | tr '\n' ' '; echo; tap Ajustar; until_back Ajustar; shot 1 ritmo-2; says | tail -10 | tr '\n' ' '; echo; tap Cerrar; sleep 2
tool Barra; shot 2 barra-1; tap Amarillo; tap Poner; until_back Poner; shot 1 barra-2; tap Cerrar; sleep 2
adb shell input swipe 800 1550 500 1550 600; sleep 3; shot 1 barra-3
KEY="$key" BASE="$files" PYTHONPATH=/tmp python3 -c 'from puerta21 import *; clips(path)'
# Somebody talking, in Spanish: the project the fillers left.
adb shell am force-stop $package; adb shell am start -W -n $package/app.concat.editor.MainActivity --es open "$files/Concat/smoke"; sleep 10
tool Zoom; shot 2 zoom-1; tap "De golpe"; tap Aplicar; until_back Aplicar; shot 1 zoom-2; says | tail -10 | tr '\n' ' '; echo; tap Cerrar; sleep 2
tool Gancho; shot 2 gancho-1; tap "Escuchar y proponer"; until_back "Escuchar y proponer" 60; shot 1 gancho-2; echo "gancho: $(says | tail -12 | tr '\n' '|')"
tap Poner; sleep 4; shot 1 gancho-3; tap Cerrar; sleep 2; adb shell input swipe 300 1550 900 1550 300; sleep 3; shot 1 gancho-4
tool Censurar; shot 2 censura-1; tap "Palabras a tapar.*"; sleep 1; adb shell input text 'pueden,afectar'; sleep 1; keys_away; tap "Tapar palabras"; until_back "Tapar palabras" 60
shot 1 censura-2; echo "censura: $(says | tail -10 | tr '\n' '|')"; tap Cerrar; sleep 2
# The beep track stays picked after Censurar: start again so the main tools are back.
adb shell am force-stop $package; adb shell am start -W -n $package/app.concat.editor.MainActivity --es open "$files/Concat/smoke"; sleep 10
tool Publicar; shot 2 publicar-1; tap "Título"; sleep 1; adb shell input text 'Mi%sprimer%svideo'; sleep 1; keys_away; shot 1 publicar-1b; tap "Hacer capítulos"; until_back "Hacer capítulos" 60
shot 1 publicar-2; echo "publicar: $(says | tail -12 | tr '\n' '|')"; tap "Copiar todo"; sleep 1; tap Cerrar; sleep 2
KEY="$key" BASE="$files" PYTHONPATH=/tmp python3 -c 'from puerta21 import *; clips(base + "/Concat/smoke")'
adb logcat -d | grep -E "concat-editor: (zoom|beats|censor|chapters)|failed|AndroidRuntime: [A-Z]+ EXCEPTION|Fatal signal" | grep -E "concat|corte|Runtime|Fatal" | tail -15
