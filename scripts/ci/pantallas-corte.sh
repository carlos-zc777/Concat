#!/usr/bin/env bash
# Screenshots of Corte with a project in it, for a person to look at: the
# editor, a clip selected, home and settings. Runs after smoke-android.sh
# --export, which leaves the project "smoke". Never fails the run.
set -uo pipefail
out=${1:?}; package=app.corte.editor; files=/sdcard/Android/data/$package/files
mkdir -p "$out"
shot() { sleep "$1"; adb exec-out screencap -p > "$out/$2.png" || true; }
# The middle of the first thing on screen whose text or description is $1.
spot() {
  adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS > /dev/null 2>&1
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
  adb shell cat /sdcard/ui.xml | tr '>' '\n' | grep -E "(text|content-desc)=\"$1\"" | head -1 \
    | sed -E 's/.*bounds="\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]".*/\1 \2 \3 \4/' | awk 'NF==4 {print int(($1+$3)/2), int(($2+$4)/2)}'
}
# Taps it.
tap() { local at; at=$(spot "$1"); if [ -n "$at" ]; then adb shell input tap $at; else echo "not on screen: $1"; fi; }
# A tool of the editor's bar, which runs past the screen's edge.
tool() {
  for _ in 1 2 3 4 5 6 7 8 9; do [ -n "$(spot "$1")" ] && { tap "$1"; return; }; adb shell input swipe 950 2226 250 2226 300; sleep 1; done
  for _ in 1 2 3 4 5 6 7 8 9; do adb shell input swipe 250 2226 950 2226 200; done; sleep 1; tap "$1"
}
# The keyboard away, when there is one.
keys_away() { adb shell dumpsys input_method | grep -q 'mInputShown=true' && { adb shell input keyevent KEYCODE_BACK; sleep 2; }; }
# Holds a finger on it.
hold() { local at; at=$(spot "$1"); if [ -n "$at" ]; then adb shell input swipe $at $at 900; else echo "not on screen: $1"; fi; }
# The guide that opens by itself on the home screen, left.
no_guide() { sleep 4; [ -n "$(spot '(Saltar|Skip)')" ] && { shot 1 guia-primera; tap '(Saltar|Skip)'; sleep 2; }; }
# Everything written on screen, a line each.
says() { adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1; adb shell cat /sdcard/ui.xml | tr '\n' ' ' | grep -oE '(text|content-desc)="[^"]+"' | cut -d'"' -f2 | sed 's/&#10;/\n/g' | grep -vE '^ *$'; }
# Whether Android's file picker, another app, is what is on screen.
picking() { adb shell dumpsys window | grep mCurrentFocus | grep -q documentsui; }
# Chooses the photo at $1 $2. Android 11's own picker does not take adb's taps
# on a file: by keys there, and closed if it stays, or it covers Corte for the
# rest of the run.
choose() {
  local downs; adb shell input tap "$1" "$2"; sleep 3; picking || { echo "picked: by a tap"; return; }
  adb shell input swipe "$1" "$2" "$1" "$2" 80; sleep 3; picking || { echo "picked: by a press"; return; }
  for downs in 6 3 2; do
    for _ in $(seq 1 $downs); do adb shell input keyevent KEYCODE_DPAD_DOWN; sleep 1; done
    adb shell input keyevent KEYCODE_ENTER; sleep 4; picking || { echo "picked: by keys, $downs down"; return; }
  done
  echo "picked: nothing"; close_picker
}
close_picker() { local each_app; for each_app in com.google.android.documentsui com.android.documentsui; do adb shell am force-stop $each_app; done; }
# The emulator's own apps stall now and then, and their dialog covers ours.
adb shell settings put global hide_error_dialogs 1
api=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
# Before Android 13 an app's language is the phone's: the whole phone in Spanish.
if [ "$api" -lt 33 ]; then
  adb root > /dev/null; sleep 5; adb wait-for-device
  adb shell "setprop persist.sys.locale es-US; setprop sys.boot_completed 0; stop; sleep 3; start"
  for _ in $(seq 1 60); do [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ] && break; sleep 5; done
  # Not root any more: a file it pushes is one the app may not open.
  adb unroot > /dev/null; sleep 5; adb wait-for-device
  sleep 15; adb shell settings put global hide_error_dialogs 1; adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard
fi
# A clip of somebody talking with pauses of 1, 1.5 and 2 seconds, in place of
# the silent one, so the Silences tool has something to find.
if { sudo apt-get update -q && sudo apt-get install -y -q espeak-ng ffmpeg; } > /tmp/apt.log 2>&1; then
  n=0
  for line in "Hola, bienvenidos a un nuevo video del canal." "Hoy vamos a hablar de las hormigas y de sus cultivos." "Espero que les guste, nos vemos en el próximo."; do
    n=$((n + 1)); espeak-ng -v es-419 -s 150 -w "/tmp/voz$n.wav" "$line"
  done
  ffmpeg -v error -y -i /tmp/voz1.wav -i /tmp/voz2.wav -i /tmp/voz3.wav -f lavfi -i testsrc2=s=540x960:r=30 -filter_complex \
    "[0]aresample=44100,adelay=1000,apad=pad_dur=1.5[a];[1]aresample=44100,apad=pad_dur=2[b];[2]aresample=44100[c];[a][b][c]concat=n=3:v=0:a=1[s]" \
    -map 3:v -map "[s]" -shortest -pix_fmt yuv420p -c:v libx264 -c:a aac /tmp/voz.mp4
  ffmpeg -hide_banner -i /tmp/voz.mp4 -af silencedetect=noise=-40dB:d=0.4 -f null - 2>&1 | grep -E "Duration|silence_"
  scripts/ci/smoke-android.sh --out "$out/voz" --no-install --export /tmp/voz.mp4 apk/Corte-*.apk > /dev/null || echo "the talking clip did not export"
