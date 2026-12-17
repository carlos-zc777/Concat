// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui

import app.concat.editor.ui.projects.linesOf
import app.concat.editor.ui.projects.wordsOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScriptTest {
    @Test
    fun aScriptIsReadSentenceBySentence() {
        val lines = linesOf("Hola. Hoy hablamos de las hormigas que cultivan hongos.\n\n¿Sabías que llevan millones de años haciéndolo? ¡Es verdad!\n---\n")
        assertEquals(listOf("Hola. Hoy hablamos de las hormigas que cultivan hongos.", "¿Sabías que llevan millones de años haciéndolo?", "¡Es verdad!"), lines.map { it.text })
        assertEquals(listOf(true, false, true), lines.map { it.ends })
    }

    @Test
    fun aVeryLongSentenceIsCutAndLosesNothing() {
        val long = (1..80).joinToString(" ") { if (it % 9 == 0) "palabra$it," else "palabra$it" } + "."
        val lines = linesOf(long)
        assertTrue(lines.size > 3 && lines.all { it.text.length <= 180 })
        assertEquals(long, lines.joinToString(" ") { it.text })
    }

    @Test
    fun wordsFillTheirLineInOrder() {
        val words = wordsOf("Hoy, hablamos de hormigas.", 2.0, 5.0)
        assertEquals(listOf("Hoy,", "hablamos", "de", "hormigas."), words.map { it.text })
        assertEquals(2.0, words.first().start, 1e-9)
        assertEquals(5.0, words.last().end, 1e-9)
        assertTrue(words.zipWithNext().all { (a, b) -> a.end <= b.start + 1e-9 && a.end > a.start })
    }
}
