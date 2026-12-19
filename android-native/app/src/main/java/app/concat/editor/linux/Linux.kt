// SPDX-License-Identifier: AGPL-3.0-or-later
// The steps of the install follow Kai's (https://github.com/SimonSchubert/Kai,
// Apache License 2.0). See THIRD_PARTY_NOTICES.md.

package app.concat.editor.linux

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Log
import app.concat.editor.BuildConfig
import app.concat.editor.R
import app.concat.editor.agent.AgentDoor
import app.concat.editor.agent.AgentNotice
import app.concat.editor.agent.AgentService
import app.concat.editor.ui.editor.SoundEffect
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.security.MessageDigest
import java.text.Normalizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject

data class LinuxState(
    /** This build can run a Linux on this phone. */
    val possible: Boolean = true,
    val installed: Boolean = false,
    /** The agents that are in it, by id. */
    val agents: Set<String> = emptySet(),
    /** What is being installed: an agent's id, "" for the Linux itself, null for nothing. */
    val installing: String? = null,
    /** Where that is, in words, and how far when it can be known. */
    val step: String = "",
    val fraction: Float? = null,
    /** The last line the installer said. */
    val detail: String = "",
    val error: String? = null,
    /** The terminals open, by [Linux.key]. */
    val sessions: Map<String, LinuxSession> = emptyMap(),
)

/**
 * The Linux Corte carries for AI agents: a small Debian, or Alpine in the beta, in the app's private
 * folder, downloaded when a person asks for an agent and never before. The
 * agents run in it as they would on a computer and edit through the door
 * ([AgentDoor]), so whoever gets the app gets them without a terminal app.
 */
class Linux(private val context: Context, private val scope: CoroutineScope, private val door: () -> AgentDoor) {
    private val root = File(context.filesDir, "linux")
    private val rootfs = File(root, "rootfs")
    private val tmp = File(root, "tmp")
    private val ready = File(root, "ready")

    /** Where agents work: the same path in the Linux and out of it, so a file one makes the editor can import. */
    private val work = File(context.getExternalFilesDir(null) ?: context.filesDir, "IA")
    // Claude Code's builds for musl use the system's ripgrep, not their own.
    private val proot = Proot(
        File(context.applicationInfo.nativeLibraryDir), root, rootfs, tmp, listOf(work),
        if (ALPINE) mapOf("USE_BUILTIN_RIPGREP" to "0") else emptyMap(),
    )

    private val _state = MutableStateFlow(LinuxState(possible = proot.present && arch() != null))
    val state: StateFlow<LinuxState> = _state
    private var job: Job? = null

    val busy get() = _state.value.installing != null

    init {
        refresh()
    }

    private fun t(id: Int) = context.getString(id)

    private fun arch(): String? = when (Build.SUPPORTED_ABIS.firstOrNull()) {
        "arm64-v8a" -> "arm64"
        "x86_64" -> "amd64"
        else -> null
    }

    fun agents(): List<Agent> = Agents.known + Agents.custom(context)

    /** Looks again at what is there. */
    fun refresh() {
        val installed = ready.exists()
        val there = if (installed) (agents() + Agents.animations).filter(::there).map { it.id }.toSet() else emptySet()
        _state.update { it.copy(installed = installed, agents = there) }
    }

    /** Whether the agent's program is in one of the folders the Linux looks in. Its link may only lead somewhere in there. */
    private fun there(agent: Agent): Boolean = agent.program.isNotEmpty() && Proot.PATH.split(':').any {
        val file = File(rootfs, "$it/${agent.program}").toPath()
        Files.isSymbolicLink(file) || Files.isRegularFile(file)
    }

    /** Installs [agent], and the Linux under it first when there is none. */
    fun install(agent: Agent) {
        if (busy) return
        _state.update { it.copy(installing = agent.id, error = null, step = "", detail = "", fraction = null) }
        // Minutes of work: kept awake like an export, or Android freezes it.
        AgentService.start(context)
        job = scope.launch(Dispatchers.IO) {
            val failure = try {
                if (!ready.exists()) system { !isActive }
                say(context.getString(R.string.phoneAgents_installing, agent.title))
                if (agent === Agents.animations) animations(all = true)
                val trouble = proot.run(agent.install, 30, { !isActive }, ::detail)
                when {
                    !isActive -> null
                    trouble != null -> trouble
                    !there(agent) -> t(R.string.phoneAgents_notThere)
                    else -> null
                }
            } catch (error: Exception) {
                Log.w(TAG, "install failed", error)
                if (isActive) error.message ?: error.toString() else null
            }
            Log.i(TAG, "linux: ${agent.id}: ${failure ?: "installed"}")
            refresh()
            _state.update { it.copy(installing = null, error = failure, fraction = null, detail = "") }
            if (!door().state.value.on) AgentService.stop(context) else AgentService.start(context)
        }
    }

