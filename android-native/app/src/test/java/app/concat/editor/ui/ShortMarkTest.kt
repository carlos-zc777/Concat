// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui

import app.concat.editor.api.Peaks
import app.concat.editor.ui.editor.quietMoment
import org.junit.Assert.assertEquals
import org.junit.Test

class ShortMarkTest {
    /** Twenty levels a second: loud everywhere but a pause from 2.0 to 2.3 s. */
    private val talk = FloatArray(100) { if (it in 40..45) 0.02f else 0.6f }
    private val peaks = Peaks(FloatArray(100) { -talk[it] / 2 }, FloatArray(100) { talk[it] / 2 }, 20f)

    @Test
    fun aMarkInAWordMovesToTheNearestPause() {
        // 2.6 s is in a word; the pause's nearest level is at 2.25 s.
        assertEquals(2.275, quietMoment(peaks, 2.6, 0.6), 1e-6)
        assertEquals(2.025, quietMoment(peaks, 1.6, 0.6), 1e-6)
    }

    @Test
    fun aMarkInAPauseStaysWhereItIs() {
        assertEquals(2.1, quietMoment(peaks, 2.1, 0.6), 1e-6)
    }

    @Test
    fun withNoPauseNearAndNoSoundTheMarkStays() {
        // The quietest near 4.0 s is as loud as 4.0 s itself.
        assertEquals(4.0, quietMoment(peaks, 4.0, 0.6), 1e-6)
        assertEquals(1.0, quietMoment(Peaks(FloatArray(0), FloatArray(0), 20f), 1.0, 0.6), 1e-6)
    }
}
