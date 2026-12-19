// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui

import app.concat.editor.R
import app.concat.editor.api.Clip
import app.concat.editor.api.ClipBounds
import app.concat.editor.api.ClipKind
import app.concat.editor.api.ProjectView
import app.concat.editor.api.Track
import app.concat.editor.ui.editor.SHORT_LONGEST
import app.concat.editor.ui.editor.problemsOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportCheckTest {
    private val tracks = listOf(Track("abajo", visible = true, muted = false), Track("arriba", visible = true, muted = false))

    private fun clip(id: String, kind: ClipKind, start: Double, duration: Double, track: String = "abajo", offsetY: Double = 0.0, offsetX: Double = 0.0, volume: Double = 1.0) =
        Clip(id, track, "m", id, kind, start, duration, 0.0, volume, 1.0, null, offsetX = offsetX, offsetY = offsetY)

    private fun view(vararg clips: Clip, width: Int = 1080, height: Int = 1920) =
        ProjectView("p", width, height, 30, 1, false, false, emptyList(), tracks, clips.toList(), null)

    private fun whats(view: ProjectView, bounds: Map<String, ClipBounds> = emptyMap()) = problemsOf(view, bounds).map { it.what }

    /** A caption block a fifth of the frame wide and a twentieth high, centred on its clip. */
    private val block = ClipBounds(0.2, 0.05, 0.0, 0.0)

    @Test
    fun a_talk_with_its_captions_where_corte_puts_them_is_fine() {
        val talk = clip("v", ClipKind.Video, 0.0, 20.0)
        val caption = clip("t", ClipKind.Text, 0.0, 3.0, track = "arriba", offsetY = 0.35)
        assertEquals(emptyList<Int>(), whats(view(talk, caption), mapOf("t" to block)))
    }

    @Test
    fun a_text_at_the_very_bottom_of_a_tall_video_is_under_the_apps_once() {
        val talk = clip("v", ClipKind.Video, 0.0, 20.0)
        val low1 = clip("t1", ClipKind.Text, 0.0, 3.0, track = "arriba", offsetY = 0.44)
        val low2 = clip("t2", ClipKind.Text, 3.0, 3.0, track = "arriba", offsetY = 0.44)
        val said = whats(view(talk, low1, low2), mapOf("t1" to block, "t2" to block))
        assertEquals(1, said.count { it == R.string.phoneCheck_underApps })
    }

    @Test
    fun a_wide_video_has_no_apps_over_it() {
        val talk = clip("v", ClipKind.Video, 0.0, 20.0)
        val low = clip("t", ClipKind.Text, 0.0, 3.0, track = "arriba", offsetY = 0.44)
        assertFalse(R.string.phoneCheck_underApps in whats(view(talk, low, width = 1920, height = 1080), mapOf("t" to block)))
    }

    @Test
    fun a_tall_video_over_three_minutes_is_not_a_short() {
        val long = clip("v", ClipKind.Video, 0.0, SHORT_LONGEST + 20)
        val caption = clip("t", ClipKind.Text, 0.0, 3.0, track = "arriba")
        val problems = problemsOf(view(long, caption), emptyMap())
        assertTrue(problems.any { it.what == R.string.phoneCheck_long && it.at == SHORT_LONGEST })
        assertFalse(R.string.phoneCheck_long in whats(view(long, caption, width = 1920, height = 1080)))
    }

    @Test
    fun pictures_with_no_sound_at_all_are_said() {
        val photo = clip("f", ClipKind.Image, 0.0, 10.0)
        assertEquals(listOf(R.string.phoneCheck_silent), whats(view(photo)))
        val muted = clip("v", ClipKind.Video, 0.0, 10.0, volume = 0.0)
        assertEquals(listOf(R.string.phoneCheck_silent), whats(view(muted)))
    }

    @Test
    fun talk_with_no_captions_is_said_but_a_short_clip_is_not() {
        assertEquals(listOf(R.string.phoneCheck_noCaptions), whats(view(clip("v", ClipKind.Video, 0.0, 30.0))))
        assertEquals(emptyList<Int>(), whats(view(clip("v", ClipKind.Video, 0.0, 4.0))))
    }
}
