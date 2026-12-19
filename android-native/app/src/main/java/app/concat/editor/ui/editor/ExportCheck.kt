// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui.editor

import androidx.annotation.StringRes
import app.concat.editor.R
import app.concat.editor.api.ClipBounds
import app.concat.editor.api.ClipKind
import app.concat.editor.api.ProjectView
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Something worth a look before exporting, and where it is. Nothing here stops an export. */
data class ExportProblem(@StringRes val what: Int, val at: Double, val clip: String? = null)

/** The volume over which a sound is likely to break up. */
private const val LOUD = 1.5

/** A hair over the edge is not cut off. */
private const val OVER = 0.01

/** The longest a Short can be, in seconds. */
const val SHORT_LONGEST = 180.0

/** In a tall video, the bottom of the frame the apps cover with their words: a tenth. */
private const val APPS_BOTTOM = 0.10

/** And the strip down the right where their buttons are, in the lower half. */
private const val APPS_RIGHT = 0.12

/** Under this, there is not enough talk to miss subtitles for. */
private const val TALK_LONGEST_UNCAPTIONED = 5.0

/** What a person would want to know of [view] before it is exported, in the order it is seen. */
fun problemsOf(view: ProjectView, bounds: Map<String, ClipBounds>, matched: Map<String, Double> = emptyMap()): List<ExportProblem> {
    val out = ArrayList<ExportProblem>()
    val seen = view.tracks.filter { it.visible }.map { it.id }.toSet()
    val heard = view.tracks.filter { !it.muted }.map { it.id }.toSet()
    val frame = 1.5 / view.fps.coerceAtLeast(1.0)

    var covered = 0.0
    val pictures = view.clips.filter { (it.kind == ClipKind.Video || it.kind == ClipKind.Image) && it.trackId in seen }.sortedBy { it.start }
    for (clip in pictures) {
        if (clip.start - covered > frame) out += ExportProblem(R.string.phoneCheck_gap, covered)
        covered = maxOf(covered, clip.end)
    }
    // A project of titles or sound alone has no picture to miss.
    if (pictures.isNotEmpty() && view.duration - covered > frame) out += ExportProblem(R.string.phoneCheck_end, covered)

    val tall = view.height > view.width * 1.3
    var underApps = false
    for (clip in view.clips) {
        if (clip.kind.hasSound && !clip.muted && clip.trackId in heard && clip.volume > LOUD && matched[clip.id]?.let { abs(it - clip.volume) < 0.01 } != true) {
            out += ExportProblem(R.string.phoneCheck_loud, clip.start, clip.id)
        }
        val block = bounds[clip.id]
        if (clip.kind == ClipKind.Text && clip.trackId in seen && block != null && view.width > 0 && view.height > 0) {
            // In pixels, where a turn keeps its shape; as PreviewOverlay draws it.
            val (w, h) = view.width.toDouble() to view.height.toDouble()
            val turn = clip.rotation * PI / 180
            val (c, s) = cos(turn) to sin(turn)
            val (px, py) = block.offsetX * w * clip.scale to block.offsetY * h * clip.scale
            val x = clip.offsetX * w + px * c - py * s
            val y = clip.offsetY * h + px * s + py * c
            val (bw, bh) = block.width * w * clip.scale to block.height * h * clip.scale
            val wide = abs(bw * c) + abs(bh * s)
            val high = abs(bw * s) + abs(bh * c)
            if (abs(x) + wide / 2 > w * (0.5 + OVER) || abs(y) + high / 2 > h * (0.5 + OVER)) {
                out += ExportProblem(R.string.phoneCheck_outside, clip.start, clip.id)
            } else if (tall && !underApps && (y + high / 2 > h * (0.5 - APPS_BOTTOM) || (y > 0 && x + wide / 2 > w * (0.5 - APPS_RIGHT)))) {
                // Once is enough: the rest of a caption track sits in the same place.
                underApps = true
                out += ExportProblem(R.string.phoneCheck_underApps, clip.start, clip.id)
            }
        }
    }

    if (tall && view.duration > SHORT_LONGEST + frame) out += ExportProblem(R.string.phoneCheck_long, SHORT_LONGEST)
    val sounding = view.clips.filter { it.kind.hasSound && !it.muted && it.volume > 0.0 && it.trackId in heard }
    if (pictures.isNotEmpty() && sounding.isEmpty()) {
        out += ExportProblem(R.string.phoneCheck_silent, 0.0)
    } else if (sounding.isNotEmpty() && view.duration > TALK_LONGEST_UNCAPTIONED && view.clips.none { it.kind == ClipKind.Text && it.trackId in seen }) {
        out += ExportProblem(R.string.phoneCheck_noCaptions, 0.0)
    }
    return out.sortedBy { it.at }
}
