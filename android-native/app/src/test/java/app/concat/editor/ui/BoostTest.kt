// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui

import app.concat.editor.api.Clip
import app.concat.editor.api.ClipKind
import app.concat.editor.ui.editor.HeardWord
import app.concat.editor.ui.editor.PUNCH_ZOOM
import app.concat.editor.ui.editor.SOFT_ZOOM
import app.concat.editor.ui.editor.Sentence
import app.concat.editor.ui.editor.ZoomStyle
import app.concat.editor.ui.editor.beatTrims
import app.concat.editor.ui.editor.beatsOf
import app.concat.editor.ui.editor.beepWav
import app.concat.editor.ui.editor.chapterTime
import app.concat.editor.ui.editor.chaptersOf
import app.concat.editor.ui.editor.coveredWords
import app.concat.editor.ui.editor.curveAt
import app.concat.editor.ui.editor.hookLine
import app.concat.editor.ui.editor.hookPicks
import app.concat.editor.ui.editor.keysOn
import app.concat.editor.ui.editor.phrasesOf
import app.concat.editor.ui.editor.sentencesOf
import app.concat.editor.ui.editor.silenceKeys
import app.concat.editor.ui.editor.withChapters
import app.concat.editor.ui.editor.wordsAsked
import app.concat.editor.ui.editor.zoomCurve
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class BoostTest {
    private fun clip(id: String, start: Double, duration: Double, kind: ClipKind = ClipKind.Video, volume: Double = 1.0) =
        Clip(id, "lane", "file", id, kind, start, duration, 0.0, volume, 1.0, null)

    // -- zoom --

    @Test
    fun shortStretchesJoinIntoPhrasesAndLongPausesPartThem() {
        val speech = listOf(0.0 to 1.0, 1.1 to 2.5, 3.0 to 5.0, 5.5 to 6.0)
        // 0-2.5 is one (the first is short); 3-6 the next (the last is short and joins it).
        assertEquals(listOf(0.0 to 2.5, 3.0 to 6.0), phrasesOf(speech))
    }

    @Test
    fun aLongRunWithTinyGapsIsStillCutIntoPhrases() {
        // A cleaned video: speech every 3 s with 0.1 s between.
        val speech = (0 until 10).map { it * 3.1 to it * 3.1 + 3.0 }
        val phrases = phrasesOf(speech)
        assertTrue(phrases.size >= 3)
        assertTrue(phrases.all { it.second - it.first <= 3.0 * 4 })
    }

    @Test
    fun aSoftZoomGoesInOverOnePhraseAndOutOverTheNext() {
        val curve = zoomCurve(listOf(0.0 to 3.0, 4.0 to 7.0), ZoomStyle.Soft, 1 / 30.0)
        assertEquals(listOf(0.0 to 1.0, 3.0 to SOFT_ZOOM, 4.0 to SOFT_ZOOM, 7.0 to 1.0), curve)
        assertEquals((1.0 + SOFT_ZOOM) / 2, curveAt(curve, 1.5), 1e-9)
    }

    @Test
    fun aPunchZoomChangesInOneFrameInThePause() {
        val frame = 1 / 30.0
        val curve = zoomCurve(listOf(0.0 to 3.0, 4.0 to 7.0, 8.0 to 9.0), ZoomStyle.Punch, frame)
        assertEquals(1.0, curveAt(curve, 3.4), 1e-9)
        assertEquals(PUNCH_ZOOM, curveAt(curve, 3.5), 1e-9)
        assertEquals(PUNCH_ZOOM, curveAt(curve, 7.0), 1e-9)
        assertEquals(1.0, curveAt(curve, 8.5), 1e-9)
        assertTrue(curve.zipWithNext().all { (a, b) -> b.first > a.first })
    }

    @Test
    fun keysOnAClipCoverItsEdgesAndOnlyWhatIsInIt() {
        val curve = listOf(0.0 to 1.0, 3.0 to 1.2, 4.0 to 1.2, 7.0 to 1.0)
        val keys = keysOn(clip("a", 2.0, 4.0), curve)
        assertEquals(0.0, keys.first().first, 1e-9)
        assertEquals(1.0 + 0.2 * 2 / 3, keys.first().second, 1e-9)
        assertEquals(1.0, keys.last().first, 1e-9)
        assertEquals(1.0 + 0.2 * 1 / 3, keys.last().second, 1e-9)
        assertEquals(4, keys.size)
    }

    // -- beats --

    @Test
    fun aSteadyBeatIsFoundWithItsTempo() {
        // 120 a minute at 100 levels a second: a hit every 50, starting at 13.
        val rate = 100.0
        val level = FloatArray(1500) { i -> if ((i - 13) % 50 in 0..3 && i >= 13) 1f else 0.05f }
        val (beats, bpm) = beatsOf(level, rate)
        assertEquals(120.0, bpm, 1.0)
        assertTrue(beats.size >= 25)
        assertTrue(beats.all { beat -> abs(((beat * rate - 13) % 50 + 50) % 50) <= 3 || abs(((beat * rate - 13) % 50 + 50) % 50 - 50) <= 3 })
    }

    @Test
    fun noiseWithoutABeatFindsNone() {
        val random = java.util.Random(7)
        val level = FloatArray(1500) { 0.3f + 0.01f * random.nextFloat() }
        assertTrue(beatsOf(level, 100.0).first.isEmpty())
    }

    @Test
    fun photosLastSomeBeatsAndVideosEndOnTheNearestBeatTheyReach() {
        val beats = (0..40).map { it * 0.5 }
        val photo = clip("p", 0.0, 3.0, ClipKind.Image)
        val video = clip("v", 3.0, 2.2)
        val trims = beatTrims(listOf(photo, video), beats, every = 2) { it.duration + 0.1 }
        // The photo ends on its second beat after the start: 1.0 s; the video then starts at 1.0
        // and ends at 3.2, its nearest beat within reach being 3.0.
        assertEquals(listOf("p" to -2.0, "v" to -0.2), trims.map { it.first to Math.round(it.second * 1000) / 1000.0 })
    }

    // -- the hook --

    @Test
    fun wordsAreGroupedIntoSentences() {
        val words = listOf(HeardWord(0.0, 0.3, " Hola."), HeardWord(0.5, 0.8, " ¿Sabías"), HeardWord(0.9, 1.2, " esto?"), HeardWord(3.0, 3.2, " Bien"))
        assertEquals(listOf("Hola.", "¿Sabías esto?", "Bien"), sentencesOf(words).map { it.text })
    }

    @Test
    fun aQuestionWithAStrongWordMakesTheBestHook() {
        val picks = hookPicks(
            listOf(
                Sentence(0.0, 2.0, "Hola a todos y bienvenidos al canal."),
                Sentence(2.0, 5.0, "¿Sabías que nadie usa este truco para editar?"),
                Sentence(5.0, 6.0, "Bueno."),
            ),
        )
        assertEquals("¿Sabías que nadie usa este truco para editar?", picks.first())
    }

    @Test
    fun aLongLineIsCutOnAWord() {
        val line = hookLine("esta es una frase muy larga que no cabe en tres segundos de pantalla porque sigue y sigue.", 40)
        assertTrue(line.length <= 41)
        assertTrue(line.startsWith("Esta"))
        assertTrue(line.endsWith("…"))
    }

    // -- covering words --

    @Test
    fun askedWordsAreFoundWithAccentsMarksAndEndings() {
        val words = listOf(HeardWord(1.0, 1.3, " Qué"), HeardWord(1.4, 1.8, " mierda,"), HeardWord(2.0, 2.4, " fucking"), HeardWord(3.0, 3.3, " mi"))
        val hit = coveredWords(words, wordsAsked("", common = true))
        assertEquals(listOf(" mierda,", " fucking"), hit.map { it.text })
        assertEquals(listOf(" Qué"), coveredWords(words, wordsAsked("que", common = false)).map { it.text })
    }

    @Test
    fun aCoveredWordIsSilentWithAShortRampEachSide() {
        val keys = silenceKeys(clip("a", 0.0, 10.0, volume = 0.8), listOf(2.0 to 3.0), 0.8)
        assertEquals(listOf(0.198 to 0.8, 0.2 to 0.0, 0.3 to 0.0, 0.302 to 0.8), keys.map { Math.round(it.first * 1000) / 1000.0 to it.second })
    }

    @Test
    fun aBeepFileHasTheRightLengthAndHeader() {
        val wav = beepWav(listOf(0.5 to 0.7), 1.0, 16_000)
        assertEquals(44 + 16_000 * 2, wav.size)
        assertEquals("RIFF", String(wav, 0, 4))
        assertEquals("WAVE", String(wav, 8, 4))
        // Silent before the beep, sounding in it.
        assertEquals(0, wav[44 + 100 * 2].toInt())
        assertTrue((44 + 8_404 * 2).let { i -> wav[i].toInt() != 0 || wav[i + 1].toInt() != 0 })
    }

    // -- chapters --

    @Test
    fun chaptersStartAtZeroAreTenSecondsApartAndUseTheFirstWords() {
        // Three minutes, a sentence every 5 s, a long pause before 61 and 122.
        val words = (0 until 36).flatMap { n ->
            val at = n * 5.0 + if (n >= 12) 1.0 else 0.0
            listOf(HeardWord(at, at + 0.4, " Tema"), HeardWord(at + 0.5, at + 0.9, " $n."))
        }
        val chapters = chaptersOf(words, 182.0) { "Parte $it" }
        assertEquals(3, chapters.size)
        assertEquals(0.0, chapters[0].start, 1e-9)
        assertTrue(chapters.zipWithNext().all { (a, b) -> b.start - a.start >= 10.0 })
        assertEquals("Tema 0 Tema 1 Tema 2", chapters[0].title)
        assertEquals("1:01", chapterTime(chapters[1].start))
    }

    @Test
    fun aShortVideoHasNoChapters() {
        assertTrue(chaptersOf(emptyList(), 25.0) { "Parte $it" }.isEmpty())
    }

    @Test
    fun chaptersReplaceTheOldOnesInADescription() {
        val before = "Mi video.\n\n0:00 Viejo\n1:00 Otro"
        val after = withChapters(before, listOf(app.concat.editor.ui.editor.Chapter(0.0, "Nuevo"), app.concat.editor.ui.editor.Chapter(75.0, "Fin")))
        assertEquals("Mi video.\n\n0:00 Nuevo\n1:15 Fin", after)
        assertEquals("1:02:03", chapterTime(3723.0))
    }
}
