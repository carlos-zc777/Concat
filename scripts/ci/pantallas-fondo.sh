# Backgrounds, volumes, colour and files for the chat. Sourced by
# pantallas-corte.sh, with its functions, $key, $files, $out and $package.
# An astronaut speaking to the camera (NASA, public domain), made dark and
# yellowish, fetched for the run and kept nowhere; over it, quiet and loud
# halves of sound, and music.
u='https://upload.wikimedia.org/wikipedia/commons/4/4c/NASA_Astronaut_Mark_Vande_Hei_on_setting_the_record_for_longest_single_spaceflight_for_an_American.webm'
curl -fsSL --retry 3 -A 'CorteCI/1.6 (test run)' -o /tmp/nasa.webm "$u" || echo "no person to test with"
ffmpeg -v error -y -ss 20 -t 8 -i /tmp/nasa.webm -vf "scale=-2:720,crop=406:720,eq=brightness=-0.12:saturation=0.8,colorbalance=rm=.12:bm=-.15" -r 30 -c:v libx264 -pix_fmt yuv420p -c:a aac -ar 44100 /tmp/persona.mp4
ffmpeg -v error -y -f lavfi -i mandelbrot=s=406x720:r=30 -t 3 -c:v libx264 -pix_fmt yuv420p /tmp/detras.mp4
ffmpeg -v error -y -f lavfi -i "gradients=s=1280x720:c0=orange:c1=green" -frames:v 1 /tmp/foto.jpg
ffmpeg -v error -y -f lavfi -i "sine=f=330:d=8" -af volume=0.9 -c:a aac /tmp/musica2.m4a
for f in persona.mp4 detras.mp4 musica2.m4a; do hand "/tmp/$f" "$f"; done
adb shell mkdir -p /sdcard/Pictures; adb push /tmp/foto.jpg /sdcard/Pictures/foto.jpg > /dev/null
adb shell content call --uri content://media --method scan_volume --arg external_primary > /dev/null 2>&1; sleep 2
KEY="$key" BASE="$files" OUT="$out" python3 - <<'PY'
import base64, json, os, time, urllib.request
base, out = os.environ["BASE"], os.environ["OUT"]
def raw(name, arguments):
    request = urllib.request.Request("http://127.0.0.1:47321/mcp", json.dumps({"jsonrpc": "2.0", "id": 9, "method": "tools/call", "params": {"name": name, "arguments": arguments}}).encode(), {"Content-Type": "application/json", "Authorization": "Bearer " + os.environ["KEY"]})
    with urllib.request.urlopen(request, timeout=180) as reply: result = json.load(reply).get("result", {})
    if result.get("isError"): print("fondo:", name, "error:", str(result.get("content"))[:400])
    return result
def ask(tool, /, **arguments): return raw(tool, arguments).get("structuredContent") or {}
def wait(tool, /, **arguments):
    began = time.time(); found = ask(tool, **arguments); seen = []
    while found.get("state") == "running":
        seen.append((found.get("stage"), found.get("fraction"))); found = ask(tool, path=arguments["path"], job=found["job"])
    print(f"fondo: {tool}: {time.time() - began:.1f} s", json.dumps(found)[:600], seen[:4]); return found
def see(path, at, name):
    for part in raw("preview_frame", {"path": path, "time": at}).get("content", []):
        if part.get("type") == "image": open(f"{out}/{name}.png", "wb").write(base64.b64decode(part["data"]))
try:
    path = ask("project_create", location=base + "/Concat", name="fondo", video={"width": 406, "height": 720, "rateNum": 30, "rateDen": 1}).get("path") or base + "/Concat/fondo"
    person, back, music = (ask("media_import", path=path, file=f"/data/local/tmp/corte/{name}").get("createdId") for name in ("persona.mp4", "detras.mp4", "musica2.m4a"))
    ask("clips_add_sequence", path=path, mediaIds=[person], start=0.0)
    clip = ask("timeline_read", path=path)["timeline"]["clips"][0]
    see(path, 2.0, "fondo-0")
    wait("color_auto", path=path, clipIds=[clip["id"]]); see(path, 2.0, "fondo-1-color")
    ask("clips_split", path=path, clipIds=[clip["id"]], time=4.0)
    halves = [c["id"] for c in ask("timeline_read", path=path)["timeline"]["clips"]]
    ask("clip_update", path=path, clipId=halves[1], patch={"volume": 0.2})
    lane = ask("track_add", path=path, bottom=True).get("createdId")
    ask("clip_add", path=path, mediaId=music, trackId=lane, start=0.0)
    tune = next(c["id"] for c in ask("timeline_read", path=path)["timeline"]["clips"] if c["kind"] == "audio")
    wait("volume_match", path=path, voices=halves, music=[tune])
    print("fondo: volumes:", [(c["id"], c.get("volume", 1)) for c in ask("timeline_read", path=path)["timeline"]["clips"]])
    lane = ask("track_add", path=path, bottom=True).get("createdId")
    ask("clip_add", path=path, mediaId=back, trackId=lane, start=0.0)
    wait("background_remove", path=path, clipIds=[halves[0]])
    for at in (0.5, 2.0, 2.9): see(path, at, f"fondo-2-{at}")
    see(path, 5.0, "fondo-3-sin-recorte")
    ask("project_save", path=path)
