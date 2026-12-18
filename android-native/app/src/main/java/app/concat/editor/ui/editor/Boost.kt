// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui.editor

import app.concat.editor.api.Clip
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

// What keeps people watching, worked out from what the video says and plays:
// zooms by the phrase, a hook at the start, cuts on the music's beats, words
// covered, chapters. Only arithmetic here; BoostViewModel does the edits.

/** One word heard, in seconds on the timeline. */
data class HeardWord(val start: Double, val end: Double, val text: String, val filler: Boolean = false)

/** One sentence heard, in seconds on the timeline. */
data class Sentence(val start: Double, val end: Double, val text: String)

// -- zoom --

enum class ZoomStyle { Soft, Punch }

/** How far a zoom goes in: a little, so it is felt more than seen. */
internal const val SOFT_ZOOM = 1.08
internal const val PUNCH_ZOOM = 1.15

/**
 * Stretches of speech (seconds on the timeline) as phrases: one runs on
 * while it is shorter than [least] or the gap is under [gap], and ends at
 * any gap once it reaches [most]. A short last one joins the one before.
 */
internal fun phrasesOf(speech: List<Pair<Double, Double>>, least: Double = 2.0, most: Double = 8.0, gap: Double = 0.2): List<Pair<Double, Double>> {
    val out = ArrayList<Pair<Double, Double>>()
    for ((start, end) in speech.filter { it.second > it.first }.sortedBy { it.first }) {
        val last = out.lastOrNull()
        val pause = if (last == null) Double.MAX_VALUE else start - last.second
        val length = if (last == null) 0.0 else last.second - last.first
        val apart = (pause >= gap && length >= least) || (length >= most && pause >= 0.05)
        if (last == null || apart) out += start to end else out[out.lastIndex] = last.first to maxOf(last.second, end)
    }
    if (out.size > 1 && out.last().let { it.second - it.first } < least) {
        val tail = out.removeAt(out.lastIndex)
        out[out.lastIndex] = out.last().first to tail.second
    }
    return out
}

/**
 * The zoom over time as points `(seconds on the timeline, times the clip's
 * own size)`, straight between them. Soft goes in over one phrase and out
 * over the next; Punch is near or not, changing in the pause between two
 * phrases, in one frame.
 */
internal fun zoomCurve(phrases: List<Pair<Double, Double>>, style: ZoomStyle, frame: Double): List<Pair<Double, Double>> {
    if (phrases.isEmpty()) return emptyList()
    val out = ArrayList<Pair<Double, Double>>()
    when (style) {
        ZoomStyle.Soft -> phrases.forEachIndexed { index, (start, end) ->
            val (from, to) = if (index % 2 == 0) 1.0 to SOFT_ZOOM else SOFT_ZOOM to 1.0
            if (end - start >= frame * 2) {
                out += start to from
                out += end to to
            }
        }
        ZoomStyle.Punch -> {
            fun level(index: Int) = if (index % 2 == 0) 1.0 else PUNCH_ZOOM
            out += phrases[0].first to level(0)
            for (index in 1 until phrases.size) {
                val cut = (phrases[index - 1].second + phrases[index].first) / 2
                if (cut - frame > out.last().first) out += cut - frame to level(index - 1)
                out += cut to level(index)
            }
            out += phrases.last().second to level(phrases.lastIndex)
        }
    }
    // Strictly later each time, so no two keys fall on one instant.
    return out.fold(ArrayList<Pair<Double, Double>>()) { kept, point ->
        if (kept.isEmpty() || point.first > kept.last().first + 1e-6) kept += point
        kept
    }
}

/** The curve's value at [time]: held before the first point and after the last. */
internal fun curveAt(curve: List<Pair<Double, Double>>, time: Double): Double {
    if (curve.isEmpty()) return 1.0
    if (time <= curve.first().first) return curve.first().second
    if (time >= curve.last().first) return curve.last().second
    val after = curve.indexOfFirst { it.first >= time }
    val (t0, v0) = curve[after - 1]
    val (t1, v1) = curve[after]
    return if (t1 - t0 < 1e-9) v1 else v0 + (v1 - v0) * (time - t0) / (t1 - t0)
}

