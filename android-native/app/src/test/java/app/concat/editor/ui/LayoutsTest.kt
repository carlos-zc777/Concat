// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui

import app.concat.editor.ui.editor.PanePlace
import app.concat.editor.ui.editor.REACTION_SIZE
import app.concat.editor.ui.editor.cropTo
import app.concat.editor.ui.editor.reactionPlacement
import app.concat.editor.ui.editor.splitPlacements
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LayoutsTest {
    /** Where the engine draws [at] in a frame: left, top, right, bottom in pixels. What is left of the crop is fitted whole, then scaled. */
    private fun drawn(size: Pair<Int, Int>, at: PanePlace, w: Int, h: Int): List<Double> {
        val cw = size.first * (1 - at.left - at.right)
        val ch = size.second * (1 - at.top - at.bottom)
        val fit = minOf(w / cw, h / ch) * at.scale
        val (x, y) = w * (0.5 + at.offsetX) to h * (0.5 + at.offsetY)
        return listOf(x - cw * fit / 2, y - ch * fit / 2, x + cw * fit / 2, y + ch * fit / 2)
    }

    private fun same(want: List<Double>, got: List<Double>) = want.zip(got).forEach { (a, b) -> assertEquals(a, b, 0.01) }

    @Test
    fun the_halves_of_a_tall_frame_are_covered_whole_whatever_the_videos_shapes() {
        for (first in listOf(1920 to 1080, 1080 to 1920, 1000 to 1000)) for (second in listOf(1920 to 1080, 720 to 1280)) {
            val (a, b) = splitPlacements(1080, 1920, first, second)
            same(listOf(0.0, 0.0, 1080.0, 960.0), drawn(first, a, 1080, 1920))
            same(listOf(0.0, 960.0, 1080.0, 1920.0), drawn(second, b, 1080, 1920))
        }
    }

    @Test
    fun a_wide_frame_splits_side_by_side() {
        val (a, b) = splitPlacements(1920, 1080, 1080 to 1920, 1920 to 1080)
        same(listOf(0.0, 0.0, 960.0, 1080.0), drawn(1080 to 1920, a, 1920, 1080))
        same(listOf(960.0, 0.0, 1920.0, 1080.0), drawn(1920 to 1080, b, 1920, 1080))
    }

    @Test
    fun the_face_is_a_square_inside_the_top_left_corner() {
        for ((w, h) in listOf(1080 to 1920, 1920 to 1080, 1080 to 1080)) for (face in listOf(1080 to 1920, 1920 to 1080)) {
            val (left, top, right, bottom) = drawn(face, reactionPlacement(w, h, face), w, h)
            assertEquals(right - left, bottom - top, 0.01)
            assertEquals(1080 * REACTION_SIZE, right - left, 0.01)
            assertTrue(left > 0 && top > 0 && right < w && bottom < h)
        }
    }

    @Test
    fun a_file_of_unknown_size_is_not_cropped() = assertEquals(PanePlace(), cropTo(0, 0, 1.0))
}