else
  echo "no voice to test with:"; tail -5 /tmp/apt.log
fi
adb shell am force-stop $package
adb shell cmd locale set-app-locales $package --locales es > /dev/null 2>&1
adb shell am start -W -n $package/app.concat.editor.MainActivity --es open "$files/Concat/smoke"
shot 12 editor
tap Silencios; shot 12 silencios
adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
adb shell cat /sdcard/ui.xml | grep -oE 'text="[^"]+"' | tr '\n' ' '; echo
tap "Quitar [0-9]+"; shot 6 silencios-quitados
adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
adb shell cat /sdcard/ui.xml | grep -oE 'text="[^"]+"' | tr '\n' ' '; echo
adb logcat -d | grep -E "pauses:|AndroidRuntime: [A-Z]+ EXCEPTION" | tail -20
adb shell input keyevent KEYCODE_HOME; sleep 3
# Real talk with "eh" and "este" in it (Tele con Ciencia, UNAM, CC BY-SA 4.0),
# fetched for the run and kept nowhere, for the Fillers tool.
python3 - <<'PY'
import json, time, urllib.request
want = ["este libro eh cuando lo publicaron", "que luego eh pueden afectar", "bien es un s", "pues platiquenos que este este"]
got = {}
for q in ("eh", "este%20platiquenos"):
    u = f"https://datasets-server.huggingface.co/search?dataset=ciempiess/tele_con_ciencia&config=tele_con_ciencia&split=train&query={q}&length=65"
    for _ in range(10):
        try:
            d = json.load(urllib.request.urlopen(u, timeout=60))
            if d.get("rows"): break
        except Exception as e: print("again:", e)
        time.sleep(10)
    else: continue
    for r in d["rows"]:
        for i, w in enumerate(want):
            t = r["row"]["normalized_text"]
            if t.startswith(w) and i not in got:
                got[i] = t; open(f"/tmp/mul{i}", "wb").write(urllib.request.urlopen(r["row"]["audio"][0]["src"], timeout=60).read())
print("said:", [got[i] for i in sorted(got)])
PY
n=$(ls /tmp/mul[0-9] 2>/dev/null | wc -l)
if [ "$n" -gt 0 ]; then
  # The first words said twice, for the Repeats tool: a false start, then the take.
  ffmpeg -v error -y -i /tmp/mul0 -t 2.2 -c:a pcm_s16le -f wav /tmp/false.wav && ffmpeg -v error -y -i /tmp/false.wav -i /tmp/mul0 -filter_complex "[0]aresample=16000[a];[1]aresample=16000[b];[a][b]concat=n=2:v=0:a=1" -f wav /tmp/twice.wav && mv /tmp/twice.wav /tmp/mul0
  ffmpeg -v error -y $(for f in /tmp/mul[0-9]; do echo "-i $f"; done) -f lavfi -i testsrc2=s=540x960:r=30 -filter_complex \
    "concat=n=$n:v=0:a=1[s]" -map $n:v -map "[s]" -shortest -pix_fmt yuv420p -c:v libx264 -c:a aac /tmp/mul.mp4
  scripts/ci/smoke-android.sh --out "$out/mul" --no-install --export /tmp/mul.mp4 apk/Corte-*.apk > /dev/null || echo "the filler clip did not export"
  adb shell am force-stop $package
  adb shell am start -W -n $package/app.concat.editor.MainActivity --es open "$files/Concat/smoke"
  sleep 10
  words() { adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1; adb shell cat /sdcard/ui.xml | grep -oE 'text="[^"]+"' | tr '\n' ' '; echo; }
  tap Muletillas; shot 4 muletillas-1
  tap Descargar
  for _ in $(seq 1 40); do sleep 5; words | grep -q '%' || break; done
  shot 2 muletillas-2; tap "Buscar muletillas"; shot 3 muletillas-3
  for _ in $(seq 1 50); do sleep 5; words | grep -q 'Escuchando' || break; done
  shot 1 muletillas-4; words
  tap Cerrar; sleep 2; tool Repeticiones; shot 3 repeticiones-1; words; tap Cerrar; sleep 2; tool Muletillas; sleep 3
  tap "Desactivar todos los .*"; shot 2 muletillas-5
  tap "Quitar [0-9]+"; shot 6 muletillas-6; words
  # By the text: two words tapped away, then a whole stretch between two.
  tool "Por texto"; shot 3 texto-1
  tap "Escribir lo que se dice"; shot 3 texto-2
  for _ in $(seq 1 50); do sleep 5; words | grep -q 'Escuchando' || break; done
  shot 1 texto-3; words
  tap "Buscar algo que se dice"; sleep 2; adb shell input text libro; sleep 1; adb shell input keyevent KEYCODE_ENTER; shot 2 texto-buscar; words
  tap Cerrar; sleep 2; tool "Por texto"; sleep 3
  tap "[Ll]ibro[,.]?"; hold "¿?[Cc]u[aá]ndo"; shot 2 texto-4
  tap "Quitar [0-9]+"; shot 6 texto-5; words
  # A sentence said twice: undone back to where both takes are, then the first cut.
  for _ in 1 2 3; do tap Deshacer; sleep 2; done
  tool Repeticiones; sleep 2; tap "Buscar repeticiones"; shot 8 repeticiones-2; words
  tap "Quitar [0-9]+"; shot 6 repeticiones-3; words
  # One sound pointed at with the playhead, at the very start.
  tool "Quitar aquí"; shot 6 quitar-aqui; words
  # Silences again, on a lane in pieces: every one of them heard.
  tool Silencios; shot 15 silencios-pista; words
  adb logcat -d | grep -E "fillers:|pauses:|corte-editor|AndroidRuntime: [A-Z]+ EXCEPTION|Fatal signal" | tail -20
  adb shell input keyevent KEYCODE_HOME; sleep 3
