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

/** A moment on the timeline as seconds into the sound of a clip that starts at [origin] and plays at [speed]. */
internal fun intoClip(at: Double, origin: Double, speed: Double): Double = (at - origin) * (if (speed > 0.0) speed else 1.0)
