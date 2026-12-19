// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.linux

import android.content.Context
import app.concat.editor.agent.AgentDoor
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * An AI agent that runs in a terminal, and how Corte installs it, opens it
 * and tells it where the editor is. Corte favours none: these are the ones
 * it knows how to connect, and a person may add any other ([custom]).
 */
data class Agent(
    val id: String,
    /** Its name, as its maker writes it. */
    val title: String,
    val maker: String,
    /** Installs it, in a shell of the Linux, with the maker's own installer. */
    val install: String,
    /** Opens it. */
    val command: String,
    /** The program that is there once it is installed. */
    val program: String,
    val custom: Boolean = false,
    /** How Corte's chat speaks with it; null for one that has only its terminal. */
    val talk: Talk? = null,
)

object Agents {
    /** Node, from its makers and checked against their digest, for agents that are written in it: Debian's is too old for them. */
    private const val NODE_DEBIAN = "if ! node -e 'process.exit(+process.versions.node.split(\".\")[0]<20?1:0)' 2>/dev/null; then " +
        "cd /tmp && case \$(uname -m) in aarch64) a=arm64;; *) a=x64;; esac && u=https://nodejs.org/dist/latest-v22.x && " +
        "curl -fsSL \$u/SHASUMS256.txt | grep \"linux-\$a.tar.xz\" > node.sum && f=\$(awk '{print \$2}' node.sum) && " +
        "curl -fSL \$u/\$f -o \$f && sha256sum -c node.sum && tar -xJf \$f -C /usr/local --strip-components=1 --no-same-owner && rm -f \$f node.sum; fi"

    /** On Alpine the makers' Node, built for glibc, does not run: Alpine's own, which is new enough. */
    private const val NODE = "if [ -f /etc/alpine-release ]; then node -v >/dev/null 2>&1 || apk add --no-scripts --no-cache nodejs npm; else $NODE_DEBIAN; fi"

    // In the chat nobody is there to say yes to each tool: the ones these
    // need are allowed from the start. What holds an agent in is the Linux,
    // which sees Corte's work folder and no other file of the phone's, and
    // what it does to a video can be undone.
    private const val CLAUDE = "claude -p \"\$CORTE_PEDIDO\" --output-format stream-json --verbose --include-partial-messages " +
        "--permission-mode acceptEdits --mcp-config /root/.corte/mcp.json --disallowedTools AskUserQuestion " +
        "--allowedTools mcp__corte Bash Read Edit Write Glob Grep WebSearch WebFetch Skill"
    private const val CODEX = "codex exec --json --skip-git-repo-check --sandbox danger-full-access -c 'mcp_servers.corte.default_tools_approval_mode=\"approve\"'"
    private const val GEMINI = "gemini --approval-mode yolo --output-format stream-json"
    private const val OPENCODE = "OPENCODE_CONFIG=/root/.corte/opencode.json opencode run " +
        "\$(case \$(opencode --version) in 1.*) echo --print-logs --log-level ERROR;; *) echo --standalone;; esac) --auto --format json"
    private const val GROK = "grok --no-auto-update --always-approve --output-format streaming-json"

