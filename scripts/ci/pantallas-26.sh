# Corte 2.6: the check before publishing, the automatic copies of a
# project, simple mode, a problem report, and Portuguese. Sourced by
# pantallas-corte.sh after 2.5's.

# The check before publishing, in the export sheet. The manifest touched
# first, so this open keeps a second copy to go back to.
adb shell "ls -la $files/Concat/seguir/" | sed 's/^/seguir files: /'
adb shell "echo >> $files/Concat/seguir/concat.json"
adb shell am force-stop $package; adb shell am start -W -n $package/app.concat.editor.MainActivity --es open "$files/Concat/seguir"; sleep 10
tap Exportar; sleep 3; shot 1 revision-1
echo "revision: $(says | grep -E ' · |^Revisado|Antes de exportar' | head -6 | tr '\n' '|')"
adb shell input keyevent KEYCODE_BACK; sleep 2

# The automatic copies: every earlier open of seguir left one.
adb shell am force-stop $package; adb shell am start -W -n $package/app.concat.editor.MainActivity; sleep 8; no_guide
hold seguir; sleep 2; shot 1 copias-menu
tap 'Copias automáticas'; sleep 3; shot 1 copias-1
echo "copias: $(says | grep -cE '^[0-9]{1,2} [^ ]+ [0-9]{4}, [0-9]{2}:[0-9]{2}$') listed"
first=$(says | grep -E '^[0-9]{1,2} [^ ]+ [0-9]{4}, [0-9]{2}:[0-9]{2}$' | sed -n 2p)
if [ -n "$first" ]; then
  tap "$first"; sleep 1; tap Recuperar; sleep 5; shot 1 copias-2
  echo "copias restored: $(says | grep -E 'volvió a como estaba' | head -1)"
else
  echo "copias: fewer than two to go back to"; adb shell input keyevent KEYCODE_BACK; sleep 1
fi
adb shell am force-stop $package; adb shell am start -W -n $package/app.concat.editor.MainActivity --es open "$files/Concat/seguir"; sleep 10
echo "copias reopened: $(says | grep -cE '^Exportar$') editor"
adb logcat -d | grep -E "AndroidRuntime: [A-Z]+ EXCEPTION|Fatal signal|copy of" | tail -8

# Simple mode: on in Settings, and the editor's bar is short.
adb shell am force-stop $package; adb shell am start -W -n $package/app.concat.editor.MainActivity; sleep 8; no_guide
for _ in 1 2 3; do tap Ajustes; sleep 4; [ -n "$(spot 'Modo sencillo')" ] && break; done
tap 'Modo sencillo'; sleep 2; shot 1 sencillo-ajustes
adb shell am force-stop $package; adb shell am start -W -n $package/app.concat.editor.MainActivity --es open "$files/Concat/smoke"; sleep 10
shot 1 sencillo-editor
bar() { { says; for _ in 1 2 3; do adb shell input swipe 950 2226 250 2226 300; sleep 1; says; done; for _ in 1 2 3 4 5; do adb shell input swipe 250 2226 950 2226 200; done; sleep 1; } | grep -E "^($1)$" | awk '!seen[$0]++' | tr '\n' '|'; }
words='IA|Limpieza|Edición|Editar|Subtítulos|Texto|Audio|Medios|Sacar Short|Publicar|Más herramientas|Silencios|Muletillas|Quitar aquí'
echo "sencillo: $(bar "$words")"
tool 'Más herramientas'; sleep 2; shot 1 sencillo-todo
echo "sencillo after: $(bar "$words")"

# A problem report: words, then the share sheet with the file.
adb shell am force-stop $package; adb shell am start -W -n $package/app.concat.editor.MainActivity; sleep 8; no_guide
for _ in 1 2 3; do tap Ajustes; sleep 4; [ -n "$(spot Espacio)" ] && break; done
for _ in 1 2 3 4 5 6 7 8; do [ -n "$(spot 'Reportar un problema')" ] && break; adb shell input swipe 540 2000 540 900 300; sleep 1; done
tap 'Reportar un problema'; sleep 2; shot 1 reporte-1
tap 'Ej.:.*'; sleep 1; adb shell "input text 'Se%scerro%sal%sexportar'"; sleep 1; keys_away
tap Compartir; sleep 4; shot 1 reporte-2
echo "reporte: $(adb shell dumpsys activity activities | grep -cE 'ChooserActivity|ResolverActivity') chooser; $(says | grep -E 'Problema en Corte|reporte-corte' | head -2 | tr '\n' '|')"
adb shell input keyevent KEYCODE_BACK; sleep 2

# Portuguese, where the phone can pick a language for one app.
if [ "$api" -ge 33 ]; then
  adb shell cmd locale set-app-locales $package --locales pt-BR > /dev/null 2>&1
  adb shell am force-stop $package; adb shell am start -W -n $package/app.concat.editor.MainActivity --es open "$files/Concat/smoke"; sleep 10
  tap 'Limpeza'; sleep 3; shot 1 portugues-1
  echo "portugues: $(says | grep -E 'Limpeza|Silêncios|Vícios|Ruído|Mais ferramentas|Limpar' | head -6 | tr '\n' '|')"
  tap Fechar; sleep 1; tap Exportar; sleep 3; shot 1 portugues-2
  echo "portugues export: $(says | grep -E 'Revisado|Antes de exportar| · ' | head -3 | tr '\n' '|')"
  adb shell input keyevent KEYCODE_BACK; sleep 2
  adb shell cmd locale set-app-locales $package --locales es > /dev/null 2>&1
fi

# Más herramientas turned simple mode off: what comes after sees every tool.
adb shell am force-stop $package
