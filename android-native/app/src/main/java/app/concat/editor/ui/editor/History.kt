// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui.editor

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import app.concat.editor.R
import app.concat.editor.api.ProjectView
import app.concat.editor.ui.components.PanelLabel
import app.concat.editor.ui.components.ToolPanel
import app.concat.editor.ui.theme.ConcatColors
import app.concat.editor.ui.theme.ConcatType
import app.concat.editor.ui.theme.Spacing

/**
 * The names the engine gives the steps it makes, as the person reads them.
 * A step the app named ("Silencios") is already in their words and is not
 * here; a name this list does not know is shown as it came.
 */
private val STEP_NAMES: Map<String, Int> = mapOf(
    "Add captions" to R.string.phoneStep_addCaptions,
    "Edit captions" to R.string.phoneStep_editCaptions,
    "Restyle captions" to R.string.phoneStep_restyleCaptions,
    "Add clip" to R.string.phoneStep_addClip,
    "Add clips" to R.string.phoneStep_addClips,
    "Add title" to R.string.phoneStep_addTitle,
    "Add shape" to R.string.phoneStep_addShape,
    "Add layer" to R.string.phoneStep_addLayer,
    "Add transition" to R.string.phoneStep_addTransition,
    "Add lane" to R.string.phoneStep_addLane,
    "Delete lane" to R.string.phoneStep_deleteLane,
    "Add key" to R.string.phoneStep_addKey,
    "Remove key" to R.string.phoneStep_removeKey,
    "Remove keys" to R.string.phoneStep_removeKey,
    "Change speed" to R.string.phoneStep_changeSpeed,
    "Speed ramp" to R.string.phoneStep_changeSpeed,
    "Remove speed ramp" to R.string.phoneStep_changeSpeed,
    "Delete" to R.string.phoneStep_delete,
    "Duplicate" to R.string.phoneStep_duplicate,
    "Edit" to R.string.phoneStep_edit,
    "Edit clip" to R.string.phoneStep_editClip,
    "Enhance" to R.string.phoneStep_enhance,
    "Fill frame" to R.string.phoneStep_fillFrame,
    "Fit to frame" to R.string.phoneStep_fitFrame,
    "Freeze frame" to R.string.phoneStep_freeze,
    "Import file" to R.string.phoneStep_import,
    "Isolate voice" to R.string.phoneStep_voice,
    "Merge clips" to R.string.phoneStep_merge,
    "Move clips" to R.string.phoneStep_move,
    "Move picture" to R.string.phoneStep_movePicture,
    "Remove background" to R.string.phoneStep_background,
    "Replace file" to R.string.phoneStep_replace,
    "Set cover" to R.string.phoneStep_cover,
    "Split clip" to R.string.phoneStep_split,
    "Stabilize" to R.string.phoneStep_stabilize,
    "Style words" to R.string.phoneStep_styleWords,
    "Trim clip" to R.string.phoneStep_trim,
    "Mute lane" to R.string.phoneStep_muteLane,
    "Hide lane" to R.string.phoneStep_hideLane,
    "Detach audio" to R.string.phoneStep_detach,
    "Timeline format" to R.string.phoneStep_format,
    "Timeline background" to R.string.phoneStep_backdrop,
)

/** The string a step's name reads as, when the app knows it. */
@StringRes
internal fun stepNameRes(label: String): Int? = STEP_NAMES[label]

/**
 * The history: what undo would take back, the latest first, and above it
 * in grey what was undone and can be made again. A tap on a done step
 * goes back to before it; a tap on an undone one makes it again, with
 * everything undone before it.
 */
@Composable
fun HistoryPanel(view: ProjectView?, model: EditorViewModel, onClose: () -> Unit) {
    val done = view?.undoSteps.orEmpty()
    val undone = view?.redoSteps.orEmpty()
    ToolPanel(stringResource(R.string.phoneHistory_title), onClose = onClose) {
        if (done.isEmpty() && undone.isEmpty()) return@ToolPanel PanelLabel(stringResource(R.string.phoneHistory_empty))
        PanelLabel(stringResource(R.string.phoneHistory_explain))
        HoldToCompare(done.size, canRedo = undone.isNotEmpty(), model = model)
        // The undone steps, the furthest first, so the list reads top to bottom as the future.
        for (index in undone.indices.reversed()) {
            StepRow(undone[index], stringResource(R.string.phoneHistory_redo), dim = true) { model.redoSteps(index + 1) }
        }
        Text(
            "— " + stringResource(R.string.phoneHistory_now) + " —",
            style = ConcatType.label,
            color = ConcatColors.accent,
            modifier = Modifier.fillMaxWidth().padding(vertical = Spacing.xs),
        )
        done.forEachIndexed { index, label ->
            StepRow(label, stringResource(R.string.phoneHistory_undo), dim = false) { model.undoSteps(index + 1) }
        }
        if (done.size >= 50) PanelLabel(stringResource(R.string.phoneHistory_more))
    }
}

@Composable
private fun StepRow(label: String, action: String, dim: Boolean, onClick: () -> Unit) {
    val name = stepNameRes(label)?.let { stringResource(it) } ?: label
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Text(name, style = ConcatType.body, color = if (dim) ConcatColors.fgDim else ConcatColors.fg, modifier = Modifier.weight(1f))
        Text(action, style = ConcatType.label, color = ConcatColors.accent)
    }
}

/**
 * Held, the video as it was [count] steps ago; let go, as it is now. Only
 * while nothing waits to be redone, so letting go comes back exactly.
 */
@Composable
fun HoldToCompare(count: Int, canRedo: Boolean, model: EditorViewModel, modifier: Modifier = Modifier) {
    if (count <= 0) return
    var holding by remember { mutableStateOf(false) }
    val enabled = !canRedo || holding
    Row(
        modifier
            .fillMaxWidth()
            .height(40.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(if (holding) ConcatColors.accent else ConcatColors.raised)
            .alpha(if (enabled) 1f else 0.4f)
            .pointerInput(count, enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures(onPress = {
                    holding = true
                    model.holdBefore(count)
                    try {
                        tryAwaitRelease()
                    } finally {
                        model.releaseBefore()
                        holding = false
                    }
                })
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Text(
            stringResource(if (holding) R.string.phoneCompare_showing else R.string.phoneCompare_hold),
            style = ConcatType.label,
            color = if (holding) ConcatColors.onAccent else ConcatColors.fg,
        )
    }
}
