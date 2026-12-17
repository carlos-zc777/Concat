# The first-use guide, a project saved whole in one file and opened again,
# and asking for a newer version. Sourced by pantallas-corte.sh, with its
# functions, $files, $out and $package; on the project of pantallas-auto.sh.
adb shell am force-stop $package
adb shell am start -W -n $package/app.concat.editor.MainActivity; sleep 8
tap Ajustes; sleep 3; for _ in 1 2 3 4 5 6; do [ -n "$(spot 'Cómo se usa Corte')" ] && break; adb shell input swipe 540 1800 540 700 400; sleep 1; done
shot 1 guia-ajustes; tap "Cómo se usa Corte"
for n in 1 2 3 4; do shot 2 "guia-$n"; says | tr '\n' ' '; echo; tap Siguiente; done; tap Empezar; sleep 2
for _ in 1 2 3; do [ -n "$(spot 'Buscar ahora')" ] && break; adb shell input swipe 540 1800 540 900 400; sleep 1; done
tap "Buscar ahora"; shot 8 version-nueva; says | grep -iE 'versi|conexi' | head -5
adb shell input keyevent KEYCODE_BACK; sleep 3; shot 1 copia-0
tap 'Más'; shot 2 copia-menu; says | tail -8 | tr '\n' ' '; echo; tap "Guardar una copia"; sleep 6; shot 1 copia-guardar; tap '(GUARDAR|Guardar|SAVE|Save)'
for _ in $(seq 1 30); do sleep 3; [ -n "$(spot '(OK|Aceptar|Entendido)')" ] && break; done; shot 1 copia-guardada; says | tail -6 | tr '\n' ' '; echo; tap '(OK|Aceptar|Entendido)'; sleep 2
adb shell "ls -la /sdcard/Download" | grep corte
# The file itself, by somebody else's reader.
adb pull /sdcard/Download/smoke.corte /tmp/smoke.corte > /dev/null 2>&1; python3 - <<'PY'
import zipfile
try:
    z = zipfile.ZipFile("/tmp/smoke.corte"); print("copia: bad entry:", z.testzip()); [print("copia:", i.filename, i.compress_type, i.file_size) for i in z.infolist()]
except Exception as error: print("copia: unreadable:", repr(error))
PY
for _ in 1 2 3 4; do [ -n "$(spot 'Abrir una copia guardada')" ] && break; adb shell input swipe 540 1900 540 900 400; sleep 1; done
tap "Abrir una copia guardada"; sleep 6; shot 1 copia-elegir; says | head -14 | tr '\n' ' '; echo; tap 'smoke.corte'; sleep 4; by_keys
for _ in $(seq 1 30); do sleep 3; [ -n "$(spot '(OK|Aceptar|Entendido)')" ] && break; done; shot 1 copia-abierta; says | tail -6 | tr '\n' ' '; echo; tap '(OK|Aceptar|Entendido)'; sleep 2; shot 1 copia-lista
adb shell "ls -d $files/Concat/copia-*" 2>&1 | tail -2; c=$(adb shell "ls -d $files/Concat/copia-*" 2>/dev/null | tr -d '\r' | tail -1)
[ -n "$c" ] && { adb shell am force-stop $package; adb shell am start -W -n $package/app.concat.editor.MainActivity --es open "$c"; shot 12 copia-proyecto; }
adb logcat -d | grep -E "concat-editor: (backup|copy)|AndroidRuntime: [A-Z]+ EXCEPTION|Fatal signal" | tail -10
