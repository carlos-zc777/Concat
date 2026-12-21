// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui

import app.concat.editor.api.Clip
import app.concat.editor.api.ClipKind
import app.concat.editor.api.ProjectView
import app.concat.editor.api.Track
import app.concat.editor.ui.editor.canTranslate
import app.concat.editor.ui.editor.pacingOf
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PacingTest {
    private val tracks = listOf(Track("v", true, false), Track("t", true, false), Track("c", true, false, JSONObject()), Track("off", false, false))

    private fun clip(start: Double, duration: Double, kind: ClipKind = ClipKind.Video, track: String = "v", keys: Map<String, List<Double>> = emptyMap()) =
        Clip("$track$start", track, "m", "x", kind, start, duration, 0.0, 1.0, 1.0, null, keys = keys)

    private fun view(vararg clips: Clip, tall: Boolean = true) =
        ProjectView("p", if (tall) 1080 else 1920, if (tall) 1920 else 1080, 30, 1, false, false, emptyList(), tracks, clips.toList(), null)

    private fun stills(view: ProjectView) = pacingOf(view).filter { !it.opening }.map { it.start to it.end }

    @Test
    fun a_long_take_is_a_still_stretch() = assertEquals(listOf(0.0 to 20.0), stills(view(clip(0.0, 20.0))))

    @Test
    fun cuts_titles_and_zooms_break_it() {
        assertEquals(emptyList<Pair<Double, Double>>(), stills(view(clip(0.0, 7.0), clip(7.0, 7.0))))
        assertEquals(listOf(10.0 to 20.0), stills(view(clip(0.0, 20.0), clip(4.0, 6.0, ClipKind.Text, "t"))))
        assertEquals(emptyList<Pair<Double, Double>>(), stills(view(clip(0.0, 20.0, keys = mapOf("scale" to listOf(0.3, 0.65))))))
    }

    @Test
    fun captions_sound_and_hidden_lanes_do_not() {
        val captions = (0..9).map { clip(it * 2.0, 2.0, ClipKind.Text, "c") }.toTypedArray()
        assertEquals(listOf(0.0 to 20.0), stills(view(clip(0.0, 20.0), *captions, clip(5.0, 5.0, ClipKind.Audio, "t"), clip(5.0, 5.0, ClipKind.Image, "off"))))
    }

    @Test
    fun a_wide_video_is_given_longer() {
        assertEquals(emptyList<Pair<Double, Double>>(), stills(view(clip(0.0, 14.0), tall = false)))
        assertEquals(1, stills(view(clip(0.0, 16.0), tall = false)).size)
    }

    @Test
    fun a_short_is_told_when_nothing_is_written_at_the_start() {
        assertTrue(pacingOf(view(clip(0.0, 7.0))).single().opening)
        assertEquals(0, pacingOf(view(clip(0.0, 7.0), clip(0.0, 3.0, ClipKind.Text, "t"))).size)
        assertEquals(0, pacingOf(view(clip(0.0, 7.0), tall = false)).size)
        assertEquals(0, pacingOf(view()).size)
    }

    @Test
    fun only_the_models_that_learnt_to_translate_do() {
        assertTrue(canTranslate("small") && canTranslate("base"))
        assertFalse(canTranslate("small.en") || canTranslate("large-v3-turbo-q5_0"))
    }
}
