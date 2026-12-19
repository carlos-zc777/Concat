// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui

import app.concat.editor.ui.editor.HeardWord
import app.concat.editor.ui.editor.emojiFor
import app.concat.editor.ui.editor.emojiPicks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EmojisTest {
    @Test
    fun aWordBringsItsEmojiWhateverItsAccentsOrMarks() {
        assertEquals("💰", emojiFor("Dinero,"))
        assertEquals("⚽", emojiFor("fútbol"))
        assertEquals("💥", emojiFor("explosiones"))
        assertEquals("🦖", emojiFor("dinosaurios"))
        assertNull(emojiFor("casamiento"))
        assertNull(emojiFor("y"))
    }

    @Test
    fun oneEveryFewSecondsNeverOnAFillerAndNotTheSameTwice() {
        val words = listOf(
            HeardWord(0.5, 0.8, "dinero"), HeardWord(1.0, 1.3, "fuego"), HeardWord(4.0, 4.3, "dinero"),
            HeardWord(8.0, 8.3, "miedo", filler = true), HeardWord(9.0, 9.3, "fuego"),
        )
        assertEquals(listOf(0.5 to "💰", 9.0 to "🔥"), emojiPicks(words).map { it.first.start to it.second })
    }
}
