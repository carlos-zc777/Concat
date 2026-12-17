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
            val tall = abs(bw * s) + abs(bh * c)
            if (abs(x) + wide / 2 > w * (0.5 + OVER) || abs(y) + tall / 2 > h * (0.5 + OVER)) {
                out += ExportProblem(R.string.phoneCheck_outside, clip.start, clip.id)
            }
        }
    }
    return out.sortedBy { it.at }
}
