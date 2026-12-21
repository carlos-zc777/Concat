// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui.editor

/**
 * One caption line heard over a whole lane: its words, in seconds on the
 * timeline. A lane cut into pieces is heard as one sound (`fillers.find`
 * `then`), so a cleaned video gets captions from beginning to end.
 */
data class LaneLine(val start: Double, val end: Double, val text: String, val words: List<HeardWord>)

/**
 * [words] as caption lines: a line ends at a pause of [pause] seconds, at the
 * end of a sentence, or once it has run [longest] seconds; the style lays
 * each line's words on screen afresh, so these only keep ideas together.
 */
internal fun laneLines(words: List<HeardWord>, pause: Double = 0.7, longest: Double = 6.0): List<LaneLine> {
    val out = ArrayList<LaneLine>()
    var open = ArrayList<HeardWord>()
    fun close() {
        val said = open.filter { it.text.isNotBlank() }
        if (said.isNotEmpty()) {
            val text = said.joinToString(" ") { it.text.trim() }.replace(Regex("\\s+"), " ").trim()
            out += LaneLine(said.first().start, said.last().end, text, said)
        }
        open = ArrayList()
    }
    for (word in words.sortedBy { it.start }) {
        val first = open.firstOrNull()
        val last = open.lastOrNull()
        if (last != null && (word.start - last.end >= pause || word.end - first!!.start > longest)) close()
        open += word
        if (word.text.trim().let { it.endsWith(".") || it.endsWith("?") || it.endsWith("!") || it.endsWith("…") }) close()
    }
    close()
    return out
}

/**
 * The downloaded model that hears [language] best, to start from: the biggest
 * one, since each size up gets more words right. The list runs from the
 * fastest, which is the one that misses most. English-only models are left
 * for English, or for when there is no other.
 */
internal fun bestTranscriber(models: List<app.concat.editor.api.ModelInfo>, language: String): app.concat.editor.api.ModelInfo? {
    val ready = models.filter { it.downloaded }
    return ready.filter { language == "en" || !it.englishOnly }.maxByOrNull { it.sizeBytes } ?: ready.maxByOrNull { it.sizeBytes }
}

/**
 * Whether [model] can write in English what is said in another language.
 * The largest one here learnt only to write down what it hears, and goes
 * on in the language spoken; the English-only ones hear nothing else.
 */
internal fun canTranslate(model: String): Boolean = !model.endsWith(".en") && !model.startsWith("large-v3-turbo")

/** A moment on the timeline as seconds into the sound of a clip that starts at [origin] and plays at [speed]. */
internal fun intoClip(at: Double, origin: Double, speed: Double): Double = (at - origin) * (if (speed > 0.0) speed else 1.0)

/** Words that carry a line in a short: highlighted where they are said. */
private val STRONG = setOf(
    "nunca", "siempre", "gratis", "secreto", "increible", "peligro", "peligroso", "dinero", "millones", "millon", "mejor", "peor",
    "nadie", "verdad", "error", "importante", "rapido", "facil", "nuevo", "prohibido", "miedo", "muerte", "record",
    "imposible", "unico", "gigante", "enorme", "mortal", "misterio", "terror",
    "never", "always", "free", "secret", "amazing", "danger", "dangerous", "money", "million", "millions", "best", "worst", "nobody",
    "everything", "truth", "mistake", "important", "fast", "easy", "new", "banned", "fear", "death", "impossible", "huge",
    "deadly", "mystery",
)

/** Words that never are: the small ones every sentence has. */
private val SMALL = setOf(
    "el", "la", "los", "las", "un", "una", "unos", "unas", "de", "del", "al", "a", "en", "y", "o", "que", "es", "se", "lo", "por",
    "con", "para", "su", "sus", "mi", "tu", "no", "si", "pero", "como", "mas", "muy", "ya", "este", "esta", "eso", "esto", "eh", "pues",
    "the", "a", "an", "of", "to", "in", "and", "or", "is", "it", "that", "this", "for", "on", "with", "as", "but", "so", "uh", "um",
)

/**
 * Which of a line's [words] to highlight: one (two in a line of eight or
 * more), the strongest - a number, a word from [STRONG], a name in the
 * middle of a sentence, a long word - and none where nothing stands out.
 */
internal fun keywordsOf(words: List<String>): Set<Int> {
    fun score(index: Int): Int {
        val raw = words[index].trim()
        val bare = plain(raw).trim { !it.isLetterOrDigit() }
        if (bare.isEmpty() || bare in SMALL) return 0
        var points = 0
        if (bare.any(Char::isDigit)) points += 3
        if (bare in STRONG) points += 3
        val letters = raw.trimStart { !it.isLetterOrDigit() }
        val sentenceStart = index == 0 || words[index - 1].trim().let { it.endsWith(".") || it.endsWith("?") || it.endsWith("!") }
        if (letters.firstOrNull()?.isUpperCase() == true && !sentenceStart) points += 2
        if (bare.length >= 8) points += 1
        return points
    }
    val most = if (words.size >= 8) 2 else 1
    return words.indices.map { it to score(it) }.filter { it.second >= 2 }
        .sortedWith(compareByDescending<Pair<Int, Int>> { it.second }.thenBy { it.first })
        .take(most).map { it.first }.toSet()
}
