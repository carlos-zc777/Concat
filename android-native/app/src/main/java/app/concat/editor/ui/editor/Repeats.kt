// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui.editor

import java.text.Normalizer

/**
 * Something said and then said again: the words from [first] until [again],
 * which are let go so that the later take stays. By index into the words.
 */
data class Repeat(
    val first: Int,
    val again: Int,
    /** How many words the two takes have in common from their start. */
    val same: Int,
) {
    /** The second take comes straight after the first: hardly ever on purpose. */
    val sure get() = again - first <= same + 1
}

/** How far on a second take may start, in words and in seconds. */
private const val REPEAT_WORDS = 30
private const val REPEAT_SECONDS = 20.0

/** A word as it is compared: no capitals, accents or punctuation. */
fun plainWord(text: String): String =
    Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).filter { it.isLetterOrDigit() }

/**
 * The takes said over again: three words or more that come back within a
 * few seconds, or two when the second pair follows the first at once.
 * Fillers do not count, so "vamos a, eh, vamos a ver" is one.
 */
fun repeatsOf(words: List<SaidWord>): List<Repeat> {
    val kept = words.indices.filter { !words[it].filler && plainWord(words[it].text).isNotEmpty() }
    val plain = kept.map { plainWord(words[it].text) }
    val out = ArrayList<Repeat>()
    var i = 0
    while (i < kept.size) {
        var best: Pair<Int, Int>? = null
        for (j in i + 2..minOf(i + REPEAT_WORDS, kept.lastIndex)) {
            if (words[kept[j]].start - words[kept[i]].start > REPEAT_SECONDS) break
            var same = 0
            while (i + same < j && j + same < kept.size && plain[i + same] == plain[j + same]) same++
            val letters = (0 until same).sumOf { plain[i + it].length }
            val enough = (same >= 3 && letters >= 9) || (same == 2 && j == i + 2 && letters >= 5)
            if (enough && same > (best?.second ?: 0)) best = j to same
        }
        if (best == null) {
            i++
        } else {
            out += Repeat(kept[i], kept[best.first], best.second)
            // From the second take on: a third is found against it.
            i = best.first
        }
    }
    return out
}

/** Where [query]'s words are said one after another, by the index of the first; the last may be only begun. */
fun saidAt(words: List<SaidWord>, query: String): List<Int> {
    val wanted = query.split(' ').map(::plainWord).filter { it.isNotEmpty() }
    if (wanted.isEmpty()) return emptyList()
    val plain = words.map { plainWord(it.text) }
    return (0..plain.size - wanted.size).filter { at ->
        wanted.indices.all { if (it == wanted.lastIndex) plain[at + it].startsWith(wanted[it]) else plain[at + it] == wanted[it] }
    }
}