fi
# The door for AI agents: on in Settings, open again after a restart, and
# an agent (this script, over MCP's HTTP transport) adds a title to the
# project on screen.
adb shell am force-stop $package
adb shell am start -W -n $package/app.concat.editor.MainActivity; sleep 8; no_guide
for _ in 1 2 3 4 5; do tap Ajustes; sleep 4; [ -n "$(spot Exportar)" ] || [ -z "$(spot Bienvenido)" ] && break; sleep 4; done
for _ in 1 2 3 4; do [ -n "$(spot 'Dejar que un agente de IA edite')" ] && break; adb shell input swipe 540 1800 540 700 400; sleep 1; done
tap 'Dejar que un agente de IA edite'; sleep 3
for _ in 1 2; do adb shell input swipe 540 1800 540 1100 400; done
shot 2 agente-ajustes
adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
key=$(adb shell cat /sdcard/ui.xml | grep -oE 'text="[0-9a-f]{48}"' | head -1 | cut -d'"' -f2)
echo "agent key seen: ${key:+yes}"
adb shell am force-stop $package
adb shell am start -W -n $package/app.concat.editor.MainActivity --es open "$files/Concat/smoke"
sleep 10
adb forward tcp:47321 tcp:47321
put=/data/local/tmp/corte; adb shell "mkdir -p $put; chmod 755 $put"
hand() { adb push "$1" "$put/$2" > /dev/null && adb shell chmod 644 "$put/$2"; }
ffmpeg -v error -y -f lavfi -i "sine=f=220:d=40" -f lavfi -i "sine=f=330:d=40" -filter_complex amix=inputs=2 -c:a aac /tmp/musica.m4a && hand /tmp/musica.m4a musica.m4a
ffmpeg -v error -y -f lavfi -i testsrc2=s=540x960:r=30:d=2 -f lavfi -i mandelbrot=s=540x960:r=30 -f lavfi -i smptebars=s=540x960:r=30:d=2 -f lavfi -i "sine=f=300:d=7" -filter_complex \
  "[0]setsar=1,format=yuv420p[a];[1]trim=duration=3,setpts=PTS-STARTPTS,setsar=1,format=yuv420p[b];[2]setsar=1,format=yuv420p[c];[a][b][c]concat=n=3:v=1:a=0[v]" -map "[v]" -map 3:a -t 7 -c:v libx264 -c:a aac /tmp/tomas.mp4 && hand /tmp/tomas.mp4 tomas.mp4
[ -f /tmp/voz.mp4 ] && hand /tmp/voz.mp4 voz.mp4
KEY="$key" PROJECT="$files/Concat/smoke" python3 - <<'PY'
import json, os, time, urllib.request
key, project = os.environ["KEY"], os.environ["PROJECT"]
def post(message, token=key):
    request = urllib.request.Request("http://127.0.0.1:47321/mcp", json.dumps(message).encode(), {"Content-Type": "application/json", "Accept": "application/json, text/event-stream", "Authorization": f"Bearer {token}"})
    try:
        with urllib.request.urlopen(request, timeout=120) as reply:
            body = reply.read().decode()
            return reply.status, json.loads(body) if body else None
    except urllib.error.HTTPError as error:
        return error.code, None