    val known = listOf(
        Agent(
            "claude", "Claude Code", "Anthropic",
            install = "curl -fsSL https://claude.ai/install.sh | bash",
            command = "claude --mcp-config /root/.corte/mcp.json",
            program = "claude",
            talk = CLAUDE.let { Talk("$it", "$it --resume \"\$CORTE_SESION\"", account = listOf(".claude/.credentials.json"), read = Readers::claude) },
        ),
        Agent(
            "codex", "Codex", "OpenAI",
            install = "curl -fsSL https://chatgpt.com/codex/install.sh | CODEX_NON_INTERACTIVE=1 sh",
            // Its own sandbox needs kernel features proot does not pass on:
            // what holds it in is the Linux, which sees only Corte's files.
            command = "codex --sandbox danger-full-access --ask-for-approval on-request",
            program = "codex",
            talk = CODEX.let {
                Talk("$it \"\$CORTE_PEDIDO\"", "$it resume \"\$CORTE_SESION\" \"\$CORTE_PEDIDO\"", account = listOf(".codex/auth.json"), read = Readers::codex)
            },
        ),
        Agent(
            "gemini", "Gemini CLI", "Google",
            install = "$NODE && npm install -g --no-fund --no-audit @google/gemini-cli",
            command = "gemini",
            program = "gemini",
            talk = GEMINI.let {
                Talk(
                    "$it -p \"\$CORTE_PEDIDO\"", "$it -r \"\$CORTE_SESION\" -p \"\$CORTE_PEDIDO\"",
                    account = listOf(".gemini/oauth_creds.json", ".gemini/google_accounts.json", ".gemini/gemini-credentials.json", ".gemini/.env"),
                    read = Readers::gemini,
                )
            },
        ),
        Agent(
            "opencode", "OpenCode", "opencode.ai",
            install = "curl -fsSL https://opencode.ai/install | bash",
            command = "OPENCODE_CONFIG=/root/.corte/opencode.json opencode",
            program = "opencode",
            // A server of its own, that ends with it: from its version 2 it asks for one, and before there was no other.
            talk = OPENCODE.let { Talk("$it \"\$CORTE_PEDIDO\"", "$it --session \"\$CORTE_SESION\" \"\$CORTE_PEDIDO\"", hopeless = Readers::opencodeSpent, read = Readers::opencode) },
        ),
        Agent(
            "antigravity", "Antigravity CLI", "Google",
            install = "curl -fsSL https://antigravity.google/cli/install.sh | bash",
            command = "agy",
            program = "agy",
        ),
        Agent(
            "grok", "Grok", "xAI",
            install = "curl -fsSL https://x.ai/cli/install.sh | bash",
            command = "grok",
            program = "grok",
            talk = GROK.let {
                Talk(
                    "$it -s \"\$CORTE_SESION\" -p \"\$CORTE_PEDIDO\"", "$it -r \"\$CORTE_SESION\" -p \"\$CORTE_PEDIDO\"",
                    named = true, account = listOf(".grok/auth.json"), read = Readers::grok,
                )
            },
        ),
    )

    /**
     * Not an agent but a tool for them: Remotion, which turns an animation
     * they write into a video. Its project is [ANIMATIONS_FOLDER], put there
     * from the app's assets before this runs; the program is linked last, so
     * one cut short does not pass for whole. Remotion's license is the
     * person's to meet: free for individuals and small companies only.
     */
    val animations = Agent(
        "remotion", "Remotion", "remotion.dev",
        // On Alpine, Remotion's own browser is built for glibc: Alpine's Chromium in its place (corte-anima finds it).
        install = "$NODE && if [ -f /etc/alpine-release ]; then " +
            "apk add --no-scripts --no-cache chromium nss fontconfig font-noto-emoji font-dejavu && " +
            "for f in font-inter font-lato; do apk add --no-scripts --no-cache \$f || true; done; fc-cache -f >/dev/null 2>&1 || true; " +
            "else apt-get update && apt-get install -y --no-install-recommends libnss3 libnspr4 libexpat1 libdbus-1-3 " +
            "libatk1.0-0 libatk-bridge2.0-0 libgbm1 libasound2 libxrandr2 libxkbcommon0 libxfixes3 libxcomposite1 libxdamage1 " +
            "libpango-1.0-0 libcairo2 libcups2 fontconfig fonts-inter fonts-bebas-neue fonts-lato fonts-noto-color-emoji && apt-get clean; fi && " +
            "cd /root/animaciones && npm install --no-fund --no-audit && " +
            "{ [ -f /etc/alpine-release ] || NODE_OPTIONS='--require /root/animaciones/telefono.cjs' npx --no-install remotion browser ensure; } && " +
            "chmod +x corte-anima && ln -sf /root/animaciones/corte-anima /usr/local/bin/corte-anima",
        command = "corte-anima",
        program = "corte-anima",
    )

    /** In the Linux's home, and in the app's assets. */
    const val ANIMATIONS_FOLDER = "animaciones"

    private const val PREFS = "agents"
    private const val KEY = "custom"

