# Corte 2.3: a picture over a talk keeps to it once its pauses are cut,
# captions are heard over the whole cut lane, and the Space screen. Sourced
# by pantallas-corte.sh after the others, with its functions, $key, $files,
# $out, $put and $package; /tmp/mul[0-9] are the talk's sentences.
if ls /tmp/mul[0-9] > /dev/null 2>&1; then
  # The sentences with a second and a half of silence between them, over a picture that moves.
  parts=(); for f in /tmp/mul[0-9]; do parts+=(-i "$f"); done; n=${#parts[@]}; n=$((n / 2))
  chain=""; for i in $(seq 0 $((n - 1))); do chain="$chain[$i]aresample=16000,apad=pad_dur=1.5[a$i];"; done
  joined=""; for i in $(seq 0 $((n - 1))); do joined="$joined[a$i]"; done
  ffmpeg -v error -y "${parts[@]}" -f lavfi -i testsrc2=s=540x960:r=30 -filter_complex "${chain}${joined}concat=n=$n:v=0:a=1[s]" \
    -map $n:v -map "[s]" -shortest -pix_fmt yuv420p -c:v libx264 -c:a aac /tmp/seguir.mp4
  ffmpeg -v error -y -f lavfi -i "testsrc2=s=540x960" -frames:v 1 /tmp/encima.png
  hand /tmp/seguir.mp4 seguir.mp4; hand /tmp/encima.png encima.png
  cat > /tmp/puerta23.py <<'PY'
import json, os, urllib.request
base = os.environ["BASE"]; path = base + "/Concat/seguir"
def ask(tool, /, **arguments):
    request = urllib.request.Request("http://127.0.0.1:47321/mcp", json.dumps({"jsonrpc": "2.0", "id": 9, "method": "tools/call", "params": {"name": tool, "arguments": arguments}}).encode(), {"Content-Type": "application/json", "Authorization": "Bearer " + os.environ["KEY"]})
    with urllib.request.urlopen(request, timeout=180) as reply: result = json.load(reply).get("result", {})
    if result.get("isError"): print("seguir:", tool, "error:", str(result.get("content"))[:400])
    return result.get("structuredContent") or {}
def clips():
    ask("project_open", path=path)
    every = ask("timeline_read", path=path)["timeline"]["clips"]
    for clip in every: print("seguir: clip:", {k: clip.get(k) for k in ("kind", "name", "start", "end")})
    return every
PY
  # The door's key, read again from Settings if the one read before is refused.
  door() { curl -s -o /dev/null -w '%{http_code}' -H "Authorization: Bearer $key" -H 'Content-Type: application/json' -H 'Accept: application/json, text/event-stream' -d '{"jsonrpc":"2.0","id":1,"method":"ping"}' http://127.0.0.1:47321/mcp; }
  if [ "$(door)" != 200 ]; then
    echo "agent door before seguir: $(door)"
    adb shell am force-stop $package; adb shell am start -W -n $package/app.concat.editor.MainActivity > /dev/null; sleep 8; no_guide
    for _ in 1 2 3 4 5; do tap Ajustes; sleep 4; [ -z "$(spot Bienvenido)" ] && break; done
    for _ in 1 2 3 4 5 6; do adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1; again=$(adb shell cat /sdcard/ui.xml | grep -oE 'text="[0-9a-f]{48}"' | head -1 | cut -d'"' -f2); [ -n "$again" ] && break; adb shell input swipe 540 1800 540 1100 400; sleep 1; done
    [ -n "$again" ] && { [ "$again" = "$key" ] && echo "agent key: the same" || echo "agent key: changed"; key=$again; }
    adb forward tcp:47321 tcp:47321 > /dev/null; sleep 2; echo "agent door again: $(door)"
  fi
  KEY="$key" BASE="$files" PYTHONPATH=/tmp python3 - <<'PY'
from puerta23 import *
try:
    ask("project_create", location=base + "/Concat", name="seguir", video={"width": 540, "height": 960, "rateNum": 30, "rateDen": 1})
    talk = ask("media_import", path=path, file="/data/local/tmp/corte/seguir.mp4").get("createdId")
    ask("clips_add_sequence", path=path, mediaIds=[talk], start=0.0)
    length = max(clip["end"] for clip in ask("timeline_read", path=path)["timeline"]["clips"])
    picture = ask("media_import", path=path, file="/data/local/tmp/corte/encima.png").get("createdId")
    lane = ask("track_add", path=path).get("createdId")
    over = ask("clip_add", path=path, mediaId=picture, trackId=lane, start=0.0).get("createdId")
    ask("clip_trim", path=path, clipId=over, edge="end", delta=length - 5.0)
    print("seguir: before, talk and picture last", length)
    clips(); ask("project_save", path=path); ask("project_close", path=path)
except Exception as error: print("seguir: failed:", repr(error))
PY
  adb shell am force-stop $package; adb shell am start -W -n $package/app.concat.editor.MainActivity --es open "$files/Concat/seguir"; sleep 10
  tool Silencios; for _ in $(seq 1 30); do [ -n "$(spot 'Quitar [0-9]+')" ] && break; sleep 3; done; shot 1 seguir-silencios
  tap "Quitar [0-9]+"; sleep 5; shot 1 seguir-cortado; tap Cerrar; sleep 2
  KEY="$key" BASE="$files" PYTHONPATH=/tmp python3 - <<'PY'
from puerta23 import *
try:
    every = clips()
    talk = max(c["end"] for c in every if c["kind"] == "video"); pieces = sum(1 for c in every if c["kind"] == "video")
    picture = [c["end"] for c in every if c["kind"] == "image"]
    print("seguir: after the cut, the talk ends at", talk, "in", pieces, "pieces; the picture at", picture, "follows:", bool(picture) and abs(picture[0] - talk) < 0.1)
except Exception as error: print("seguir: failed:", repr(error))
PY
  # Captions over the cut talk: one choice for its lane, heard whole. A clip
  # left picked shows its own tools: back to the editor's first.
  [ -n "$(spot Dividir)" ] && tap Atrás; sleep 1
  tool Subtítulos; sleep 3; shot 1 seguir-subtitulos; echo "seguir: $(says | grep -E 'partes|pista' | head -3 | tr '\n' '|')"
  for _ in 1 2 3 4 5 6; do [ -n "$(spot Transcribir)" ] && break; adb shell input swipe 900 2000 900 1450 300; sleep 1; done
  tap Transcribir; for _ in $(seq 1 60); do [ -n "$(spot Colocar)" ] && break; sleep 3; done; shot 1 seguir-lineas
  echo "seguir: lines: $(says | grep -E 'líneas|línea' | head -1)"; tap Colocar; sleep 4; shot 1 seguir-colocados
  KEY="$key" BASE="$files" PYTHONPATH=/tmp python3 - <<'PY'
from puerta23 import *
try:
    every = clips()
    talk = max(c["end"] for c in every if c["kind"] == "video")
    captions = [c for c in every if c["kind"] == "text"]
    print("seguir: captions", len(captions), "the last ends at", max((c["end"] for c in captions), default=None), "the talk at", talk)
except Exception as error: print("seguir: failed:", repr(error))
PY
  adb logcat -d | grep -E "concat-editor: captions:|AndroidRuntime: [A-Z]+ EXCEPTION|Fatal signal" | tail -5
fi
# Space, in Settings: what Corte takes, and cleaning what is left over.
adb shell am force-stop $package; adb shell am start -W -n $package/app.concat.editor.MainActivity; sleep 8; no_guide
for _ in 1 2 3; do tap Ajustes; sleep 4; [ -n "$(spot Espacio)" ] && break; done
for _ in $(seq 1 15); do [ -n "$(spot 'Limpiar lo que sobra.*|No hay nada que limpiar')" ] && break; sleep 3; done
shot 1 espacio; echo "espacio: $(says | sed -n '/Espacio/,/Solo se borra/p' | tr '\n' '|')"
tap 'Limpiar lo que sobra.*'; sleep 8; shot 1 espacio-limpio; echo "espacio after: $(says | grep -E 'Listo|liberaron|Corte ocupa|nada que limpiar' | tr '\n' '|')"
adb logcat -d | grep -E "corte-space|AndroidRuntime: [A-Z]+ EXCEPTION" | tail -5