print("agent wrong key:", post({"jsonrpc": "2.0", "id": 0, "method": "ping"}, "x" * 48)[0])
status, hello = post({"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {"protocolVersion": "2025-06-18", "capabilities": {}, "clientInfo": {"name": "prueba", "version": "1"}}})
print("agent initialize:", status, (hello or {}).get("result", {}).get("serverInfo"))
post({"jsonrpc": "2.0", "method": "notifications/initialized"})
status, tools = post({"jsonrpc": "2.0", "id": 2, "method": "tools/list"})
print("agent tools:", status, len((tools or {}).get("result", {}).get("tools", [])))
def call(id, name, arguments):
    status, reply = post({"jsonrpc": "2.0", "id": id, "method": "tools/call", "params": {"name": name, "arguments": arguments}})
    result = (reply or {}).get("result", {})
    text = " ".join(part.get("text", "") for part in result.get("content", []))[:300]
    print(f"agent {name}:", status, "error" if result.get("isError") else "ok", text)
call(3, "project_open", {"path": project})
heard = {}
for turn in range(12):
    status, reply = post({"jsonrpc": "2.0", "id": 20 + turn, "method": "tools/call", "params": {"name": "speech_hear", "arguments": {"path": project, **({"job": heard["job"]} if heard.get("job") else {"language": "es"})}}})
    result = (reply or {}).get("result", {})
    heard = result.get("structuredContent") or {}
    if result.get("isError") or heard.get("state") != "running": break
words = heard.get("words", [])
print("agent speech_hear:", status, "error" if result.get("isError") else heard.get("state"), len(words), "words", words[:6], str(heard.get("error", ""))[:200])
if words:
    cues = [{"start": some[0][0], "end": some[-1][1], "text": " ".join(word[2] for word in some)} for some in (words[at:at + 4] for at in range(0, len(words), 4))]
    call(40, "captions_add", {"path": project, "captions": cues})
call(4, "title_add", {"path": project, "start": 0.0, "duration": 6.0, "above": True, "style": {"content": "Hola desde Claude", "fontSize": 0.08, "color": "#ffd400"}})
# Silences, in a project of its own with pauses of 1, 1.5 and 2 seconds:
# found, cut in one step, gone when looked for again, and back after an undo.
def told(id, name, arguments):
    result = (post({"jsonrpc": "2.0", "id": id, "method": "tools/call", "params": {"name": name, "arguments": arguments}})[1] or {}).get("result", {})
    if result.get("isError"): print(f"agent {name}: error", str(result.get("content"))[:300])
    return result.get("structuredContent") or {}
try:
    base = project.rsplit("/Concat/", 1)[0]
    made = told(60, "project_create", {"location": base + "/Concat", "name": "silencios"})
    quiet = made.get("path") or base + "/Concat/silencios"
    print("quiet project:", str(made)[:200])
    media = told(61, "media_import", {"path": quiet, "file": "/data/local/tmp/corte/voz.mp4"}).get("createdId")
    told(62, "clips_add_sequence", {"path": quiet, "mediaIds": [media], "start": 0.0})
    def silences():
        found = {}
        for turn in range(12):
            found = told(63, "pauses_find", {"path": quiet, **({"job": found["job"]} if found.get("job") else {"longerThan": 0.5})})
            if found.get("state") != "running": break
        return found
    def lane(): return told(64, "timeline_read", {"path": quiet}).get("timeline") or {}
    found, before = silences(), lane()
    print("agent pauses_find:", found)
    track = next(clip["track"] for clip in before["clips"] if clip["kind"] in ("video", "audio"))
    told(65, "lane_cut", {"path": quiet, "trackId": track, "ranges": found["pauses"]})
    after = lane()
    print("agent lane_cut:", before["duration"], "->", after["duration"], [(clip["start"], clip["end"], clip.get("sourceStart")) for clip in after["clips"]])
    print("agent pauses left:", silences().get("pauses"))
    told(66, "edit_undo", {"path": quiet}); print("agent undo:", lane().get("duration"), len(lane().get("clips", [])), "clips")
    told(67, "project_close", {"path": quiet})
except Exception as error: print("agent silences: failed:", repr(error))
# The edit measured: the same three shots twice (cuts at 2 and 5 of 7
# seconds), the second time four times quieter, a title past the edge, a
# gap and a file never used.
try:
    made = told(70, "project_create", {"location": base + "/Concat", "name": "medido", "video": {"width": 540, "height": 960, "rateNum": 30, "rateDen": 1}})
    edit = made.get("path") or base + "/Concat/medido"
    shots = told(71, "media_import", {"path": edit, "file": "/data/local/tmp/corte/tomas.mp4"}).get("createdId")
    told(72, "media_import", {"path": edit, "file": "/data/local/tmp/corte/musica.m4a"})
    told(73, "clips_add_sequence", {"path": edit, "mediaIds": [shots, shots], "start": 0.0})
    clips = (told(74, "timeline_read", {"path": edit}).get("timeline") or {})["clips"]
    told(75, "clip_update", {"path": edit, "clipId": clips[1]["id"], "patch": {"volume": 0.25}})
    told(76, "clips_move", {"path": edit, "moves": [{"clipId": clips[1]["id"], "start": 8.0, "trackId": clips[1]["track"]}]})
    title = told(77, "title_add", {"path": edit, "start": 1.0, "duration": 2.0, "above": True, "style": {"content": "Un texto que se sale del cuadro", "fontSize": 0.1, "color": "#ffffff"}}).get("createdId")
    told(83, "clip_transform", {"path": edit, "clipId": title, "offsetX": 0.45})
    began = time.time(); measured = told(78, "project_review", {"path": edit})
    print("agent project_review:", round(time.time() - began, 1), "s", {key: value for key, value in measured.items() if key != "note"})
    for clip in clips:
        began = time.time(); print("agent scenes_find:", told(79, "scenes_find", {"path": edit, "clipId": clip["id"]}).get("cuts"), round(time.time() - began, 1), "s")
    print("agent scenes_find on one moving shot:", [told(80, "scenes_find", {"path": quiet_clip[0], "clipId": quiet_clip[1]}).get("cuts")] if (quiet_clip := (project, words and next((c["id"] for c in (told(81, "timeline_read", {"path": project}).get("timeline") or {}).get("clips", []) if c["kind"] == "video"), None))) and quiet_clip[1] else None)
    told(82, "project_close", {"path": edit})
except Exception as error: print("agent review: failed:", repr(error))
# Music on a lane of its own, for the panel that lowers it under the voice.
music = "/data/local/tmp/corte/musica.m4a"
def ask(id, name, arguments):
    reply = post({"jsonrpc": "2.0", "id": id, "method": "tools/call", "params": {"name": name, "arguments": arguments}})[1] or {}
    return reply.get("result", {}).get("structuredContent") or {}
media = ask(50, "media_import", {"path": project, "file": music}).get("createdId")
lane = ask(51, "track_add", {"path": project, "bottom": True}).get("createdId")
print("music:", media, lane)
call(52, "clip_add", {"path": project, "mediaId": media, "trackId": lane, "start": 0.0})
PY
shot 5 agente-editor
# The music's clip is drawn, not written: looked for lane by lane.
for y in $(seq 1150 60 2100); do
  [ -n "$(spot 'Bajar con la voz')" ] && break
  adb shell input keyevent KEYCODE_BACK; [ -z "$(spot Exportar)" ] && { adb shell am start -W -n $package/app.concat.editor.MainActivity --es open "$files/Concat/smoke"; sleep 8; }
  adb shell input tap 700 $y; sleep 1
done
tap 'Bajar con la voz'; shot 2 musica-1; tap 'Bajar cuando se habla'; shot 20 musica-2; says | tr '\n' ' '; echo
# The project exported by the agent, to measure the music under the voice and after it.
KEY="$key" PROJECT="$files/Concat/smoke" OUT="$files/medir.mp4" python3 - <<'PY'
import json, os, urllib.request
def call(name, arguments):
    request = urllib.request.Request("http://127.0.0.1:47321/mcp", json.dumps({"jsonrpc": "2.0", "id": 9, "method": "tools/call", "params": {"name": name, "arguments": arguments}}).encode(), {"Content-Type": "application/json", "Authorization": "Bearer " + os.environ["KEY"]})
    with urllib.request.urlopen(request, timeout=120) as reply: return json.load(reply).get("result", {})
try:
    job = call("export_start", {"path": os.environ["PROJECT"], "output": os.environ["OUT"], "width": 270, "height": 480})
    job = (job.get("structuredContent") or json.loads(job["content"][0]["text"]))["job"]
    for _ in range(12):
        state = call("export_wait", {"job": job, "timeoutSeconds": 30})
        state = state.get("structuredContent") or {}
        if state.get("state") != "running": break
    print("music export:", state.get("state"), state.get("error"))
except Exception as error:
    print("music export: failed:", error)
PY
if adb pull "$files/medir.mp4" /tmp/medir.mp4 > /dev/null; then
  for from in 1 4 8 12 16 20 26 32 37; do echo "music at $from s: $(ffmpeg -hide_banner -ss $from -t 1.5 -i /tmp/medir.mp4 -af 'bandpass=f=330:width_type=h:w=4,volumedetect' -f null - 2>&1 | grep -oE 'mean_volume.*')"; done
fi
tap Cerrar; sleep 1; tap Exportar; shot 4 exportar-revision; says | head -12; adb shell input keyevent KEYCODE_BACK; sleep 2
tool Subtítulos; shot 3 subtitulos-srt
for _ in 1 2 3 4 5 6 7 8; do [ -n "$(spot 'Guardar los subtítulos .*')" ] && break; adb shell input swipe 900 2000 900 1450 300; sleep 1; done; shot 1 subtitulos-boton
tap 'Guardar los subtítulos .*'; sleep 4; tap '(GUARDAR|Guardar|SAVE|Save)'; shot 4 subtitulos-guardados
adb shell "find /sdcard/Download /sdcard/Documents -name '*.srt' 2>/dev/null | head -1" | tr -d '\r' | while read -r srt; do echo "srt: $srt"; adb shell "head -8 '$srt'" < /dev/null; done
tap Cerrar; sleep 1
# A caption's look kept as one of one's own.
for y in $(seq 1330 60 2100); do [ -n "$(spot 'Edición')" ] && [ -n "$(spot 'Atrás')" ] && break; adb shell input tap 620 $y; sleep 1; done
tap Edición; sleep 3; keys_away; adb shell input swipe 540 2000 540 1400 300; sleep 1; shot 1 estilo-panel
tap '. Guardar este'; sleep 2; tap Guardar; sleep 2; tap 'Estilo 1'; shot 3 mis-estilos; says | tr '\n' ' '; echo
adb shell input keyevent KEYCODE_BACK; sleep 1; adb shell input keyevent KEYCODE_BACK; sleep 1
adb logcat -d | grep -E "corte-editor|AndroidRuntime: [A-Z]+ EXCEPTION|Fatal signal" | tail -10
# Corte behind another app, long enough for Android to freeze one that is
# not kept awake: the agent still gets its answer.
adb shell input keyevent KEYCODE_HOME; sleep 20
KEY="$key" python3 - <<'PY'
import json, os, urllib.request
request = urllib.request.Request("http://127.0.0.1:47321/mcp", json.dumps({"jsonrpc": "2.0", "id": 9, "method": "tools/list"}).encode(), {"Content-Type": "application/json", "Authorization": "Bearer " + os.environ["KEY"]})
try:
    with urllib.request.urlopen(request, timeout=20) as reply:
        print("agent in background:", reply.status, len(json.load(reply)["result"]["tools"]), "tools")
except Exception as error:
    print("agent in background: failed:", error)
PY
adb logcat -d | grep -E "agent:|AndroidRuntime: [A-Z]+ EXCEPTION|Fatal signal" | tail -10
# Two halves that run side by side, each on its own emulator: all of it no
# longer fits in one. PARTE 1 is the tools up to 2.6, PARTE 2 what came after,
# the agents and the chat; without it, everything. 2.3's leaves the cut talk
# that both use.
parte=${PARTE:-todo}
if [ "$parte" = 1 ]; then
  . scripts/ci/pantallas-fondo.sh
  . scripts/ci/pantallas-voz.sh
  . scripts/ci/pantallas-apoyo.sh
  . scripts/ci/pantallas-auto.sh
  . scripts/ci/pantallas-copia.sh
  . scripts/ci/pantallas-guion.sh
  . scripts/ci/pantallas-ritmo.sh
fi
[ "$parte" = 3 ] || . scripts/ci/pantallas-23.sh
if [ "$parte" = 1 ]; then
  . scripts/ci/pantallas-24.sh
  . scripts/ci/pantallas-25.sh
  . scripts/ci/pantallas-26.sh
fi
[ "$parte" = 1 ] && exit 0
if [ "$parte" = 2 ]; then . scripts/ci/pantallas-261.sh; . scripts/ci/pantallas-27.sh; exit 0; fi
# The chat hands over a photo, which 2.7's leaves on the phone.
eval "$(grep '^photo()' scripts/ci/pantallas-27.sh)"
ffmpeg -v error -y -f lavfi -i "gradients=s=1280x720:c0=orange:c1=green" -frames:v 1 /tmp/foto.jpg; adb shell mkdir -p /sdcard/Pictures /sdcard/Download; adb push /tmp/foto.jpg /sdcard/Pictures/foto27.jpg > /dev/null; adb push /tmp/foto.jpg /sdcard/Download/foto28.jpg > /dev/null
adb shell content call --uri content://media --method scan_volume --arg external_primary > /dev/null 2>&1
# The agents' own Linux: each one installed by its maker's installer, and
# asked whether it reaches the editor. All five where time allows.
enter() { adb shell "input text '$1'"; sleep 1; adb shell input keyevent KEYCODE_ENTER; }
adb shell am force-stop $package
adb shell am start -W -n $package/app.concat.editor.MainActivity --es open "$files/Concat/smoke"; sleep 10
tap IA; shot 3 agentes-lista
list="OpenCode"; [ "$api" -ge 33 ] && list="OpenCode|Claude Code|Codex|Gemini CLI|Antigravity CLI|Grok"
IFS='|' read -ra wanted <<< "$list"
for agent in "${wanted[@]}"; do
  began=$(date +%s); at=$(spot "$agent"); [ -n "$at" ] && adb shell input tap 930 "${at#* }"
  sleep 12; [ "$agent" = OpenCode ] && shot 1 agentes-instalando
  for _ in $(seq 1 100); do says | grep -q '^Cancelar$' || break; sleep 6; done
  echo "linux $agent: $(($(date +%s) - began)) s: $(says | grep -E 'No se pudo' | head -3)"
done
shot 1 agentes-instalados; says | tr '\n' ' '; echo
adb shell input swipe 540 1900 540 900 400; sleep 1; tap Terminal; sleep 12; shot 1 terminal
tap teclado; sleep 3; enter 'echo%shola'; shot 2 terminal-teclado; says | head -8
enter 'for%sa%sin%sclaude%scodex%sgemini%sopencode%sagy%sgrok;%sdo%secho%s$a%s$(timeout%s60%s$a%s--version%s2>&1|head%s-1);%sdone'; sleep 60; shot 1 terminal-versiones; says | tail -12
enter 'clear;OPENCODE_CONFIG=/root/.corte/opencode.json%sopencode%smcp%slist'; sleep 25; shot 1 terminal-opencode; says | tail -12
if [ "$api" -ge 33 ]; then
  enter 'clear;codex%smcp%slist'; sleep 8; shot 1 terminal-codex; says | tail -20; enter 'gemini%smcp%slist'; sleep 25; enter 'grok%smcp%sdoctor%scorte'; sleep 25; shot 1 terminal-otros; says | tail -30
fi
# Animations: Remotion installed by its button, a title made by it, and laid
# over the video through the door to see that its background is clear.
tap Cerrar; sleep 2; adb shell input swipe 540 1900 540 900 400; sleep 1
began=$(date +%s); at=$(spot Animaciones); [ -n "$at" ] && adb shell input tap 930 "$((${at#* } + 110))"; shot 10 animaciones-instalando
for _ in $(seq 1 150); do says | grep -q '^Cancelar$' || break; sleep 6; done
echo "animations: $(($(date +%s) - began)) s: $(says | grep -E 'No se pudo' | head -5)"; shot 1 animaciones-instaladas; says | grep -A2 Animaciones
for _ in 1 2 3; do [ -n "$(spot Terminal)" ] && break; adb shell input swipe 540 1400 540 500 400; sleep 1; done
tap Terminal; sleep 8; tap teclado; sleep 2; enter 'clear;corte-anima%sTitulo%sprueba;echo%sfin$?'
for _ in $(seq 1 60); do says | grep -qE 'fin[0-9]' && break; sleep 5; done; shot 1 animaciones-hecha; says | tail -14
enter 'clear;corte-anima%s--hoja%s8%sCorte-Escena%shoja;corte-anima%s--solida%sCorte-Escena%sescena;echo%sfin$?'
for _ in $(seq 1 90); do says | grep -qE 'fin[0-9]' && break; sleep 5; done; shot 1 animaciones-escena; says | tail -10
enter 'clear;du%s-sh%s/root/animaciones'; sleep 8; says | tail -3; adb shell ls -l "$files/IA"
KEY="$key" PROJECT="$files/Concat/smoke" OUT="$out/animacion-encima.png" python3 - <<'PY'
import base64, json, os, urllib.request
project = os.environ["PROJECT"]
def ask(name, arguments):
    request = urllib.request.Request("http://127.0.0.1:47321/mcp", json.dumps({"jsonrpc": "2.0", "id": 9, "method": "tools/call", "params": {"name": name, "arguments": arguments}}).encode(), {"Content-Type": "application/json", "Authorization": "Bearer " + os.environ["KEY"]})
    with urllib.request.urlopen(request, timeout=120) as reply: result = json.load(reply).get("result", {})
    if result.get("isError"): print("animation", name, "error:", str(result.get("content"))[:300])
    return result
try:
    ask("project_open", {"path": project})
    media = (ask("media_import", {"path": project, "file": project.rsplit("/Concat/", 1)[0] + "/IA/prueba.mov"}).get("structuredContent") or {}).get("createdId")
    lane = (ask("track_add", {"path": project}).get("structuredContent") or {}).get("createdId")
    ask("clip_add", {"path": project, "mediaId": media, "trackId": lane, "start": 0.0})
    for part in ask("preview_frame", {"path": project, "time": 1.5}).get("content", []):
        if part.get("type") == "image": open(os.environ["OUT"], "wb").write(base64.b64decode(part["data"])); print("animation over the video: seen")
    # What was made there, seen through the editor: only the app reads that folder.
    # Far down the same project, and undone: a new one would be the one an agent takes for the open one.
    work = project.rsplit("/Concat/", 1)[0] + "/IA/"
    ids = [(ask("media_import", {"path": project, "file": work + name}).get("structuredContent") or {}).get("createdId") for name in ("hoja.png", "escena.mp4")]
    ask("clips_add_sequence", {"path": project, "mediaIds": ids, "start": 60.0})
    for at, name in ((61.0, "hoja"), (66.2, "escena-1"), (69.5, "escena-2")):
        for part in ask("preview_frame", {"path": project, "time": at}).get("content", []):
            if part.get("type") == "image": open(os.environ["OUT"].replace("animacion-encima", "animacion-" + name), "wb").write(base64.b64decode(part["data"])); print("animation", name, "seen")
    for _ in range(3): ask("edit_undo", {"path": project})
except Exception as error: print("animation: failed:", error)
PY
tap Cerrar; sleep 2
# The chat. OpenCode's free model needs no account: what it is told in one
# project it knows in the next message, does not know in another project,
# and finds again when one comes back to the first.
go() { at=$(spot "$1"); [ -z "$at" ] && { adb shell input swipe 540 900 540 1900 400; sleep 1; at=$(spot "$1"); }; [ -n "$at" ] && adb shell input tap 930 "${at#* }"; sleep 4; }
send() { tap 'Escribe lo que quieres'; sleep 2; adb shell "input text '$1'"; sleep 1; tap Enviar; sleep 3; }
answered() { for _ in $(seq 1 "$1"); do [ -z "$(spot Detener)" ] && return; sleep 5; done; echo "still answering"; shot 1 "espera-$(date +%s)"; tap Detener; sleep 4; }
project() { adb shell am force-stop $package; adb shell am start -W -n $package/app.concat.editor.MainActivity --es open "$files/Concat/$1"; sleep 10; tap IA; sleep 5; }
go OpenCode; shot 2 chat-nuevo; says | head -30
send 'Recuerda%sel%snumero%s47.%sResponde%ssolo:%slisto'; shot 1 chat-pensando; answered 30; keys_away; shot 1 chat-1; echo "chat first:"; says | head -20
send 'Que%snumero%ste%sdije?%sResponde%ssolo%sel%snumero'; answered 30; keys_away; shot 1 chat-2; echo "chat second, knows 47:"; says | head -20
if [ "$api" -ge 33 ]; then
  project silencios; shot 1 chat-otro-lista; go OpenCode
  send 'Que%snumero%ste%sdije?%sSi%sno%slo%ssabes%sdi:%sno%sse'; answered 30; keys_away; shot 1 chat-otro; echo "chat of another project, does not know it:"; says | head -20
fi
# A photo handed over with the words: the agent finds it and says what it is.
tap Adjuntar; shot 2 chat-adjuntar; tap 'Fotos y videos'; sleep 6; at=$(photo); [ -z "$at" ] && { tap Imágenes; sleep 4; at=$(photo); }; if [ -n "$at" ]; then choose $at; else adb shell input keyevent KEYCODE_BACK; fi; sleep 2; shot 1 chat-galeria
tap '(Add|Agregar|Añadir|Listo|Done).*'; shot 5 chat-foto; says | tail -8
send 'Copia%sese%sarchivo%scon%sel%snombre%scopia.jpg%sy%sdime%ssu%stamano'; answered 60; keys_away; shot 1 chat-foto-respuesta; echo "chat with a photo:"; says | tail -14
# Away while it works: told when it is done.
adb shell pm grant $package android.permission.POST_NOTIFICATIONS 2> /dev/null; send 'Cuenta%sdel%s1%sal%s20'; adb shell input keyevent KEYCODE_HOME
for _ in $(seq 1 24); do sleep 5; adb logcat -d | grep -q "notice:" && break; done; adb logcat -d | grep "notice:" | tail -1; adb shell cmd statusbar expand-notifications; shot 3 aviso; adb shell cmd statusbar collapse
project smoke; shot 1 chat-vuelta; echo "chat after a restart, straight to it:"; says | head -20
send 'Escribe%suna%slista%sde%s300%sanimales'; sleep 15; tap Detener; sleep 4; keys_away; adb logcat -d | grep -E "chat: .*(stopped|answered)" | tail -1; adb shell date; echo "still running: $(adb shell ps -A | grep -c '[o]pencode')"; shot 1 chat-detenido; echo "chat stopped:"; says | tail -8
tap Director; sleep 2; shot 1 chat-director-1; keys_away; tap Enviar
for n in 2 3 4 5 6 7 8; do shot 45 "chat-director-$n"; [ -z "$(spot Detener)" ] && break; done; answered 60; shot 1 chat-director-fin; echo "director:"; says | tail -60
adb logcat -d | grep -E "agent:|agent.call|chat:" | tail -25; tap 'Ver video'; shot 4 chat-video; tap IA; sleep 3; shot 1 chat-de-vuelta
tap 'Más opciones'; sleep 1; shot 1 chat-menu; tap 'Nueva conversación'; sleep 2; shot 1 chat-borrado
# The rest have no account here: the chat says so, and leads to where one signs in.
for agent in "${wanted[@]}"; do
  [ "$agent" = OpenCode ] && continue
  # Only a terminal: no chat to say hola in.
  [ "$agent" = "Antigravity CLI" ] && continue
  tap Atrás; sleep 2; go "$agent"; echo "chat of $agent:"; says | head -8
  send 'hola'; answered 24; keys_away; shot 1 "chat-${agent%% *}"; says | tail -14
  tap 'Entrar a mi cuenta'; shot 25 "cuenta-${agent%% *}"; says | head -12; tap Cerrar; sleep 3
done
# One that Corte does not know: its terminal, as before.
tap Atrás; sleep 2; for _ in 1 2 3; do [ -n "$(spot 'Otro agente')" ] && break; adb shell input swipe 540 1400 540 500 400; sleep 1; done
tap 'Otro agente'; sleep 2; tap Nombre; adb shell input text Mio; tap 'Comando para instalarlo'; adb shell input text true; tap 'Comando para abrirlo'; adb shell input text nano; sleep 1; shot 1 otro-1
tap Instalar; sleep 8; keys_away; go Mio; shot 8 otro-2; echo "another agent, in its terminal:"; says | head -12; tap Cerrar; sleep 2
adb logcat -d | grep -E "corte-linux|AndroidRuntime: [A-Z]+ EXCEPTION|FATAL EXCEPTION|Fatal signal" | tail -20
adb shell run-as $package true 2>/dev/null; adb shell df -h /data | tail -1
adb shell am force-stop $package
adb shell am start -W -n $package/app.concat.editor.MainActivity --es open "$files/Concat/smoke"
sleep 10
for panel in Efectos Filtros; do tool "$panel"; shot 6 "panel-$panel"; adb shell input keyevent KEYCODE_BACK; sleep 2; done
adb shell am force-stop $package
adb shell "rm -f $files/smoke-export.* /sdcard/Android/media/$package/smoke-export.*"
adb shell am start -W -n $package/app.concat.editor.MainActivity
shot 8 inicio
adb shell input tap 960 2230; shot 4 ajustes
for n in 2 3; do adb shell input swipe 540 1800 540 600 400; shot 3 "ajustes-$n"; done
exit 0
