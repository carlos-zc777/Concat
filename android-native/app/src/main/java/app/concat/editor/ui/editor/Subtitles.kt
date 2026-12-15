// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui.editor

import app.concat.editor.api.ProjectView
import kotlin.math.roundToLong

/** Seconds as SubRip writes them: `00:01:02,345`. */
private fun srtTime(seconds: Double): String {
    val ms = (seconds.coerceAtLeast(0.0) * 1000).roundToLong()
    return String.format(java.util.Locale.ROOT, "%02d:%02d:%02d,%03d", ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000)
}

/** The project's captions as a SubRip file, or null when it has none. */
fun subtitlesOf(view: ProjectView): String? {
    val lanes = view.tracks.filter { it.captions != null && it.visible }.map { it.id }.toSet()
    val cues = view.clips.filter { it.trackId in lanes }.sortedBy { it.start }.mapNotNull { clip ->
        // A blank line inside would end the cue early.
        val words = clip.text?.optString("content").orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (words.isEmpty()) null else Triple(clip.start, clip.end, words.joinToString("\n"))
    }
    if (cues.isEmpty()) return null
    return cues.mapIndexed { index, (start, end, words) -> "${index + 1}\n${srtTime(start)} --> ${srtTime(end)}\n$words\n" }.joinToString("\n")
}
