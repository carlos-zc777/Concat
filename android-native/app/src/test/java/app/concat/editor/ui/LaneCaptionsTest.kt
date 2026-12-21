// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui

import app.concat.editor.api.ModelInfo
import app.concat.editor.ui.editor.HeardWord
import app.concat.editor.ui.editor.bestTranscriber
import app.concat.editor.ui.editor.intoClip
import app.concat.editor.ui.editor.keywordsOf
import app.concat.editor.ui.editor.laneLines
import org.junit.Assert.assertEquals
import org.junit.Test

class LaneCaptionsTest {
    private fun w(start: Double, text: String) = HeardWord(start, start + 0.3, text)

    @Test
    fun linesEndAtSentencesAndPauses() {
        val lines = laneLines(listOf(w(0.0, "Hola,"), w(0.4, "¿cómo"), w(0.8, "están?"), w(1.2, "Bien"), w(3.0, "gracias")))
        assertEquals(listOf("Hola, ¿cómo están?", "Bien", "gracias"), lines.map { it.text })
        assertEquals(1.2, lines[1].start, 1e-9)
    }

    @Test
    fun aLongRunIsCutIntoLines() {
        val words = (0 until 30).map { w(it * 0.4, "palabra") }
        val lines = laneLines(words, longest = 6.0)
        assertEquals(true, lines.size >= 2)
        assertEquals(words.size, lines.sumOf { it.words.size })
        lines.forEach { assertEquals(true, it.end - it.start <= 6.0 + 1e-9) }
    }

    @Test
    fun blankWordsAreLeftOut() {
        assertEquals(emptyList<String>(), laneLines(listOf(w(0.0, " "))).map { it.text })
    }

    @Test
    fun timelineTimesBecomeTheFirstPiecesOwn() {
        assertEquals(3.0, intoClip(5.0, 2.0, 1.0), 1e-9)
        assertEquals(6.0, intoClip(5.0, 2.0, 2.0), 1e-9)
        assertEquals(3.0, intoClip(5.0, 2.0, 0.0), 1e-9)
    }

    @Test
    fun theStrongestWordOfALineIsItsKeyword() {
        assertEquals(setOf(3), keywordsOf("esto cuesta solo 500 pesos".split(" ")))
        assertEquals(setOf(2), keywordsOf("y eso nunca pasa".split(" ")))
        assertEquals(setOf(2), keywordsOf("lo dijo Messi ayer".split(" ")))
    }

    @Test
    fun aPlainLineHasNone() {
        assertEquals(emptySet<Int>(), keywordsOf("y lo que pasa es que".split(" ")))
        assertEquals(emptySet<Int>(), keywordsOf("Hola a todos".split(" ")))
    }

    @Test
    fun aLongLineMayHaveTwo() {
        val words = "en 1990 nadie sabía que el secreto estaba ahí".split(" ")
        assertEquals(setOf(1, 2), keywordsOf(words))
    }

    private fun model(id: String, size: Long, english: Boolean, ready: Boolean) = ModelInfo(id, id, "", "", english, size, ready)

    @Test
    fun captionsStartFromTheBestModelDownloaded() {
        val all = listOf(model("tiny.en", 77, true, true), model("tiny", 77, false, true), model("small.en", 488, true, true), model("small", 487, false, true))
        assertEquals("small", bestTranscriber(all, "es")?.id)
        assertEquals("tiny", bestTranscriber(all.map { if (it.id == "small") it.copy(downloaded = false) else it }, "es")?.id)
        assertEquals("small.en", bestTranscriber(all, "en")?.id)
        assertEquals("tiny.en", bestTranscriber(all.take(1), "es")?.id)
        assertEquals(null, bestTranscriber(all.map { it.copy(downloaded = false) }, "es"))
    }
}