/** [curve] as keys on [clip]: `(0..1 into the clip, times its size)`, its first and last instant always among them. */
internal fun keysOn(clip: Clip, curve: List<Pair<Double, Double>>): List<Pair<Double, Double>> {
    if (clip.duration <= 0 || curve.isEmpty()) return emptyList()
    val inside = curve.filter { it.first > clip.start && it.first < clip.end }
    val points = listOf(clip.start to curveAt(curve, clip.start)) + inside + listOf(clip.end to curveAt(curve, clip.end))
    // Within a clip, keys closer than a thousandth would be one.
    return points.map { ((it.first - clip.start) / clip.duration).coerceIn(0.0, 1.0) to it.second }
        .fold(ArrayList<Pair<Double, Double>>()) { kept, key ->
            if (kept.isEmpty() || key.first > kept.last().first + 1e-3) kept += key
            kept
        }
}

// -- beats --

/**
 * The beats of a song from its loudness ([level], [rate] values a second):
 * where it gets louder all at once, the tempo that repeats most between 70
 * and 180 beats a minute, and the beats on it, each moved to the nearest
 * onset. Seconds into the file, and the beats a minute; empty when there is
 * no steady beat.
 */
internal fun beatsOf(level: FloatArray, rate: Double): Pair<List<Double>, Double> {
    val count = level.size
    if (count < rate * 4 || rate <= 0) return emptyList<Double>() to 0.0
    // Onset: how much louder than just before.
    val onset = DoubleArray(count)
    for (i in 3 until count) {
        val before = (level[i - 1] + level[i - 2] + level[i - 3]) / 3.0
        onset[i] = maxOf(0.0, level[i] - before)
    }
    val mean = onset.average()
    if (mean <= 1e-9) return emptyList<Double>() to 0.0
    // The lag whose onsets line up most, weighted towards 120 a minute.
    val shortest = (rate * 60 / 180).roundToInt().coerceAtLeast(1)
    val longest = (rate * 60 / 70).roundToInt()
    var best = -1
    var bestScore = 0.0
    var total = 0.0
    var lags = 0
    for (lag in shortest..longest) {
        var sum = 0.0
        for (i in lag until count) sum += onset[i] * onset[i - lag]
        sum /= (count - lag)
        val bpm = 60 * rate / lag
        val weight = 1.0 - 0.3 * abs(kotlin.math.ln(bpm / 120.0))
        val score = sum * weight
        total += score
        lags++
        if (score > bestScore) {
            bestScore = score
            best = lag
        }
    }
    // A song with no beat lines up about as well at every lag.
    if (best < 0 || bestScore < 1.2 * total / lags) return emptyList<Double>() to 0.0
    // Where on that lag the onsets fall most.
    var phase = 0
    var phaseScore = -1.0
    for (p in 0 until best) {
        var sum = 0.0
        var i = p
        while (i < count) {
            sum += onset[i]
            i += best
        }
        if (sum > phaseScore) {
            phaseScore = sum
            phase = p
        }
    }
    val reach = maxOf(1, best / 8)
    val beats = ArrayList<Double>()
    var i = phase
    while (i < count) {
        val from = maxOf(0, i - reach)
        val to = minOf(count - 1, i + reach)
        val peak = (from..to).maxBy { onset[it] }
        beats += (if (onset[peak] > mean) peak else i) / rate
        i += best
    }
    return beats to 60 * rate / best
}

/**
 * How much each of [clips] (one lane's pictures, in order) grows or shrinks
 * so it ends on one of [beats] (seconds on the timeline): a photo lasts
 * [every] beats, a video ends on the beat nearest its own end that its file
 * reaches ([longest] says how long it can be). Each change moves the ones
 * after it, which is counted. Clips past the last beat stay as they are.
 */
