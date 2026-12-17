# A video begun from a script, and a line said in the time another leaves.
# Sourced by pantallas-corte.sh, with its functions, $key, $files, $out and $package.
adb shell am force-stop $package
adb shell am start -W -n $package/app.concat.editor.MainActivity; sleep 8; type no_guide > /dev/null 2>&1 && no_guide
for _ in 1 2 3; do [ -n "$(spot 'Video desde un guion')" ] && break; adb shell input swipe 540 1500 540 1000 400; sleep 1; done
shot 1 guion-inicio; tap "Video desde un guion"; shot 3 guion-1; says | tail -14 | tr '\n' ' '; echo
tap "Escribe o pega aquí.*"; sleep 2; adb shell input text 'Las%shormigas%scultivan%shongos%sdesde%shace%smillones%sde%sanos.%sLos%salimentan%scon%shojas%sfrescas,%sy%slos%sdefienden%sde%sotras%splagas.%sSon%sgranjeras.'; sleep 1; keys_away
shot 1 guion-2; for _ in 1 2 3; do [ -n "$(spot Crear)" ] && break; adb shell input swipe 540 1700 540 900 400; sleep 1; done; tap Crear; shot 4 guion-3
for _ in $(seq 1 30); do sleep 3; [ -n "$(spot Exportar)" ] && break; done; shot 6 guion-4; says | tr '\n' ' '; echo; at() { adb shell input swipe 800 1550 "$1" 1550 600; sleep 3; }
at 500; shot 1 guion-5; tool "Imágenes de apoyo"; shot 3 guion-6; says | tail -12 | tr '\n' ' '; echo; tap Cerrar; sleep 1
adb logcat -d | grep -E "concat-editor: script|AndroidRuntime: [A-Z]+ EXCEPTION|Fatal signal" | tail -5
adb shell input keyevent KEYCODE_BACK; sleep 5
KEY="$key" BASE="$files" python3 - <<'PY'
import json, os, urllib.request
def ask(tool, /, **arguments):
    request = urllib.request.Request("http://127.0.0.1:47321/mcp", json.dumps({"jsonrpc": "2.0", "id": 9, "method": "tools/call", "params": {"name": tool, "arguments": arguments}}).encode(), {"Content-Type": "application/json", "Authorization": "Bearer " + os.environ["KEY"]})
    with urllib.request.urlopen(request, timeout=180) as reply: result = json.load(reply).get("result", {})
    if result.get("isError"): print("guion:", tool, "error:", str(result.get("content"))[:400])
    return result.get("structuredContent") or {}
try:
    ask("project_create", location=os.environ["BASE"] + "/Concat", name="doblaje", video={"width": 406, "height": 720, "rateNum": 30, "rateDen": 1})
    path = os.environ["BASE"] + "/Concat/doblaje"
    said = ask("speech_say", path=path, text="Esta frase tiene que caber en menos tiempo del que dura.", voice="phone", start=1.0)
    print("guion: said:", said)
    print("guion: fitted:", ask("speech_say", path=path, text="Esta frase tiene que caber en menos tiempo del que dura.", voice="phone", start=6.0, trackId=said.get("track"), fit=round(said.get("duration", 3) * 0.85, 2)))
    print("guion: too long:", ask("speech_say", path=path, text="Esta frase tiene que caber en menos tiempo del que dura.", voice="phone", start=12.0, trackId=said.get("track"), fit=round(said.get("duration", 3) * 0.5, 2)))
    for clip in ask("timeline_read", path=path)["timeline"]["clips"]: print("guion: clip:", {k: clip.get(k) for k in ("kind", "start", "end", "speed")})
    ask("project_close", path=path, save=True)
except Exception as error: print("guion: failed:", repr(error))
PY