except Exception as error: print("fondo: failed:", repr(error))
PY
# By hand, on a project of its own.
KEY="$key" BASE="$files" python3 - <<'PY'
import json, os, urllib.request
def ask(tool, /, **arguments):
    request = urllib.request.Request("http://127.0.0.1:47321/mcp", json.dumps({"jsonrpc": "2.0", "id": 9, "method": "tools/call", "params": {"name": tool, "arguments": arguments}}).encode(), {"Content-Type": "application/json", "Authorization": "Bearer " + os.environ["KEY"]})
    with urllib.request.urlopen(request, timeout=180) as reply: return json.load(reply).get("result", {}).get("structuredContent") or {}
base = os.environ["BASE"]
path = ask("project_create", location=base + "/Concat", name="amano", video={"width": 406, "height": 720, "rateNum": 30, "rateDen": 1}).get("path") or base + "/Concat/amano"
ids = [ask("media_import", path=path, file=f"/data/local/tmp/corte/{name}").get("createdId") for name in ("persona.mp4", "musica2.m4a")]
ask("clips_add_sequence", path=path, mediaIds=ids[:1], start=0.0)
lane = ask("track_add", path=path, bottom=True).get("createdId"); ask("clip_add", path=path, mediaId=ids[1], trackId=lane, start=0.0)
ask("project_save", path=path); ask("project_close", path=path)
PY
adb shell am force-stop $package; adb shell am start -W -n $package/app.concat.editor.MainActivity --es open "$files/Concat/amano"; sleep 10
shot 1 mano-0; tool Audio; sleep 2; tool "Igualar volúmenes"; shot 3 mano-volumen-1; says | tr '\n' ' '; echo; tap Igualar; shot 8 mano-volumen-2; says | tr '\n' ' '; echo; tap Cerrar; sleep 2; tap Atrás; sleep 2
tool Edición; sleep 2; tool "Color automático"; shot 7 mano-color; says | grep -iE "color|bien" | head -4
tool "Quitar fondo"; shot 3 mano-fondo-1; says | tr '\n' ' '; echo
at=$(adb shell cat /sdcard/ui.xml | tr '>' '\n' | grep 'text="Quitar fondo"' | sed -E 's/.*bounds="\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]".*/\1 \2 \3 \4/' | awk 'NF==4 && $2<2100 {x=int(($1+$3)/2); y=int(($2+$4)/2)} END {print x, y}'); adb shell input tap $at
for n in 2 3 4 5 6 7 8 9; do shot 6 "mano-fondo-$n"; says | grep -E "Quitando|Descargando" || break; done; says | tr '\n' ' '; echo
shot 1 mano-fondo-listo
# Another background, out of the phone's own gallery.
tap "Poner otro fondo"; shot 8 mano-galeria; says | head -20
# Android 11's own file picker does not take adb's taps on a file: by keys.
by_keys() { adb shell dumpsys window | grep mCurrentFocus | grep -q documentsui || return 0; for _ in 1 2 3 4 5 6; do adb shell input keyevent KEYCODE_DPAD_DOWN; sleep 1; done; adb shell input keyevent KEYCODE_ENTER; sleep 4; adb shell dumpsys window | grep mCurrentFocus | grep -q documentsui && echo "the picker did not take the keys" || echo "picked with the keys"; }
photo() { adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1; adb shell cat /sdcard/ui.xml | tr '>' '\n' | grep -iE 'content-desc="(Photo|Foto|Media item|.*taken on|.*tomada)[^"]*"|text="foto\.jpg"' | head -1 | sed -E 's/.*bounds="\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]".*/\1 \2 \3 \4/' | awk 'NF==4 {y=int(($2+$4)/2); if ($4-$2<120) y-=210; print int(($1+$3)/2), y}'; }
at=$(photo); [ -z "$at" ] && { tap Imágenes; sleep 4; at=$(photo); }; echo "photo at: $at"; if [ -n "$at" ]; then adb shell input swipe $at $at 80; sleep 4; by_keys; else shot 1 galeria-sin-foto; adb shell input keyevent KEYCODE_BACK; fi; shot 10 mano-otro-fondo; says | tr '\n' ' '; echo
# A system file picker left open would stay on top of the app.
adb shell am force-stop com.google.android.documentsui
adb logcat -d | grep -E "cutout:|levels:|colour:|failed|AndroidRuntime: [A-Z]+ EXCEPTION|Fatal signal" | grep -E "concat|corte|Runtime|Fatal" | tail -20