internal fun beatTrims(clips: List<Clip>, beats: List<Double>, every: Int, longest: (Clip) -> Double): List<Pair<String, Double>> {
    if (beats.size < 2) return emptyList()
    val out = ArrayList<Pair<String, Double>>()
    var moved = 0.0
    for (clip in clips.sortedBy { it.start }) {
        val start = clip.start + moved
        val end = start + clip.duration
        val shortest = start + 0.3
        val target = if (clip.kind == app.concat.editor.api.ClipKind.Image) {
            val first = beats.indexOfFirst { it > shortest }
            if (first < 0) null else beats.getOrNull(first + every - 1) ?: beats.last().takeIf { it > shortest }
        } else {
            val most = start + longest(clip)
            beats.filter { it > shortest && it <= most + 1e-6 }.minByOrNull { abs(it - end) }
        } ?: break
        val change = target - end
        if (abs(change) > 1e-3) out += clip.id to change
        moved += change
    }
    return out
}

// -- the hook --

private val HOOK_WORDS = setOf(
    "nadie", "nunca", "secreto", "error", "errores", "como", "porque", "truco", "trucos", "increible", "verdad", "mejor", "peor",
    "jamas", "nadie", "todos", "dinero", "gratis", "facil", "rapido", "real", "imposible", "cuidado", "sabias", "descubri",
    "nobody", "never", "secret", "mistake", "mistakes", "how", "why", "trick", "truth", "best", "worst", "everyone", "free",
    "easy", "fast", "impossible", "careful", "know", "discovered", "stop",
)

