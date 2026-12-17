// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.linux

import org.json.JSONArray
import org.json.JSONObject

/** One thing an agent let be known while it answers. */
sealed interface Heard {
    /** The conversation's name, to go on with it later. */
    data class Session(val id: String) : Heard

    /** Words for the person: the rest of what it was saying, or, when [fresh], something new. */
    data class Words(val text: String, val fresh: Boolean = false) : Heard

    /** It uses a tool. */
    data class Step(val what: StepKind) : Heard

    /** Something went wrong; the last of it counts, and only if the answer does not [Finished]. */
    data class Trouble(val message: String) : Heard

    /** The answer is whole. */
    data object Finished : Heard
}

/** What a tool does, as far as the person who waits cares. */
enum class StepKind { Read, Measure, Hear, Pauses, Scenes, Look, Cutout, Levels, Colour, Voice, Support, Cut, Captions, Title, Add, Edit, Undo, Save, Export, Animate, Shell, File, Web, Other }

/**
 * How Corte's chat speaks with an agent: a command that answers one request
 * and ends, saying what it does as it goes, a JSON object a line. The words
 * are in $CORTE_PEDIDO and the conversation to go on with in $CORTE_SESION,
 * so neither passes through a shell's quoting.
 */
class Talk(
    /** Begins a conversation. */
    val begin: String,
    /** Goes on with one. */
    val resume: String,
    /** The conversation's name is Corte's to give, and is in $CORTE_SESION from the start. */
    val named: Boolean = false,
    /** Where its account is once there is one, in the Linux's home; none for an agent that works without. */
    val account: List<String> = emptyList(),
    /** What in its log means that it will not answer, for one that would wait in silence; null for the rest. */
    val hopeless: (String) -> String? = { null },
    /** Makes of each line what it means. */
    val read: (JSONObject) -> List<Heard>,
)

/** The ways the agents Corte knows speak, each from its maker's own description. Whatever is not known is passed over. */
object Readers {
    fun claude(line: JSONObject): List<Heard> {
        // What a helper of its own says is not for the person.
        if (line.text("parent_tool_use_id") != null) return emptyList()
        return when (line.text("type")) {
            "system" -> if (line.text("subtype") == "init") session(line.text("session_id")) else emptyList()
            "stream_event" -> {
                val event = line.optJSONObject("event") ?: return emptyList()
                when (event.text("type")) {
                    "content_block_start" -> if (event.optJSONObject("content_block")?.text("type") == "text") listOf(Heard.Words("", fresh = true)) else emptyList()
                    "content_block_delta" -> event.optJSONObject("delta")?.takeIf { it.text("type") == "text_delta" }?.text("text")
                        ?.let { listOf(Heard.Words(it)) }.orEmpty()
                    else -> emptyList()
                }
            }
            // Its words came already, bit by bit: here are the tools, whole.
            "assistant" -> line.optJSONObject("message")?.optJSONArray("content").objects().filter { it.text("type") == "tool_use" }
                .map { Heard.Step(kind(it.text("name"), it.opt("input"))) }
            "result" -> if (line.optBoolean("is_error")) {
                listOf(Heard.Trouble(line.text("result") ?: line.optJSONArray("errors")?.join("\n") ?: line.text("subtype").orEmpty()))
            } else {
                listOf(Heard.Finished)
            }
            else -> emptyList()
        }
    }

    fun codex(line: JSONObject): List<Heard> {
        val type = line.text("type")
        val item = line.optJSONObject("item")
        return when (type) {
            "thread.started" -> session(line.text("thread_id"))
            "item.started" -> when (item?.text("type")) {
                "command_execution" -> listOf(Heard.Step(kind("bash", item.text("command"))))
                "mcp_tool_call" -> listOf(Heard.Step(kind("${item.text("server")}__${item.text("tool")}", item.opt("arguments"))))
                else -> emptyList()
            }
            "item.completed" -> when (item?.text("type")) {
                "agent_message" -> item.text("text")?.let { listOf(Heard.Words(it, fresh = true)) }.orEmpty()
                "file_change" -> listOf(Heard.Step(StepKind.File))
                "web_search" -> listOf(Heard.Step(StepKind.Web))
                else -> emptyList()
            }
            "turn.completed" -> listOf(Heard.Finished)
            "turn.failed", "error" -> listOf(Heard.Trouble(message(line)))
            else -> emptyList()
        }
    }

    fun gemini(line: JSONObject): List<Heard> = when (line.text("type")) {
        "init" -> session(line.text("session_id"))
        "message" -> if (line.text("role") == "assistant") {
            line.text("content")?.let { listOf(Heard.Words(it, fresh = !line.optBoolean("delta"))) }.orEmpty()
        } else {
            emptyList()
        }
        "tool_use" -> listOf(Heard.Step(kind(line.text("tool_name"), line.opt("parameters"))))
        "error" -> if (line.text("severity") == "warning") emptyList() else listOf(Heard.Trouble(message(line)))
        "result" -> if (line.text("status") == "error") listOf(Heard.Trouble(message(line))) else listOf(Heard.Finished)
        else -> emptyList()
    }

