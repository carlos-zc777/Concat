// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.concat.editor.R
import app.concat.editor.api.ClipKind
import app.concat.editor.api.ProjectView
import app.concat.editor.ui.Palette
import app.concat.editor.ui.components.ChoiceChip
import app.concat.editor.ui.components.PanelLabel
import app.concat.editor.ui.components.ToolPanel
import app.concat.editor.ui.timecode

/** A stretch where nothing on screen changes, or a start with nothing to hold on to. */
data class Slow(val start: Double, val end: Double, val opening: Boolean = false) {
    val length get() = end - start
}

/** In a tall video (a Short), the longest the picture may stay as it is: the viewer is a thumb away from the next one. */
internal const val STILL_LONGEST_TALL = 8.0

/** In a wide one, which people choose to watch. */
internal const val STILL_LONGEST_WIDE = 15.0

/** The opening seconds of a Short that want something written to hold on to. */
internal const val OPENING = 3.0

/**
 * Where [view] may lose people: each stretch longer than the limit where no
 * cut, picture, title, shape or key (a zoom, a move) changes what is seen.
 * Captions do not count: they change every line whatever the picture does.
 * A Short with no title in its first [OPENING] seconds is told so first.
 */
fun pacingOf(view: ProjectView): List<Slow> {
    val total = view.duration
    if (total <= 0.0) return emptyList()
    val tall = view.height > view.width * 1.3
    val limit = if (tall) STILL_LONGEST_TALL else STILL_LONGEST_WIDE
    val seen = view.tracks.filter { it.visible && it.captions == null }.map { it.id }.toSet()
    val shown = view.clips.filter { it.trackId in seen && it.kind != ClipKind.Audio && it.kind != ClipKind.SoundLayer }
    val changes = sortedSetOf(0.0, total)
    for (clip in shown) {
        changes += clip.start
        changes += clip.end
        for (keys in clip.keys.values) for (at in keys) changes += clip.start + at * clip.duration
    }
    val out = ArrayList<Slow>()
    val opening = shown.any { it.kind == ClipKind.Text && it.start < OPENING }
    if (tall && total > OPENING * 2 && !opening) out += Slow(0.0, OPENING, opening = true)
    var last = 0.0
    for (at in changes) {
        val clamped = at.coerceIn(0.0, total)
        if (clamped - last > limit) out += Slow(last, clamped)
        last = maxOf(last, clamped)
    }
    return out
}

/**
 * The stretches [pacingOf] finds, each with where it is and what would
 * liven it: a zoom, a picture or a title. Tapping a stretch takes the
 * playhead there.
 */
@Composable
fun PacingPanel(view: ProjectView, onGo: (Double) -> Unit, onZoom: () -> Unit, onPictures: () -> Unit, onTitle: () -> Unit, onHook: () -> Unit, onClose: () -> Unit) {
    val slow = pacingOf(view)
    ToolPanel(stringResource(R.string.phonePacing_title), onClose = onClose) {
        PanelLabel(stringResource(R.string.phonePacing_explain))
        if (slow.isEmpty()) {
            Text(stringResource(R.string.phonePacing_fine), color = Palette.text, fontSize = 14.sp)
            return@ToolPanel
        }
        for (each in slow) {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Palette.surface).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val from = timecode(each.start, view.fps)
                Text(
                    if (each.opening) stringResource(R.string.phonePacing_opening)
                    else stringResource(R.string.phonePacing_still, from, timecode(each.end, view.fps), each.length.toInt().toString()),
                    color = Palette.text, fontSize = 14.sp,
                )
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceChip(stringResource(R.string.phonePacing_go), false, onClick = { onGo(each.start) })
                    if (each.opening) ChoiceChip(stringResource(R.string.phoneHook_tool), false, onClick = onHook)
                    else {
                        ChoiceChip(stringResource(R.string.phoneZoom_tool), false, onClick = onZoom)
                        ChoiceChip(stringResource(R.string.phoneSupport_title), false, onClick = onPictures)
                        ChoiceChip(stringResource(R.string.common_text), false, onClick = { onGo(each.start + each.length / 2); onTitle() })
                    }
                }
            }
        }
    }
}