    /** Puts the animations' project in the Linux; not [all], only the parts that are Corte's and no one else's to change. */
    private fun animations(all: Boolean) {
        val home = File(rootfs, "root/${Agents.ANIMATIONS_FOLDER}")
        fun copy(path: String) {
            val inside = context.assets.list("${Agents.ANIMATIONS_FOLDER}/$path".trimEnd('/')).orEmpty()
            if (inside.isNotEmpty()) return inside.forEach { copy(if (path.isEmpty()) it else "$path/$it") }
            val file = File(home, path)
            // What an agent wrote there before stays.
            if (file.exists() && path.startsWith("src/") && OURS.none { path == it || path.startsWith("$it/") }) return
            file.parentFile?.mkdirs()
            context.assets.open("${Agents.ANIMATIONS_FOLDER}/$path").use { input -> file.outputStream().use { input.copyTo(it) } }
        }
        if (all) copy("") else OURS.forEach(::copy)
    }

    fun cancel() {
        job?.cancel()
    }

    private fun say(step: String, fraction: Float? = null) = _state.update { it.copy(step = step, fraction = fraction, detail = "") }

    private fun detail(line: String) = _state.update { it.copy(detail = line.take(160)) }

    private fun system(stopped: () -> Boolean) {
        val arch = arch() ?: throw IOException(t(R.string.phoneAgents_notPossible))
        delete(rootfs)
        root.mkdirs()
        tmp.mkdirs()
        val archive = File(root, "rootfs.tar.xz")
        try {
            say(t(R.string.phoneAgents_downloading), 0f)
            val lines = URL(IMAGES + "/meta/1.0/index-user").openStream().bufferedReader().use { it.readText() }.lineSequence()
            val line = if (ALPINE) {
                // The newest numbered release: edge changes under one's feet.
                lines.filter { it.startsWith("alpine;") && it.split(';').getOrNull(2) == arch && it.split(';').getOrNull(3) == "default" }
                    .filter { Regex("[0-9]+(\\.[0-9]+)*").matches(it.split(';')[1]) }
                    .maxWithOrNull(compareBy<String>({ it.split(';')[1].split('.').map(String::toInt).let { v -> v[0] * 1000 + v.getOrElse(1) { 0 } } }, { it }))
                    ?: throw IOException("no Alpine for $arch")
            } else {
                lines.filter { it.startsWith("debian;$RELEASE;$arch;default;") }.maxOrNull()
                    ?: throw IOException("no Debian $RELEASE for $arch")
            }
            val folder = IMAGES + line.split(';')[5].trimEnd('/')
            val digest = URL("$folder/SHA256SUMS").openStream().bufferedReader().use { it.readText() }.lineSequence()
                .firstOrNull { it.trim().endsWith(" rootfs.tar.xz") }?.trim()?.substringBefore(' ')
                ?: throw IOException("no digest for the image")
            val got = download("$folder/rootfs.tar.xz", archive, stopped)
            if (stopped()) return
            if (!got.equals(digest, ignoreCase = true)) throw IOException(t(R.string.phoneAgents_damaged))
            say(t(R.string.phoneAgents_unpacking))
            Tar.extract(archive, rootfs, stopped)
        } finally {
            archive.delete()
        }
        if (stopped()) return
        configure()
        say(t(R.string.phoneAgents_preparing))
        val trouble = proot.run(
            if (ALPINE) "apk update && apk add --no-scripts --no-cache $ALPINE_PACKAGES && { update-ca-certificates >/dev/null 2>&1 || true; } && command -v bash curl git python3"
            else "apt-get update && apt-get install -y --no-install-recommends $PACKAGES && apt-get clean",
            30, stopped, ::detail,
        )
        if (stopped()) return
        if (trouble != null) throw IOException(trouble)
        // Only now: one cut short begins again instead of passing for whole.
        ready.writeText(if (ALPINE) "alpine\n" else "debian $RELEASE\n")
    }

