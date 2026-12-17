// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.linux

import android.util.Log
import java.io.File
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

enum class Who { Me, Agent, Step, Trouble, Stopped }

/** One thing in a chat: somebody's words, or for [Who.Step] a [StepKind] by name and how many [times] in a row. */
data class Said(
    val who: Who,
    val text: String,
    val times: Int = 1,
    /** The names of the files handed over with it. */
    val files: List<String> = emptyList(),
)

data class ChatState(
    val said: List<Said> = emptyList(),
    /** When the answer being waited for was asked for, or null. */
    val since: Long? = null,
    /** When the agent last let anything be known. */
    val heard: Long = 0,
)

/**
 * A conversation with one agent about one project. Each request runs the
 * agent once and it ends with its answer; the agent keeps the conversation
 * itself, and its name ([session]) takes it up again, the next minute or
 * after the app was closed. What is on screen is kept in [file].
 */
class Chat internal constructor(
    val agent: Agent,
    /** The project's folder, or null for none in particular. */
    val project: String?,
    private val file: File,
    private val scope: CoroutineScope,
    /** Runs the agent on a request, going on with a session or beginning it. */
    private val run: (request: String, session: String, begins: Boolean) -> Process,
    /** Where a running agent leaves its number, to end it by. */
    private val pid: File,
    /** Told when an answer ended by itself: whether it went well, and its last words. */
    private val ended: (well: Boolean, words: String) -> Unit = { _, _ -> },
) {
    private var session: String? = null
    @Volatile private var process: Process? = null
    @Volatile private var stopping = false
    /** Its project was deleted: nothing more of it is kept. */
    @Volatile private var over = false

    private val _state = MutableStateFlow(ChatState())
    val state: StateFlow<ChatState> = _state

    init {
        runCatching {
            if (file.exists()) {
                val kept = JSONObject(file.readText())
                session = kept.optString("session").ifEmpty { null }
                val said = kept.getJSONArray("said")
                _state.value = ChatState(
                    List(said.length()) { said.getJSONObject(it) }.map { 
                        val files = it.optJSONArray("files")
                        Said(
                            Who.valueOf(it.getString("who")), it.getString("text"), it.optInt("times", 1),
                            if (files == null) emptyList() else List(files.length()) { at -> files.getString(at) },
                        )
                    },
                )
            }
        }.onFailure { Log.w(TAG, "a chat could not be read", it) }
    }

    /** Asks the agent for [words], handing it [files] it can open. One thing at a time: nothing while it answers. */
    @Synchronized
    fun ask(words: String, files: List<File> = emptyList()) {
        if (words.isBlank() && files.isEmpty() || _state.value.since != null) return
        val handed = if (files.isEmpty()) "" else files.joinToString("\n", "[Archivos que la persona te manda con este mensaje, ya en tu carpeta:\n", "]\n\n") { it.absolutePath }
        val request = handed + words.trim().ifEmpty { "Mira estos archivos, di en una frase qué son y pregunta qué hacer con ellos." }
        stopping = false
        _state.update { it.copy(said = it.said + Said(Who.Me, words.trim(), files = files.map { file -> file.name }), since = System.currentTimeMillis(), heard = System.currentTimeMillis()) }
        scope.launch(Dispatchers.IO) {
            keep()
            val trouble = runCatching {
                val before = session
                val first = answer(request, before)
                // The agent no longer has the conversation: a new one, the words still on screen.
                if (first != null && before != null && !stopping && LOST.containsMatchIn(first)) answer(request, null) else first
            }.getOrElse { it.message ?: it.toString() }
            process = null
            pid.delete()
            Log.i(TAG, "chat: ${agent.id}: ${if (stopping) "stopped" else trouble?.take(300) ?: "answered"}")
            when {
                stopping -> add(Said(Who.Stopped, ""))
                trouble != null -> add(Said(Who.Trouble, trouble.take(1500)))
            }
            _state.update { it.copy(since = null) }
            keep()
            if (!stopping && !over) ended(trouble == null, _state.value.said.lastOrNull { it.who == Who.Agent }?.text.orEmpty())
        }
    }

    /** One run of the agent. Null when it answered, otherwise what went wrong. */
    private fun answer(words: String, going: String?): String? {
        val talk = agent.talk ?: return "no chat"
        val name = going ?: if (talk.named) java.util.UUID.randomUUID().toString() else ""
        val about = if (project != null) "[Corte: trabaja solo en el proyecto de esta ruta: $project]" else "[Corte: no hay ningún proyecto abierto en pantalla. Si hace falta uno, pregunta cuál.]"
        val running = run("$about\n\n$words", name, going == null)
        process = running
        // Asked to stop while it was starting.
        if (stopping) halt(running)
        val tail = ArrayDeque<String>()
        fun note(line: String) = synchronized(tail) {
            if (line.isNotBlank()) tail += line.trim().take(400)
            while (tail.size > 6) tail.removeFirst()
        }
        var spent: String? = null
        val errors = thread(isDaemon = true, name = "corte chat errors") { runCatching {
                running.errorStream.bufferedReader().forEachLine { line ->
                    note(line)
                    talk.hopeless(line)?.let {
                        if (spent == null) {
                            spent = it
                            halt(running)
                        }
                    }
                }
            }
        }
        var trouble: String? = null
        var finished = false
        var something = false
        // The next words are a message of their own after a tool.
        var apart = true
        runCatching {
            running.inputStream.bufferedReader().forEachLine { line ->
                val json = if (line.startsWith("{")) runCatching { JSONObject(line) }.getOrNull() else null
                if (json == null) return@forEachLine note(line)
                _state.update { it.copy(heard = System.currentTimeMillis()) }
                for (heard in talk.read(json)) {
                    when (heard) {
                        is Heard.Session -> session = heard.id
                        is Heard.Words -> {
                            if (heard.fresh) apart = true
                            if (heard.text.isNotEmpty() && !(apart && heard.text.isBlank())) {
                                say(heard.text, apart)
                                apart = false
                                something = true
                            }
                        }
                        is Heard.Step -> {
                            step(heard.what)
                            apart = true
                            something = true
                        }
                        is Heard.Trouble -> trouble = heard.message
                        Heard.Finished -> {
                            finished = true
                            trouble = null
                        }
                    }
                }
            }
        }
        val code = runCatching { running.waitFor() }.getOrDefault(-1)
        errors.join(1000)
        if (talk.named && something) session = name
        if (stopping) return null
        val last = synchronized(tail) { tail.joinToString("\n") }
        return when {
            spent != null -> spent
            // Some say it apart, and only that they failed in the answer.
            trouble != null -> if (!something && LOST.containsMatchIn(last)) last else trouble
            finished && something -> null
            code == 0 && something -> null
            else -> last.ifEmpty { "exit $code" }
        }.also { if (it != null && !something) session = going }
    }

    private fun say(text: String, apart: Boolean) = _state.update { now ->
        val last = now.said.lastOrNull()
        if (!apart && last?.who == Who.Agent) now.copy(said = now.said.dropLast(1) + last.copy(text = last.text + text))
        else now.copy(said = now.said + Said(Who.Agent, text.trimStart()))
    }

    private fun step(what: StepKind) {
        _state.update { now ->
            val last = now.said.lastOrNull()
            if (last?.who == Who.Step && last.text == what.name) now.copy(said = now.said.dropLast(1) + last.copy(times = last.times + 1))
            else now.copy(said = now.said + Said(Who.Step, what.name))
        }
        keep()
    }

    private fun add(one: Said) = _state.update { it.copy(said = it.said + one) }

    @Synchronized
    private fun keep() {
        if (over) return
        val said = JSONArray()
        _state.value.said.takeLast(MOST).forEach {
            said.put(
                JSONObject().put("who", it.who.name).put("text", it.text).put("times", it.times)
                    .apply { if (it.files.isNotEmpty()) put("files", JSONArray(it.files)) },
            )
        }
        runCatching {
            file.parentFile?.mkdirs()
            // Whole or not at all, if the app dies meanwhile.
            val whole = File(file.path + ".new")
            whole.writeText(JSONObject().put("session", session.orEmpty()).put("said", said).toString())
            whole.renameTo(file)
        }.onFailure { Log.w(TAG, "a chat could not be kept", it) }
    }

    /** Stops the answer. What it did in the video stays, and may be undone there. */
    fun stop() {
        if (_state.value.since == null) return
        stopping = true
        process?.let { thread(isDaemon = true) { halt(it) } }
    }

    private fun halt(running: Process) {
        // Just started, it may not have said its number yet.
        for (turn in 1..10) if (pid.length() == 0L) Thread.sleep(100)
        runCatching { pid.readText().trim().toInt() }.getOrNull()?.let(Proot::endTree)
        Proot.end(running)
    }

    /** A new conversation, with nothing of this one in it. */
    fun clear() {
        if (_state.value.since != null) return
        session = null
        _state.value = ChatState()
        file.delete()
    }

    /** Stops, and leaves nothing of it. */
    @Synchronized
    internal fun end() {
        over = true
        stop()
        file.delete()
    }

    /** The agent is gone, and its memory of this with it: the next words begin again. */
    internal fun lose() {
        stop()
        session = null
        if (_state.value.said.isNotEmpty()) keep()
    }

    private companion object {
        const val TAG = "corte-linux"
        const val MOST = 400
        val LOST = Regex("(?i)no conversation found|session.{0,60}not found|no rollout found|thread.{0,60}not found|invalid session|no (previous )?sessions? found|unknown session|no such session")
    }
}
