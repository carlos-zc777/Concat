// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.linux

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What each agent says, read. Claude Code's and OpenCode's lines are of real runs; the rest, of their makers' descriptions. */
class ReadersTest {
    private fun lines(name: String) = javaClass.getResource("/talk/$name.jsonl")!!.readText().lines().filter { it.isNotBlank() }

    private fun heard(read: (JSONObject) -> List<Heard>, lines: List<String>) = lines.flatMap { read(JSONObject(it)) }

    private fun List<Heard>.words() = filterIsInstance<Heard.Words>().joinToString("") { it.text }

    private fun List<Heard>.steps() = filterIsInstance<Heard.Step>().map { it.what }

    @Test
    fun claude() {
        val all = heard(Readers::claude, lines("claude"))
        assertEquals("94365d04-582a-4f77-b463-5700a9b1fbb5", (all.first() as Heard.Session).id)
        // Once, though it comes both bit by bit and whole.
        assertEquals("El comando `echo hola` devolvió \"hola\" correctamente.", all.words())
        assertEquals(listOf(StepKind.Shell), all.steps())
        assertEquals(Heard.Finished, all.last())
        val failed = Readers.claude(JSONObject("""{"type":"result","subtype":"success","is_error":true,"result":"Not logged in · Please run /login"}"""))
        assertEquals(listOf(Heard.Trouble("Not logged in · Please run /login")), failed)
        assertTrue(Readers.claude(JSONObject("""{"type":"assistant","parent_tool_use_id":"toolu_1","message":{"content":[{"type":"tool_use","name":"Bash","input":{}}]}}""")).isEmpty())
    }

    @Test
    fun opencode() {
        val all = heard(Readers::opencode, lines("opencode"))
        assertEquals("ses_d7f6177c8ffeeO5wdXIQgnnIdT", (all.first() as Heard.Session).id)
        assertEquals("El comando se ejecutó y devolvió: `hola`.", all.words())
        assertEquals(listOf(StepKind.Shell, StepKind.Shell), all.steps())
        assertEquals(Heard.Finished, all.last())
        val failed = Readers.opencode(JSONObject("""{"type":"error","sessionID":"s","error":{"name":"APIError","data":{"message":"Free limit reached"}}}"""))
        assertEquals(Heard.Trouble("Free limit reached"), failed.last())
    }

    @Test
    fun opencodeSpent() {
        val line = """11:42:34.091 ERROR run=1 message="stream error" modelID=m error.error="AI_APICallError: Monthly usage limit reached. Resets in 3 days.""""
        assertEquals("AI_APICallError: Monthly usage limit reached. Resets in 3 days.", Readers.opencodeSpent(line))
        assertEquals(null, Readers.opencodeSpent(line.replace("modelID", "small=true modelID")))
        assertEquals(null, Readers.opencodeSpent("ERROR message=\"stream error\" error.error=\"socket closed\""))
    }

    @Test
    fun codex() {
        val all = heard(
            Readers::codex,
            listOf(
                """{"type":"thread.started","thread_id":"0199a213"}""", """{"type":"turn.started"}""",
                """{"type":"item.started","item":{"id":"item_5","type":"mcp_tool_call","server":"corte","tool":"speech_hear","arguments":{"path":"x"},"status":"in_progress"}}""",
                """{"type":"item.completed","item":{"id":"item_5","type":"mcp_tool_call","server":"corte","tool":"speech_hear","status":"completed"}}""",
                """{"type":"item.started","item":{"id":"item_1","type":"command_execution","command":"bash -lc 'corte-anima --lista'","status":"in_progress"}}""",
                """{"type":"error","message":"Reconnecting... 1/5"}""",
                """{"type":"item.completed","item":{"id":"item_3","type":"agent_message","text":"Listo."}}""", """{"type":"turn.completed","usage":{}}""",
            ),
        )
        assertEquals(Heard.Session("0199a213"), all.first())
        assertEquals(listOf(StepKind.Hear, StepKind.Animate), all.steps())
        assertEquals("Listo.", all.words())
        assertEquals(Heard.Finished, all.last())
        assertEquals(listOf(Heard.Trouble("no")), Readers.codex(JSONObject("""{"type":"turn.failed","error":{"message":"no"}}""")))
    }

    @Test
    fun gemini() {
        val all = heard(
            Readers::gemini,
            listOf(
                """{"type":"init","timestamp":"t","session_id":"g1","model":"m"}""", """{"type":"message","timestamp":"t","role":"user","content":"hola"}""",
                """{"type":"tool_use","timestamp":"t","tool_name":"mcp_corte_project_review","tool_id":"1","parameters":{}}""",
                """{"type":"message","timestamp":"t","role":"assistant","content":"Lis","delta":true}""", """{"type":"message","timestamp":"t","role":"assistant","content":"to.","delta":true}""",
                """{"type":"result","timestamp":"t","status":"success"}""",
            ),
        )
        assertEquals(Heard.Session("g1"), all.first())
        assertEquals(listOf(StepKind.Measure), all.steps())
        assertEquals("Listo.", all.words())
        assertEquals(Heard.Finished, all.last())
    }

    @Test
    fun grok() {
        val all = heard(
            Readers::grok,
            listOf(
                """{"type":"thought","data":"..."}""",
                """{"type":"tool_call","toolCallId":"1","title":"Call","kind":"other","status":"in_progress","toolName":"corte__lane_cut","rawInput":{}}""",
                """{"type":"text","data":"Lis"}""", """{"type":"text","data":"to."}""", """{"type":"end","stopReason":"end_turn","sessionId":"x1"}""",
            ),
        )
        assertEquals(listOf(StepKind.Cut), all.steps())
        assertEquals("Listo.", all.words())
        assertEquals(listOf(Heard.Session("x1"), Heard.Finished), all.takeLast(2))
    }

    @Test
    fun editorTools() {
        for (name in listOf("mcp__corte__pauses_find", "corte_pauses_find", "mcp_corte_pauses_find", "corte__pauses_find", "pauses_find")) {
            assertEquals(name, StepKind.Pauses, Readers.kind(name, null))
        }
        assertEquals(StepKind.Edit, Readers.kind("mcp__corte__clip_transform", null))
        assertEquals(StepKind.Other, Readers.kind(null, null))
    }
}
