# A frame that follows the person, Shorts, covers, a clean voice and a clean
# video in one tap. Sourced by pantallas-corte.sh, with its functions, $key,
# $files, $out and $package. The astronaut of pantallas-fondo.sh (NASA, public
# domain), wide, walking from side to side of the picture because the picture
# is slid, with noise put under his voice.
[ -s /tmp/nasa.webm ] || curl -fsSL --retry 3 -A 'CorteCI/1.8 (test run)' -o /tmp/nasa.webm 'https://upload.wikimedia.org/wikipedia/commons/4/4c/NASA_Astronaut_Mark_Vande_Hei_on_setting_the_record_for_longest_single_spaceflight_for_an_American.webm' || echo "no person to test with"
ffmpeg -v error -y -ss 20 -t 20 -i /tmp/nasa.webm -f lavfi -i "anoisesrc=color=pink:amplitude=0.06:r=44100" -filter_complex \
  "[0:v]scale=1600:900,crop=1280:720:x='160+160*sin(t*0.5)':y=90,setsar=1[v];[0:a]aresample=44100,apad=pad_dur=2,volume=enable='between(t,8,9.6)':volume=0[a];[a][1:a]amix=inputs=2:duration=first:normalize=0[s]" \
  -map "[v]" -map "[s]" -t 20 -r 30 -c:v libx264 -preset veryfast -pix_fmt yuv420p -c:a aac -ar 44100 -ac 1 /tmp/ancho.mp4
hand /tmp/ancho.mp4 ancho.mp4
cat > /tmp/puerta18.py <<'PY'
import base64, json, os, time, urllib.request
base = os.environ["BASE"]; path = base + "/Concat/auto"; out = os.environ.get("OUT", "/tmp")
def raw(tool, arguments):
    request = urllib.request.Request("http://127.0.0.1:47321/mcp", json.dumps({"jsonrpc": "2.0", "id": 9, "method": "tools/call", "params": {"name": tool, "arguments": arguments}}).encode(), {"Content-Type": "application/json", "Authorization": "Bearer " + os.environ["KEY"]})
    with urllib.request.urlopen(request, timeout=180) as reply: result = json.load(reply).get("result", {})
    if result.get("isError"): print("auto:", tool, "error:", str(result.get("content"))[:400])
    return result
def ask(tool, /, **arguments): return raw(tool, arguments).get("structuredContent") or {}
def wait(tool, /, **arguments):
    began = time.time(); found = ask(tool, **arguments); seen = []
    while found.get("state") == "running":
        seen.append((found.get("stage"), found.get("fraction"))); found = ask(tool, path=arguments["path"], job=found["job"])
    print(f"auto: {tool}: {time.time() - began:.1f} s", json.dumps(found, ensure_ascii=False)[:700], seen[:4]); return found
def see(where, at, name):
    for part in raw("preview_frame", {"path": where, "time": at}).get("content", []):
        if part.get("type") == "image": open(f"{out}/{name}.png", "wb").write(base64.b64decode(part["data"]))
PY
KEY="$key" BASE="$files" OUT="$out" PYTHONPATH=/tmp python3 - <<'PY'
from puerta18 import *
try:
    ask("project_create", location=base + "/Concat", name="auto", video={"width": 1280, "height": 720, "rateNum": 30, "rateDen": 1})
    media = ask("media_import", path=path, file="/data/local/tmp/corte/ancho.mp4").get("createdId")
    ask("clips_add_sequence", path=path, mediaIds=[media], start=0.0)
    clip = ask("timeline_read", path=path)["timeline"]["clips"][0]
    for at in (3.0, 9.0): see(path, at, f"auto-0-{at}")
    ask("project_save", path=path)
    covers = wait("covers_find", path=path, count=4)
    wait("voice_clean", path=path, clipIds=[clip["id"]])
    # Heard first, so the Short is cut on whole sentences; then once more from the middle of words.
    heard = ask("speech_hear", path=path, language="en")
    while heard.get("state") == "running": heard = ask("speech_hear", path=path, job=heard["job"])
    print("auto: heard:", " ".join(word[2] for word in heard.get("words", [])), [w[:2] for w in heard.get("words", [])][:40])
    made = wait("short_make", path=path, name="El récord", start=4.0, end=14.0).get("project")
    if made:
        view = ask("project_open", path=made); view = ask("timeline_read", path=made)
        print("auto: short:", made, json.dumps(view.get("project"))[:200]); [print("auto: short clip:", json.dumps(c)[:500]) for c in view["timeline"]["clips"]]
        for at in (0.5, 3.0, 6.0, 9.0): see(made, at, f"auto-short-{at}")
        ask("project_close", path=made, save=True)
    ask("project_save", path=path); ask("project_close", path=path)