    /** It ends without a word that it did: its going well is its program's. */
    fun opencode(line: JSONObject): List<Heard> {
        val part = line.optJSONObject("part")
        val rest = when (line.text("type")) {
            "text" -> part?.text("text")?.let { listOf(Heard.Words(it, fresh = true)) }.orEmpty()
            "tool_use" -> listOf(Heard.Step(kind(part?.text("tool"), part?.optJSONObject("state")?.opt("input"))))
            "step_finish" -> if (part?.text("reason") == "stop") listOf(Heard.Finished) else emptyList()
            "error" -> listOf(Heard.Trouble(message(line)))
            else -> emptyList()
        }
        return session(line.text("sessionID")) + rest
    }

    private val SPENT = Regex("stream error.*?error=\"([^\"]*(?:limit reached|limit exceeded|quota)[^\"]*)", RegexOption.IGNORE_CASE)

    /** Its version 1, once its free or paid use is spent, sleeps until there is more, days if need be, and says so only in its log. */
    fun opencodeSpent(log: String): String? = if ("small=true" in log) null else SPENT.find(log)?.groupValues?.get(1)

    fun grok(line: JSONObject): List<Heard> = when (line.text("type")) {
        "text" -> line.text("data")?.let { listOf(Heard.Words(it)) }.orEmpty()
        "tool_call" -> listOf(Heard.Step(kind(line.text("toolName") ?: line.text("title"), line.opt("rawInput"))))
        "end" -> session(line.text("sessionId")) + Heard.Finished
        "error" -> listOf(Heard.Trouble(message(line)))
        else -> emptyList()
    }

    private val OURS = Regex("^(mcp_+)?corte[_.]+")

    /** What the tool called [name] does. Agents write the editor's tools each with a prefix of its own. */
    internal fun kind(name: String?, input: Any?): StepKind {
        val bare = name.orEmpty().replace(OURS, "")
        if (bare != name.orEmpty() || bare in EDITOR) return EDITOR[bare] ?: StepKind.Edit
        val low = bare.lowercase()
        return when {
            "shell" in low || "bash" in low || "command" in low || "terminal" in low -> if ("corte-anima" in input.toString()) StepKind.Animate else StepKind.Shell
            "web" in low -> StepKind.Web
            "toolsearch" in low || "todo" in low || "task" in low -> StepKind.Other
            "read" in low || "write" in low || "edit" in low || "file" in low || "replace" in low || "patch" in low || "grep" in low || "glob" in low -> StepKind.File
            else -> StepKind.Other
        }
    }

    private val EDITOR = mapOf(
        "project_list" to StepKind.Read, "project_open" to StepKind.Read, "project_get" to StepKind.Read, "timeline_read" to StepKind.Read,
        "effects_list" to StepKind.Read, "shapes_list" to StepKind.Read, "template_list" to StepKind.Read, "clips_bounds" to StepKind.Read,
        "media_probe" to StepKind.Read, "concat_version" to StepKind.Read, "project_review" to StepKind.Measure, "speech_hear" to StepKind.Hear,
        "pauses_find" to StepKind.Pauses, "scenes_find" to StepKind.Scenes, "preview_frame" to StepKind.Look,
        "background_remove" to StepKind.Cutout, "volume_match" to StepKind.Levels, "color_auto" to StepKind.Colour,
        "voice_clean" to StepKind.Voice, "reframe" to StepKind.Look, "covers_find" to StepKind.Look, "short_make" to StepKind.Cut,
        "speech_say" to StepKind.Voice, "support_pictures" to StepKind.Support, "voices_list" to StepKind.Read, "lane_cut" to StepKind.Cut, "clips_split" to StepKind.Cut, "clip_trim" to StepKind.Cut, "clips_remove" to StepKind.Cut,
        "captions_add" to StepKind.Captions, "title_add" to StepKind.Title, "title_style_words" to StepKind.Title, "title_clear_word_styles" to StepKind.Title,
        "media_import" to StepKind.Add, "clip_add" to StepKind.Add, "clips_add_sequence" to StepKind.Add, "track_add" to StepKind.Add,
        "edit_undo" to StepKind.Undo, "project_save" to StepKind.Save,
        "export_start" to StepKind.Export, "export_wait" to StepKind.Export, "export_status" to StepKind.Export,
    )

    private fun session(id: String?) = if (id.isNullOrEmpty()) emptyList() else listOf(Heard.Session(id))

    /** The words of an error, however deep its maker puts them. */
    private fun message(from: JSONObject): String {
        from.text("message")?.let { return it }
        for (inner in listOf("error", "data")) {
            from.optJSONObject(inner)?.let { return message(it) }
            from.text(inner)?.let { return it }
        }
        return from.text("name") ?: from.toString().take(300)
    }

    private fun JSONObject.text(key: String): String? = opt(key) as? String

    private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { opt(it) as? JSONObject }
}