    /** What an image made for a computer needs before it runs under proot on a phone. */
    private fun configure() {
        fun write(path: String, text: String) {
            val file = File(rootfs, path)
            file.parentFile?.mkdirs()
            // The image links this to a service that does not run here.
            Files.deleteIfExists(file.toPath())
            file.writeText(text)
        }
        write("etc/resolv.conf", "nameserver 1.1.1.1\nnameserver 8.8.8.8\n")
        write("etc/hosts", "127.0.0.1\tlocalhost\n::1\tlocalhost\n")
        // Writes are not waited for one by one: minutes less on a phone.
        write("etc/dpkg/dpkg.cfg.d/force-unsafe-io", "force-unsafe-io\n")
        // apt may not become the user it downloads as.
        write("etc/apt/apt.conf.d/99corte", "APT::Sandbox::User \"root\";\n")
        write("etc/profile.d/corte.sh", "export PATH=${Proot.PATH}\n")
        // apk cannot start a package's scripts under proot ("fork: Function not
        // implemented"): none run, and the one that matters, the certificates', is run by hand.
        if (ALPINE) write("etc/apk/config", "no-scripts\n")
        for (path in listOf("var/lib/apt/lists/partial", "var/cache/apt/archives/partial", "var/lib/dpkg/updates", "var/log", "run/lock", "tmp", "root/.local/bin")) {
            File(rootfs, path).mkdirs()
        }
    }

