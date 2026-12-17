// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import app.concat.editor.R
import app.concat.editor.api.Clip
import app.concat.editor.api.ClipKind
import app.concat.editor.api.ProjectView
import app.concat.editor.ui.components.AccentButton
import app.concat.editor.ui.components.ChoiceChip
import app.concat.editor.ui.components.GhostButton
import app.concat.editor.ui.components.PanelLabel
import app.concat.editor.ui.components.ToolPanel
import app.concat.editor.ui.theme.ConcatColors
import app.concat.editor.ui.theme.Spacing

/** The search for what the cutouts keep: a model on its way, or how far it is through the video. */
data class Cutting(val fetching: Boolean = false, val fraction: Float? = null)

/** What decides which pictures have to be looked through. */
internal fun cutoutsOf(view: ProjectView): List<List<Any?>> =
    view.clips.filter { it.cutout != null }.map { listOf(it.mediaId, it.cutout, it.sourceStart, it.duration, it.speed) }

/** The selected clip's background: taken away, given another, or brought back. */
@Composable
fun CutoutPanel(clip: Clip, cutting: Cutting?, model: EditorViewModel, onBackdrop: () -> Unit, onClose: () -> Unit) {
    var subject by remember(clip.id) { mutableStateOf(clip.cutout?.takeIf { it != "auto" } ?: "person") }
    ToolPanel(stringResource(R.string.clipInspector_removeBackground), onClose = onClose) {
        if (clip.cutout == null) {
            PanelLabel(stringResource(R.string.phoneCutout_explain))
            // Anything that is no person takes a model of 180 MB and seconds a frame: for a picture only.
            if (clip.kind == ClipKind.Image) {
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    ChoiceChip(stringResource(R.string.phoneCutout_person), selected = subject == "person", onClick = { subject = "person" })
                    ChoiceChip(stringResource(R.string.phoneCutout_object), selected = subject == "object", onClick = { subject = "object" })
                }
                if (subject == "object") PanelLabel(stringResource(R.string.phoneCutout_objectNote))
            }
            AccentButton(stringResource(R.string.clipInspector_removeBackground), onClick = { model.setCutout(subject) }, modifier = Modifier.fillMaxWidth())
            return@ToolPanel
        }
        if (cutting != null) {
            val done = cutting.fraction
            PanelLabel(stringResource(if (cutting.fetching) R.string.phoneCutout_fetching else R.string.phoneCutout_working, ((done ?: 0f) * 100).toInt()))
            if (done != null && done > 0f) {
                LinearProgressIndicator({ done }, Modifier.fillMaxWidth(), color = ConcatColors.accent, trackColor = ConcatColors.raised)
            } else {
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = ConcatColors.accent, trackColor = ConcatColors.raised)
            }
            GhostButton(stringResource(R.string.common_cancel), onClick = model::cancelCutout, modifier = Modifier.fillMaxWidth())
        } else {
            PanelLabel(stringResource(R.string.phoneCutout_done))
            AccentButton(stringResource(R.string.phoneCutout_backdrop), onClick = onBackdrop, modifier = Modifier.fillMaxWidth())
            GhostButton(stringResource(R.string.phoneCutout_again), onClick = model::findCutouts, modifier = Modifier.fillMaxWidth())
            GhostButton(stringResource(R.string.phoneCutout_undo), onClick = { model.setCutout(null) }, modifier = Modifier.fillMaxWidth())
        }
    }
}
