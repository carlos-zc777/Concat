// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui

import app.concat.editor.api.Clip
import app.concat.editor.api.ClipKind
import app.concat.editor.ui.editor.Follow
import app.concat.editor.ui.editor.followCuts
import org.junit.Assert.assertEquals
import org.junit.Test

class FollowCutsTest {
    private fun clip(id: String, start: Double, duration: Double, kind: ClipKind = ClipKind.Image) =
        Clip(id, "arriba", "file", id, kind, start, duration, 0.0, 1.0, 1.0, null)

    @Test
    fun aPictureOverTheWholeVideoEndsWithIt() {
        // 60 s of video, 17 s cut away in two stretches: the picture lasts 43 s.
        val follows = followCuts(listOf(10.0 to 20.0, 30.0 to 37.0), listOf(clip("foto", 0.0, 60.0)))
        assertEquals(listOf(Follow.TrimEnd("foto", 7.0), Follow.TrimEnd("foto", 10.0)), follows)
    }

    @Test
    fun whatWasOverACutGoesAndWhatCameAfterMovesUp() {
        val follows = followCuts(
            listOf(10.0 to 20.0),
            listOf(clip("antes", 2.0, 3.0), clip("dentro", 12.0, 5.0), clip("despues", 25.0, 4.0)),
        )
        assertEquals(listOf(Follow.Remove("dentro"), Follow.Move("despues", 15.0, "arriba")), follows)
    }

    @Test
    fun aClipThatEndsInACutIsShortenedAndOneThatBeginsInItStartsWhereItWas() {
        val follows = followCuts(listOf(10.0 to 20.0), listOf(clip("cola", 5.0, 10.0), clip("cabeza", 15.0, 10.0)))
        assertEquals(
            listOf(Follow.TrimEnd("cola", 5.0), Follow.TrimStart("cabeza", 5.0), Follow.Move("cabeza", 10.0, "arriba")),
            follows,
        )
    }

    @Test
    fun aPictureFromTheStartKeepsItsStartWhenTheVideoOpensWithAPause() {
        val follows = followCuts(listOf(0.0 to 1.2), listOf(clip("foto", 0.0, 10.0)))
        assertEquals(listOf(Follow.TrimStart("foto", 1.2), Follow.Move("foto", 0.0, "arriba")), follows)
    }

    @Test
    fun nothingCutChangesNothing() {
        assertEquals(emptyList<Follow>(), followCuts(emptyList(), listOf(clip("foto", 0.0, 60.0))))
    }

    @Test
    fun aSlimLeftoverGoesWithTheCut() {
        assertEquals(listOf(Follow.Remove("casi")), followCuts(listOf(10.0 to 20.0), listOf(clip("casi", 9.98, 5.0))))
    }
}