    /** Downloads [address] to [file], and its SHA-256. */
    private fun download(address: String, file: File, stopped: () -> Boolean): String {
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = 20_000
        connection.readTimeout = 30_000
        try {
            if (connection.responseCode != 200) throw IOException("HTTP ${connection.responseCode}: $address")
            val total = connection.contentLengthLong
            val digest = MessageDigest.getInstance("SHA-256")
            var done = 0L
            var told = 0L
            file.outputStream().use { out ->
                connection.inputStream.use { input ->
                    val buffer = ByteArray(1 shl 16)
                    while (!stopped()) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        done += read
                        if (total > 0 && done - told > 500_000) {
                            told = done
                            _state.update { it.copy(fraction = done.toFloat() / total, detail = "${done / 1_000_000} / ${total / 1_000_000} MB") }
                        }
                    }
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        } finally {
            connection.disconnect()
        }
    }

    /** What tells one agent's terminal on a project from the rest. A plain shell is of no project. */
    fun key(agentId: String, project: String?) = if (agentId == SHELL) SHELL else "$agentId|${project.orEmpty()}"

    /** Opens the door, says to the agents where it is, and gives what they find in their surroundings. Off the main thread. */
    private fun ready(folder: File): Map<String, String> {
        val door = door()
        if (!door.state.value.on) door.set(true)
        val at = door.state.value
        if (!at.on) throw IOException(at.error ?: "the door for agents did not open")
        Agents.connect(File(rootfs, "root"), work, at)
        folder.mkdirs()
        runCatching { SoundEffect.unpack(context, File(work, SoundEffect.FOLDER)) }.onFailure { Log.w(TAG, "the sounds could not be put", it) }
        val animated = there(Agents.animations)
        if (animated) animations(all = false)
        val guide = Agents.GUIDE + if (animated) Agents.ANIMATIONS else Agents.NO_ANIMATIONS
        for (name in listOf("AGENTS.md", "CLAUDE.md", "GEMINI.md")) {
            fun ours(file: File) = file.readText().startsWith("# Corte\n")
            // Up to 1.4 the guide was in the folder above, where some would read it twice.
            File(work, name).let { if (folder != work && it.exists() && ours(it)) it.delete() }
            val file = File(folder, name)
            // A person's own words stay.
            if (!file.exists() || ours(file)) file.writeText(guide)
        }
        return mapOf("CORTE_MCP_URL" to at.address, "CORTE_MCP_TOKEN" to at.token, "CORTE_TRABAJO" to folder.absolutePath)
    }

    /** Where agents work on [project]: a folder each, so what one video needed is not taken for another's. */
    private fun folder(project: String?): File {
        val name = project?.let { File(it).name.replace(Regex("[^A-Za-z0-9._-]"), "_").trim('.').take(40) + "-" + mark(it).take(4) } ?: "general"
        return File(work, name)
    }

    /** Where what a person hands over on [project] is put. */
    private fun material(project: String?) = File(folder(project), MATERIAL)

    /**
     * Copies a photo, video or sound a person picked to where the agents of
     * [project] work, as they cannot see the phone's gallery. A photo in a
     * format of phones alone becomes one that anybody reads. Off the main thread.
     */
    fun take(uri: Uri, project: String?): File {
        val resolver = context.contentResolver
        val type = resolver.getType(uri).orEmpty()
        var name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
            ?: "archivo.${type.substringAfter('/', "bin")}"
        // Agents write it in commands: nothing in it that a shell would read.
        name = Normalizer.normalize(name, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('_', '.', '-').takeLast(60)
        val folder = material(project).apply { mkdirs() }
        val convert = Build.VERSION.SDK_INT >= 28 && Regex("image/(heic|heif|avif).*").matches(type)
        val base = name.substringBeforeLast('.').ifEmpty { "archivo" }
        val ending = if (convert) ".jpg" else name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        var file = File(folder, base + ending)
        var turn = 2
        while (!file.createNewFile()) file = File(folder, "$base-${turn++}$ending")
        try {
            if (convert && Build.VERSION.SDK_INT >= 28) {
                val picture = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, _, _ -> decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE }
                file.outputStream().use { picture.compress(Bitmap.CompressFormat.JPEG, 94, it) }
            } else {
                val input = resolver.openInputStream(uri) ?: throw IOException("The provider would not open $uri")
                input.use { from -> file.outputStream().use { from.copyTo(it, 1 shl 20) } }
            }
        } catch (error: Exception) {
            file.delete()
            throw error
        }
        return file
    }

    /** A short name for a path, the same every time. */
    private fun mark(path: String) = MessageDigest.getInstance("SHA-256").digest(path.toByteArray()).joinToString("") { "%02x".format(it) }.take(16)

    /** The terminal of [agent] on [project] - null for a plain shell - the one open if there is one, with the door open for it. Off the main thread. */
    fun open(agent: Agent?, project: String?): LinuxSession {
        val key = key(agent?.id ?: SHELL, project)
        _state.value.sessions[key]?.takeIf { it.running.value }?.let { return it }
        val folder = if (agent == null) work else folder(project)
        val env = ready(folder)
        // An agent that ends leaves its last words and a shell to read them in.
        val command = agent?.let { "${it.command}; echo; exec bash -l" } ?: "exec bash -l"
        val session = LinuxSession(agent?.id ?: SHELL, scope, tmp) { size, pid, columns, rows ->
            proot.terminal(command, folder.absolutePath, env, size, pid, columns, rows)
        }
        _state.update { it.copy(sessions = it.sessions + (key to session)) }
        return session
    }

    fun close(session: LinuxSession) {
        session.end()
        _state.update { it.copy(sessions = it.sessions.filterValues { open -> open !== session }) }
    }

    /** The conversations, by the file each is kept in. */
    private val chats = HashMap<File, Chat>()
    private val talks = File(context.filesDir, "chats")

    private fun kept(agentId: String, project: String?) = File(talks, "${mark(project.orEmpty())}-$agentId.json")

    /** The conversation with [agent] about [project]: the one there was, or a new one. Off the main thread. */
    fun chat(agent: Agent, project: String?): Chat = synchronized(chats) {
        chats.getOrPut(kept(agent.id, project)) {
            val pid = File(tmp, "chat-${mark(project.orEmpty())}-${agent.id}.pid")
            Chat(agent, project, kept(agent.id, project), scope, pid = pid, ended = { well, words -> AgentNotice.tell(context, agent, well, words) }, run = { request, session, begins ->
                pid.delete()
                val talk = agent.talk ?: throw IOException("no chat for ${agent.id}")
                val folder = folder(project)
                // An animation takes minutes: Claude Code would not wait for a command that long.
                val env = ready(folder) + mapOf(
                    "CORTE_PEDIDO" to request, "CORTE_SESION" to session,
                    "NO_COLOR" to "1", "BASH_DEFAULT_TIMEOUT_MS" to "1200000", "BASH_MAX_TIMEOUT_MS" to "3600000",
                )
                // What proot itself runs on is not for the programs in there.
                proot.start("echo \$\$ > /tmp/${pid.name}; unset LD_LIBRARY_PATH; exec </dev/null; ${if (begins) talk.begin else talk.resume}", folder.absolutePath, env)
            })
        }
    }

    /** The agent last spoken with about [project], if it is still there. */
    fun last(project: String?): Agent? = Agents.known
        .filter { it.talk != null && it.id in _state.value.agents && kept(it.id, project).exists() }
        .maxByOrNull { kept(it.id, project).lastModified() }

    /** Whether something was begun with [agent] about [project], to go on with. */
    fun underway(agent: Agent, project: String?): Boolean =
        if (agent.talk != null) kept(agent.id, project).exists() else _state.value.sessions[key(agent.id, project)]?.running?.value == true

    /** Whether [agent] has no account yet, as far as can be told from outside. */
    fun accountless(agent: Agent): Boolean {
        val places = agent.talk?.account.orEmpty()
        return places.isNotEmpty() && places.none { File(rootfs, "root/$it").exists() }
    }

    /** A project that is no more takes its conversations with it. */
    fun forget(project: String) {
        synchronized(chats) {
            for (agent in Agents.known) chats.remove(kept(agent.id, project))?.end()
        }
        for (agent in Agents.known) kept(agent.id, project).delete()
        // Copies, made for this project alone.
        delete(material(project))
        _state.value.sessions.filterKeys { it.endsWith("|$project") }.values.forEach(::close)
    }

    /** Adds an agent of the person's own. */
    fun add(title: String, install: String, command: String): Agent {
        val agent = Agents.made(title, install, command)
        Agents.save(context, Agents.custom(context).filter { it.id != agent.id } + agent)
        return agent
    }

    fun forget(agent: Agent) {
        Agents.save(context, Agents.custom(context).filter { it.id != agent.id })
        refresh()
    }

    /** Takes the Linux away with every agent and its account in it. The projects are elsewhere and stay. */
    fun remove() {
        if (busy) return
        _state.value.sessions.values.forEach { it.end() }
        // Every conversation known, open since the app began or not: their agents forget them.
        for (agent in Agents.known) talks.listFiles().orEmpty().filter { it.name.endsWith("-${agent.id}.json") }.forEach { file ->
            synchronized(chats) { chats[file] }?.lose() ?: runCatching { file.writeText(JSONObject(file.readText()).put("session", "").toString()) }
        }
        _state.update { it.copy(sessions = emptyMap(), installing = "", step = t(R.string.phoneAgents_removing), error = null) }
        scope.launch(Dispatchers.IO) {
            ready.delete()
            delete(root)
            _state.update { it.copy(installing = null) }
            refresh()
        }
    }

    /** Deletes a folder and never follows a link out of it. */
    private fun delete(folder: File) {
        if (!Files.isSymbolicLink(folder.toPath())) folder.listFiles()?.forEach(::delete)
        folder.delete()
    }

    companion object {
        private const val TAG = "corte-linux"
        const val SHELL = "shell"

        /** The folder, in a project's own, of what a person handed over. */
        const val MATERIAL = "material"

        /** The animations' files that are Corte's, new with every version. */
        private val OURS = listOf("corte-anima", "telefono.cjs", "hoja.cjs", "src/index.ts", "src/corte")
        private const val IMAGES = "https://images.linuxcontainers.org"
        private const val RELEASE = "bookworm"
        private const val PACKAGES = "bash ca-certificates curl wget git nano less unzip xz-utils python3 tar coreutils procps"

        /** The beta's Linux: Alpine, lighter, with musl in place of glibc. */
        val ALPINE = BuildConfig.LINUX == "alpine"

        // What the agents' installers expect, as Debian has it: bash, GNU tools,
        // the C++ runtime Claude Code's musl build needs and the ripgrep it uses,
        // and gcompat for a program made for glibc alone.
        private const val ALPINE_PACKAGES = "bash ca-certificates curl wget git nano less unzip xz python3 tar coreutils procps " +
            "findutils grep sed gawk util-linux libgcc libstdc++ ripgrep gcompat"
    }
}