/** A word for comparing: lower case, no accents, no marks around it. */
internal fun plain(word: String): String =
    Normalizer.normalize(word.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(Regex("\\p{M}"), "").replace(Regex("[^\\p{L}\\p{N}']"), "")

/** [words] put back into sentences, at the marks that end them or a pause of [pause] seconds. */
internal fun sentencesOf(words: List<HeardWord>, pause: Double = 0.7): List<Sentence> {
    val out = ArrayList<Sentence>()
    var open = ArrayList<HeardWord>()
    fun close() {
        if (open.isEmpty()) return
        val text = open.joinToString(" ") { it.text.trim() }.replace(Regex("\\s+"), " ").trim()
        if (text.isNotEmpty()) out += Sentence(open.first().start, open.last().end, text)
        open = ArrayList()
    }
    for (word in words.sortedBy { it.start }) {
        val last = open.lastOrNull()
        if (last != null && word.start - last.end >= pause) close()
        open += word
        if (word.text.trim().let { it.endsWith(".") || it.endsWith("?") || it.endsWith("!") || it.endsWith("…") }) close()
    }
    close()
    return out
}

/** A line for the screen: no closing period, first letter up, at most [most] characters on whole words. */
internal fun hookLine(text: String, most: Int = 60): String {
    var line = text.trim().trimEnd('.', ',', ';', ':', '…').trim()
    if (line.length > most) {
        line = line.take(most).substringBeforeLast(' ').trimEnd(',', ';', ':') + "…"
    }
    return line.replaceFirstChar { it.titlecase(Locale.ROOT) }
}

/**
 * Up to [count] sentences that would hold someone at the start: questions,
 * numbers and strong words count, a length that reads in three seconds,
 * early in the video better than late. Fillers do not count as words.
 */
internal fun hookPicks(sentences: List<Sentence>, count: Int = 3): List<String> {
    if (sentences.isEmpty()) return emptyList()
    val end = sentences.maxOf { it.end }.coerceAtLeast(1.0)
    return sentences.map { sentence ->
        val words = sentence.text.split(Regex("\\s+")).map(::plain).filter { it.isNotEmpty() }
        var score = 0.0
        if (words.size in 4..14) score += 3 else if (words.size in 2..20) score += 1 else score -= 3
        if (sentence.text.contains('?') || sentence.text.contains('¿')) score += 3
        if (sentence.text.any { it.isDigit() }) score += 2
        score += 1.5 * words.count { it in HOOK_WORDS }.coerceAtMost(2)
        score += 1.0 - sentence.start / end
        sentence to score
    }.sortedByDescending { it.second }.map { hookLine(it.first.text) }.distinct().take(count)
}

// -- covering words --

/** Words that are covered when asked for common swearing, Spanish and English. */
internal val SWEARING = listOf(
    "mierda", "puta", "puto", "putas", "putos", "pendejo", "pendeja", "pendejos", "cabron", "cabrona", "cabrones", "verga", "chingar",
    "chingada", "chingado", "chingue", "chinga", "joder", "jodido", "jodida", "culero", "culera", "maricon", "hijueputa",
    "hijoputa", "carajo", "pinche", "mamada", "mamadas", "malparido", "gonorrea", "hostia", "gilipollas", "cojones",
    "fuck", "fucking", "fucked", "motherfucker", "shit", "bullshit", "bitch", "asshole", "bastard", "dick", "pussy", "cunt",
).map(::plain).toSet()

/** The words asked for, from what the person wrote: commas or spaces between them. */
internal fun wordsAsked(written: String, common: Boolean): Set<String> =
    written.split(Regex("[,;\\n]+|\\s+")).map(::plain).filter { it.isNotEmpty() }.toSet() + if (common) SWEARING else emptySet()

/** Which of [words] to cover: each the same as one asked for, or one asked for with an ending ("putas" for "puta", "fucking" for "fuck"). */
internal fun coveredWords(words: List<HeardWord>, asked: Set<String>): List<HeardWord> {
    if (asked.isEmpty()) return emptyList()
    return words.filter { word ->
        val heard = plain(word.text)
        heard.isNotEmpty() && asked.any { it == heard || (it.length >= 4 && heard.startsWith(it) && heard.length - it.length <= 3) }
    }
}

/**
 * The volume keys that make [clip] silent from [from] to [to] (seconds on
 * the timeline) and leave it at [volume] around: `(0..1 into it, volume)`,
 * a short ramp each side so it does not click.
 */
internal fun silenceKeys(clip: Clip, stretches: List<Pair<Double, Double>>, volume: Double, ramp: Double = 0.02): List<Pair<Double, Double>> {
    if (clip.duration <= 0) return emptyList()
    val out = ArrayList<Pair<Double, Double>>()
    for ((from, to) in stretches.sortedBy { it.first }) {
        val a = maxOf(clip.start, from)
        val b = minOf(clip.end, to)
        if (b <= a) continue
        fun at(time: Double) = ((time - clip.start) / clip.duration).coerceIn(0.0, 1.0)
        if (a - ramp > clip.start) out += at(a - ramp) to volume
        out += at(a) to 0.0
        out += at(b) to 0.0
        if (b + ramp < clip.end) out += at(b + ramp) to volume
    }
    return out.sortedBy { it.first }.fold(ArrayList<Pair<Double, Double>>()) { kept, key ->
        // Two stretches close together: the louder key between them gives way.
        if (kept.isNotEmpty() && key.first <= kept.last().first + 1e-4) {
            if (key.second < kept.last().second) kept[kept.lastIndex] = kept.last().first to key.second
        } else {
            kept += key
        }
        kept
    }
}

/** A beep at 1 kHz over each of [stretches] and silence between, mono 16-bit at [rate], [length] seconds long: a WAV file's bytes. */
internal fun beepWav(stretches: List<Pair<Double, Double>>, length: Double, rate: Int = 16_000): ByteArray {
    val samples = (length * rate).toInt().coerceAtLeast(1)
    val data = ShortArray(samples)
    val fade = (0.005 * rate).toInt().coerceAtLeast(1)
    for ((from, to) in stretches) {
        val a = (from * rate).toInt().coerceIn(0, samples)
        val b = (to * rate).toInt().coerceIn(0, samples)
        for (i in a until b) {
            val edge = minOf(i - a, b - 1 - i, fade).toDouble() / fade
            data[i] = (0.35 * edge * Short.MAX_VALUE * kotlin.math.sin(2 * Math.PI * 1000.0 * (i - a) / rate)).toInt().toShort()
        }
    }
    val bytes = java.nio.ByteBuffer.allocate(44 + samples * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
    bytes.put("RIFF".toByteArray()).putInt(36 + samples * 2).put("WAVE".toByteArray())
    bytes.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
    bytes.put("data".toByteArray()).putInt(samples * 2)
    for (sample in data) bytes.putShort(sample)
    return bytes.array()
}

// -- chapters --

/** A chapter: where it starts on the timeline, and its name. */
data class Chapter(val start: Double, val title: String)

/** YouTube's rule: at least three chapters, each at least ten seconds. */
internal const val CHAPTER_LEAST = 10.0

/** `0:00`, `1:05`, `1:02:03`: how YouTube reads a chapter's time. */
internal fun chapterTime(seconds: Double): String {
    val whole = seconds.coerceAtLeast(0.0).toInt()
    val h = whole / 3600
    val m = whole / 60 % 60
    val s = whole % 60
    return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s) else String.format(Locale.ROOT, "%d:%02d", m, s)
}

/** A chapter's name from its first words: no fillers, at most [most] words. */
internal fun chapterName(words: List<HeardWord>, most: Int = 6): String? {
    val said = words.filter { !it.filler }.map { it.text.trim().trim(',', '.', ';', ':', '¿', '?', '¡', '!', '"', '…') }.filter { it.isNotEmpty() }
    if (said.isEmpty()) return null
    return said.take(most).joinToString(" ").replaceFirstChar { it.titlecase(Locale.ROOT) }
}

/**
 * Chapters for a video [length] seconds long from what is said in it: about
 * one a minute (three to eight), each starting where a sentence starts after
 * the longest pause near where it would fall, never closer than ten seconds
 * to another or the end. [unnamed] names one where nothing is said. Empty
 * when the video is too short for three.
 */
internal fun chaptersOf(words: List<HeardWord>, length: Double, unnamed: (Int) -> String): List<Chapter> {
    if (length < CHAPTER_LEAST * 3) return emptyList()
    val count = (length / 60).roundToInt().coerceIn(3, 8)
    val sorted = words.sortedBy { it.start }
    // Each place a chapter could start: a word after a pause, a sentence's start worth more.
    val places = sorted.indices.drop(1).map { i ->
        val before = sorted[i - 1]
        val pause = sorted[i].start - before.end
        val ends = before.text.trim().let { it.endsWith(".") || it.endsWith("?") || it.endsWith("!") }
        sorted[i].start to pause + if (ends) 0.5 else 0.0
    }
    val starts = arrayListOf(0.0)
    for (k in 1 until count) {
        val ideal = length * k / count
        val reach = length / count / 2
        val pick = places.filter { (at, _) -> abs(at - ideal) <= reach && at - starts.last() >= CHAPTER_LEAST && length - at >= CHAPTER_LEAST }
            .maxByOrNull { (at, score) -> score - 0.01 * abs(at - ideal) }?.first
            ?: ideal.takeIf { it - starts.last() >= CHAPTER_LEAST && length - it >= CHAPTER_LEAST }
            ?: continue
        starts += pick
    }
    if (starts.size < 3) return emptyList()
    return starts.mapIndexed { index, start ->
        val end = starts.getOrNull(index + 1) ?: length
        val inside = sorted.filter { it.start >= start - 0.05 && it.start < end }
        Chapter(start, chapterName(inside) ?: unnamed(index + 1))
    }
}

/** The chapters as YouTube reads them in a description, a line each. */
internal fun chapterLines(chapters: List<Chapter>): String = chapters.joinToString("\n") { "${chapterTime(it.start)} ${it.title}" }

/** [description] with its chapter lines (any line starting with a time) put back as [chapters], at the end. */
internal fun withChapters(description: String, chapters: List<Chapter>): String {
    val kept = description.lines().filterNot { Regex("^\\s*\\d{1,2}:\\d{2}(:\\d{2})?\\s").containsMatchIn(it) }
        .joinToString("\n").trimEnd()
    val lines = chapterLines(chapters)
    return if (kept.isEmpty()) lines else "$kept\n\n$lines"
}