except Exception as error: print("auto: failed:", repr(error))
PY
# What the cleaning left where nobody speaks, beside what was there.
parts=$(adb shell "ls -d $files/Concat/auto/cache/voice/*" 2>/dev/null | tr -d '\r' | head -1); echo "auto: parts: $parts"
[ -n "$parts" ] && adb pull "$parts/voice.wav" /tmp/limpia.wav > /dev/null 2>&1
quiet() { ffmpeg -hide_banner -ss 8.3 -t 1 -i "$1" -af astats=metadata=0 -f null - 2>&1 | grep -m1 'RMS level dB' | sed 's/.*dB: //'; }
[ -s /tmp/limpia.wav ] && echo "auto: noise in the silence: before $(quiet /tmp/ancho.mp4) dB, after $(quiet /tmp/limpia.wav) dB"
# By hand. The bar has grown: more of it to run through.
tool() {
  for _ in 1 2 3 4 5 6 7 8; do [ -n "$(spot "$1")" ] && { tap "$1"; return; }; adb shell input swipe 950 2226 350 2226 400; sleep 1; done
  for _ in 1 2 3 4 5 6 7 8; do adb shell input swipe 250 2226 950 2226 200; done; sleep 1; tap "$1"
}
adb shell am force-stop $package; adb shell am start -W -n $package/app.concat.editor.MainActivity --es open "$files/Concat/auto"; sleep 10
shot 1 auto-mano-0; tool Limpieza; shot 2 auto-limpieza-1; says | tr '\n' ' '; echo; tap Limpiar
for _ in $(seq 1 30); do sleep 3; [ -n "$(spot Limpiar)" ] && break; done; shot 1 auto-limpieza-2; echo "auto: after cleaning:"; says | head -40 | tr '\n' ' '; echo; tap Cerrar; sleep 2
tool Aspecto; shot 2 auto-forma-1; says | tail -18 | tr '\n' ' '; echo; tap "9:16"; sleep 4; tap "Llenar y seguir a la persona"
for _ in $(seq 1 40); do sleep 3; [ -n "$(spot 'Llenar y seguir a la persona')" ] && break; done; shot 2 auto-forma-2; tap Cerrar; sleep 2
at() { adb shell input swipe 800 1550 "$1" 1550 600; sleep 3; }
at 300; shot 1 auto-forma-3
tool "Sacar Short"; shot 2 auto-sacar-1; says | tail -14 | tr '\n' ' '; echo; tap "Empieza: .*"; sleep 1; tap Cerrar; sleep 1; at 200; at 200; tool "Sacar Short"; sleep 1; tap "Termina: .*"; sleep 1; shot 1 auto-sacar-2; tap "Crear Short"
for _ in $(seq 1 40); do sleep 3; [ -n "$(spot 'Crear Short')" ] && break; done; shot 1 auto-sacar-3; tap Cerrar; sleep 2
# The cover's square is drawn in the timeline, left of its start: a place, not a text.
for _ in 1 2 3 4; do adb shell input swipe 250 1550 900 1550 300; sleep 1; done; sleep 2
adb shell input tap 436 1805; shot 3 auto-portada-1; tap "Buscar los mejores momentos"
for _ in $(seq 1 30); do sleep 3; [ -n "$(spot 'Toca uno para usarlo:')" ] && break; done; shot 2 auto-portada-2; says | tail -14 | tr '\n' ' '; echo
tap "Portada en .*"; sleep 4; adb shell input swipe 540 2000 540 1500 500; sleep 2; shot 1 auto-portada-baja; tap "Título de la portada"; sleep 1; adb shell input text 'Un%sano%sen%sel%sespacio'; sleep 1; keys_away; [ -z "$(spot Poner)" ] && adb shell input swipe 540 2000 540 1500 500; sleep 1; tap Poner; shot 7 auto-portada-3; [ -z "$(spot 'Guardar la portada en la galería')" ] && adb shell input swipe 540 2000 540 1500 500; sleep 1; tap "Guardar la portada en la galería"; shot 5 auto-portada-4; tap Cerrar; sleep 2
adb shell "ls -la /sdcard/Pictures/Corte" 2>&1 | tail -3; p=$(adb shell "ls /sdcard/Pictures/Corte/*.png" 2>/dev/null | tr -d '\r' | head -1); [ -n "$p" ] && adb pull "$p" "$out/auto-portada-galeria.png" > /dev/null
adb logcat -d | grep -E "concat-editor: (follow|short|covers|cover|clean|levels|colour)|failed|AndroidRuntime: [A-Z]+ EXCEPTION|Fatal signal" | grep -E "concat|corte|Runtime|Fatal" | tail -25
adb shell am force-stop $package; adb shell am start -W -n $package/app.concat.editor.MainActivity; shot 8 auto-proyectos; says | head -30 | tr '\n' ' '; echo