    /** The agents this person added. */
    fun custom(context: Context): List<Agent> = runCatching {
        val saved = JSONArray(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "[]"))
        List(saved.length()) { index ->
            val one = saved.getJSONObject(index)
            made(one.getString("title"), one.getString("install"), one.getString("command"))
        }
    }.getOrDefault(emptyList())

    fun made(title: String, install: String, command: String) = Agent(
        id = "own-" + title.lowercase().filter { it.isLetterOrDigit() },
        title = title.trim(), maker = "", install = install.trim(), command = command.trim(),
        // The first word that is not a variable being set.
        program = command.trim().split(Regex("\\s+")).firstOrNull { '=' !in it }.orEmpty(),
        custom = true,
    )

    fun save(context: Context, agents: List<Agent>) {
        val saved = JSONArray()
        agents.forEach { saved.put(JSONObject().put("title", it.title).put("install", it.install).put("command", it.command)) }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, saved.toString()).apply()
    }

    /**
     * Writes, in the Linux's [home], where the editor's door is, the way each
     * agent reads it; before every start, as the port or key may have changed.
     * An agent's own settings are kept: only the entry named corte is Corte's.
     * [work] is the folder they are opened in, which Corte made.
     */
    fun connect(home: File, work: File, door: AgentDoor.State) {
        val bearer = "Bearer ${door.token}"
        fun server(url: String) = JSONObject().put(url, door.address).put("headers", JSONObject().put("Authorization", bearer))
        val own = File(home, ".corte").apply { mkdirs() }
        // Claude Code, and the shape most others read.
        private(File(own, "mcp.json")).writeText(
            JSONObject().put("mcpServers", JSONObject().put("corte", server("url").put("type", "http"))).toString(2),
        )
        private(File(own, "opencode.json")).writeText(
            JSONObject().put(
                "mcp",
                JSONObject().put("servers", JSONObject().put("corte", server("url").put("type", "remote").put("oauth", false))),
            ).toString(2),
        )
        val gemini = File(home, ".gemini/settings.json").apply { parentFile?.mkdirs() }
        // One that does not read is the person's to mend, not ours to replace.
        val settings = if (gemini.exists()) runCatching { JSONObject(gemini.readText()) }.getOrNull() else JSONObject()
        if (settings != null) {
            val servers = settings.optJSONObject("mcpServers") ?: JSONObject()
            settings.put("mcpServers", servers.put("corte", server("httpUrl")))
            private(gemini).writeText(settings.toString(2))
        }
        // Gemini leaves every server off in a folder nobody has vouched for.
        val trusted = File(home, ".gemini/trustedFolders.json")
        val folders = if (trusted.exists()) runCatching { JSONObject(trusted.readText()) }.getOrNull() else JSONObject()
        if (folders != null && !folders.has(work.absolutePath)) private(trusted).writeText(folders.put(work.absolutePath, "TRUST_FOLDER").toString(2))
        table(File(home, ".codex/config.toml"), "url = \"${door.address}\"\nhttp_headers = { Authorization = \"$bearer\" }\ntool_timeout_sec = 900")
        table(File(home, ".grok/config.toml"), "url = \"${door.address}\"\nheaders = { Authorization = \"$bearer\" }")
    }

    /** Puts `[mcp_servers.corte]` with [body] in a TOML file, in place of the one there, the rest as it was. */
    private fun table(file: File, body: String) {
        file.parentFile?.mkdirs()
        val kept = ArrayList<String>()
        var ours = false
        if (file.exists()) {
            for (line in file.readLines()) {
                val head = line.trim()
                if (head.startsWith("[")) ours = head.startsWith("[mcp_servers.corte]") || head.startsWith("[mcp_servers.corte.")
                if (!ours) kept += line
            }
        }
        private(file).writeText(kept.joinToString("\n").trimEnd() + "\n\n[mcp_servers.corte]\n$body\n")
    }

    /** [file], for the app's own eyes: it holds the key. */
    private fun private(file: File): File = file.apply {
        if (!exists()) createNewFile()
        setReadable(false, false)
        setReadable(true, true)
    }

    /** What any agent reads first in its folder: what Corte is and how to work in it. */
    const val GUIDE = """# Corte

Estás dentro de Corte, un editor de video para Android. La persona te pide cambios en su video y tú los haces con las herramientas del servidor MCP `corte`. Responde en el idioma en que te hable.

## Cómo trabajar
- Si el mensaje trae la ruta de un proyecto, es ese y ningún otro. Si no, el abierto en pantalla es el primero de `project_list`. Ábrelo con `project_open` y lee `timeline_read` antes de tocar nada.
- La persona ve cada cambio al momento. Cada uno se deshace con `edit_undo`; junta los que van juntos en un solo `edit_apply` con `batch`.
- Para saber qué se dice en el video usa `speech_hear`. Tarda más o menos lo que dura el sonido: si responde `running`, vuelve a llamarla con el `job`. Se equivoca con nombres propios: si algo no tiene sentido, pregunta.
- Para los silencios usa `pauses_find`, no los huecos entre las palabras de `speech_hear`, que no los muestran. Quítalos todos juntos con `lane_cut`; sirve igual para muletillas y frases repetidas. Corta primero y pon los subtítulos después, porque las horas cambian.
- `background_remove` quita el fondo de un clip donde sale una persona y la deja a ella sola. Lo que haya en las pistas de abajo se ve detrás: el clip recortado va arriba y la animación, foto o video de fondo en una pista inferior (`track_add` con `bottom`), sin sonido y cubriendo el cuadro. Tarda unos 2 minutos por cada minuto de video: si responde `running`, vuelve a llamarla con el `job`. Míralo después con `preview_frame` en dos o tres momentos.
- `volume_match` empareja el volumen de las voces y deja la música por debajo: úsala en vez de calcular volúmenes a mano.
- `color_auto` corrige luz y color de lo grabado con cámara. No la uses en animaciones ni dibujos, ni si el tono parece puesto a propósito.
- `voice_clean` baja el ruido de fondo (calle, viento, eco) de los clips donde alguien habla. También quita la música que venga en esa misma grabación. Tú no lo oyes: pide a la persona que lo escuche.
- `reframe` cambia la forma del cuadro (9:16 para Shorts) y mueve cada clip para que la persona no se salga. Después mira con `preview_frame` dos o tres momentos y los textos, que se quedan donde estaban.
- `short_make` saca un tramo como proyecto aparte, vertical y siguiendo a la persona, sin tocar este. Para elegir tramos: oye todo con `speech_hear`, busca ideas completas de 15 a 60 segundos que enganchen desde la primera frase y que se entiendan sin el resto, empieza y termina en un silencio, y propón los mejores con su segundo, su duración y por qué. Haz solo los que la persona apruebe, de uno en uno y con un nombre que diga de qué van. Los encuentra en su lista de proyectos.
- `covers_find` da los mejores momentos para la portada. Míralos con `preview_frame`, propón uno o dos y pon el que elija con `edit_apply` (`setCover`).
- `support_pictures` apunta en qué segundos conviene una imagen de apoyo y qué debería verse. Tú no ves su galería: la persona abre la lista en el editor (Imágenes de apoyo), elige una para cada punto y cae sola en su sitio. Apunta las que de verdad ayuden, de 2 a 5 segundos, después de los cortes. Las que ya te mandó por el chat, ponlas tú.
- En la carpeta `../sonidos` hay efectos de sonido de Corte, libres para usar: golpe, golpe-seco, impacto, pop, burbuja, clic, tecla, camara, silbido (dura 0,55 s y pasa a los 0,31), silbido-rapido (0,11), silbido-grave (0,47), subida (2,2 s, acaba en lo más alto), bajada, campana, exito, error, fallo-digital y latido, en `.wav`. Ponlos con `media_import` y `clip_add` en una pista propia, a volumen 0.3 a 0.6 para no tapar la voz, haciendo coincidir su momento fuerte con el corte o lo que aparece. Pocos: uno donde pasa algo.
- `speech_say` lee un texto en voz alta y lo pone en el video: con una voz que la persona guardó (`voices_list` dice cuáles) o con la del teléfono. Sirve para narrar o para corregir una frase mal dicha sin volver a grabar. Solo con las palabras que la persona te pida o te apruebe: enséñale el texto antes. Las voces las crea ella en Corte (Audio, Mis voces); no intentes copiar la de nadie por otro lado. Al cambiar una frase, silencia o corta la original en ese tramo.
- Para doblar el video a otro idioma: oye todo con `speech_hear`, júntalo en frases completas con su inicio y su fin, y enseña la traducción antes de hacer nada. Tradúcela como se habla, sin que quede más larga que la original, y deja los nombres propios. Cuando la persona la apruebe, di cada frase con `speech_say` en la misma pista nueva (`trackId` de la primera), con su `language`, su `start` y en `fit` los segundos que hay hasta la frase siguiente. Si responde `tooLong`, quita ese clip, acorta la frase y repítela. Al final silencia la voz original (los clips, no la música) y pon los subtítulos en el idioma nuevo. Pregunta antes con qué voz guardada; la del teléfono solo lee en el idioma del teléfono.
- Para hacer un video desde una idea: escribe primero el guion (frases cortas, gancho al principio, del largo que pidan: unas 150 palabras por minuto) y espera a que lo aprueben. Luego lee frase por frase con `speech_say` en una sola pista, pon los subtítulos con las horas que te devuelve, y apunta con `support_pictures` qué debería verse en cada parte, o haz animaciones si las tienes.
- Comprueba con `preview_frame` lo que cambie la imagen.
- Los subtítulos van por frases cortas, sin partir una idea, y con la hora de las palabras oídas.
- Di qué vas a hacer antes de un cambio grande, y pregunta si el pedido no está claro. No exportes ni cierres el proyecto si no te lo piden.
- Cuando termines de cambiar algo, guarda con `project_save`.

## Cómo hablar
- La persona te lee en un chat en su teléfono: respuestas cortas, sin tablas ni rutas de archivos, y sin nombres de herramientas.
- Para preguntar algo, escríbelo al final de tu respuesta y termina ahí: te contesta en el siguiente mensaje.
- No dejes nada corriendo en segundo plano: espera a que cada comando acabe antes de terminar tu respuesta, porque al terminarla se cierra.

## Director: cuando te pidan revisar o mejorar el video
Primero mira y mide, después propón, y solo toca el video cuando la persona diga que sí.
1. `project_review`: volumen de cada clip, huecos negros, tramos donde nada cambia, textos cortados y archivos sin usar.
2. `speech_hear` y `pauses_find` para saber qué se dice y dónde se calla, y `scenes_find` en los clips de video largos para saber cuándo cambia la toma.
3. `preview_frame` en el primer segundo, en los tramos flojos y en el final.
4. Escribe el plan: una lista numerada y corta, lo más importante primero. Cada punto lleva el segundo, el problema con su dato y lo que harías. Piensa en el gancho de los primeros 3 segundos, partes aburridas (silencios, repeticiones, más de 8 s sin ningún cambio), volumen disparejo, imagen oscura o apagada, animaciones que aclaren una idea, y dónde quedaría bien música o una imagen de apoyo. La música tiene que ponerla la persona: dile cuál buscar y para qué segundo. Las imágenes que falten, si aprueba ese punto, déjaselas apuntadas con `support_pictures`.
   Si una persona habla a cámara casi todo el video con el mismo fondo, propón en qué tramos conviene cada cosa y di por qué: la animación a pantalla completa con su voz, ella recortada con la animación detrás, o ella tal como se grabó. Alternar suele funcionar mejor que una sola; para dejarla sin recorte en un tramo, divide el clip y recorta solo los pedazos que toquen. Ella recortada va a un lado o abajo, sin tapar lo que se explica.
5. Pregunta qué puntos hace, y espera. Haz solo los aprobados: primero los cortes, luego volumen e imagen, y al final subtítulos y animaciones, porque los cortes cambian las horas.
6. Termina con `project_review` otra vez y di qué cambió, con el antes y el después.

No inventes problemas para llenar la lista: si el video está bien, dilo. Un tramo largo sin cambios puede ser a propósito. Si algo no lo pudiste medir, dilo también.

Para preguntas sueltas (qué clips no he usado, cuál se oye bajo, dónde hay errores) basta `project_review`: responde con nombres y segundos.

## Archivos
- Esta carpeta se llama igual para ti y para Corte: lo que dejes aquí (imágenes, música, video) puede entrar al proyecto con `media_import` usando su ruta completa.
- Los videos que la persona abrió desde su galería ya están en el proyecto; no tienes acceso a su galería. Si necesitas una foto, un video o música, pídesela: te la manda con el botón + de este chat, y la ruta viene en su mensaje.
- Lo que te mande ábrelo antes de usarlo: las imágenes, directamente; un video, ponlo en el proyecto y míralo con `preview_frame`. No muevas ni borres esos archivos una vez puestos: el proyecto los usa desde ahí.
"""

    /** Added to [GUIDE] once Remotion is there. */
    const val ANIMATIONS = """
## Animaciones
Tienes Remotion: `corte-anima` vuelve un video lo que describas en datos (JSON) o programes en React, y ese video entra al proyecto.

1. Lee `/root/animaciones/src/corte/LEEME.md`: las que ya vienen (personajes que caminan, hablan y señalan en un lugar; intro, lista, gráfica, rótulo, cierre, transición) y sus datos. Úsalas si bastan: salen antes y mejor. `corte-anima --lista` dice cuáles hay.
2. Mira `project` en `timeline_read`: la animación lleva el mismo ancho, alto y fps, salvo que la pidan en un recuadro.
3. Escribe los datos en un archivo `.json` de esta carpeta y mira la animación entera antes de hacer el video, abriendo la imagen: `corte-anima --hoja 8 Corte-Escena prueba @RUTA.json` (8 cuadros repartidos; si tiene momentos rápidos, 12). `--cuadro 30` hace uno solo, grande. El gris de detrás solo sale ahí. Corrige hasta que cumpla la lista de abajo.
4. Haz el video: `corte-anima --solida Corte-Escena nombre @RUTA.json` con su propio fondo, o sin `--solida` con fondo transparente, para ir encima del video. La última línea es la ruta del archivo. Usa siempre el formato que da `corte-anima`: la transparencia de un .webm no se ve en el teléfono.
5. Ponla: `media_import`, una pista nueva con `track_add`, `clip_add` en su segundo, y `preview_frame` para comprobar que se ve bien y no tapa la cara ni los subtítulos. Una intro con su propio fondo va en la pista principal, al inicio, corriendo lo demás.

Que cumpla esto, mirando la hoja:
- Se entiende sin sonido en una pantalla de teléfono. Lo importante es grande: un personaje ocupa al menos un tercio del alto en vertical, y las letras al menos 5 % del lado corto.
- Todo contrasta con su fondo. Si te piden negro sobre azul oscuro, ponle borde claro o cara blanca; no lo dejes perdido.
- El suelo y el fondo no llaman más la atención que el personaje: colores apagados abajo, el color fuerte solo en lo que importa.
- Los pies pisan el suelo, las rodillas y los codos doblan, la cabeza gira hacia lo que mira. Para personajes usa `Monigote`, no hagas otro de cero.
- Nada se corta en los bordes ni se encima, y cada cosa queda quieta lo bastante para leerse.
- Está todo lo que pidieron, en su orden y con su duración. Repasa el pedido punto por punto.

- El teléfono tarda cerca de medio minuto o más por cada segundo de animación: hazlas de 2 a 8 segundos, avisa de la espera y deja correr el comando lo que haga falta (10 minutos o más). Hazlas de una en una; una historia larga, escena por escena.
- Para otra cosa, haz un archivo nuevo en `/root/animaciones/src` que reciba `Medidas` y regístralo en `Root.tsx` con `calculateMetadata: conMedidas`; puedes importar `Monigote`, `Fondo` y `Cosa` de `./corte`. Todo se mueve con `useCurrentFrame()`; nada de animaciones o transiciones de CSS, que salen cortadas.
- Salen sin sonido. Letras que ya están: Inter, Bebas Neue, Lato y emojis. Otras, con `@remotion/google-fonts`.
"""

    /** Added to [GUIDE] while it is not. */
    const val NO_ANIMATIONS = """
## Animaciones
Los títulos y fotogramas clave los haces con las herramientas de Corte. Para animaciones más elaboradas (gráficas, contadores, intros) la persona puede instalar Animaciones en la pantalla IA de Corte: díselo si pide algo así, en vez de instalar tú otra cosa.
"""
}
