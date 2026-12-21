// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.concat.editor.R
import app.concat.editor.ui.Palette
import app.concat.editor.ui.components.PanelLabel
import app.concat.editor.ui.components.ToolPanel
import org.json.JSONObject

/** The ready-made layouts: two pictures in one frame, each in its place. */
enum class Layout(val title: Int, val explain: Int) {
    /** One above the other in a tall frame, side by side in a wide one. */
    Split(R.string.phoneLayouts_split, R.string.phoneLayouts_splitNote),
    /** The video over the whole frame, and a face in a circle in a corner. */
    Reaction(R.string.phoneLayouts_reaction, R.string.phoneLayouts_reactionNote),
    /** As [Split], with "Antes" and "Después" written on each half. */
    BeforeAfter(R.string.phoneLayouts_beforeAfter, R.string.phoneLayouts_beforeAfterNote),
}

/**
 * Where a picture goes: what is cut off its edges (shares of its width and
 * height), then its size over the fitted one and its offset from centred
 * (shares of the frame), as `setClipTransform` and `updateClip`'s `crop`
 * take them. The engine fits what is left after the crop.
 */
data class Placement(
    val left: Double = 0.0,
    val top: Double = 0.0,
    val right: Double = 0.0,
    val bottom: Double = 0.0,
    val scale: Double = 1.0,
    val offsetX: Double = 0.0,
    val offsetY: Double = 0.0,
) {
    fun crop(): JSONObject = JSONObject().put("left", left).put("top", top).put("right", right).put("bottom", bottom)
}

/** The crop that leaves the middle of a [width]×[height] picture in the shape [aspect] (width over height). */
internal fun cropTo(width: Int, height: Int, aspect: Double): Placement {
    if (width <= 0 || height <= 0 || aspect <= 0.0) return Placement()
    val own = width.toDouble() / height
    return if (own > aspect) {
        val side = (1.0 - aspect / own) / 2
        Placement(left = side, right = side)
    } else {
        val side = (1.0 - own / aspect) / 2
        Placement(top = side, bottom = side)
    }
}

/** Whether a [frameWidth]×[frameHeight] frame splits one above the other (true) or side by side. */
internal fun splitsAcross(frameWidth: Int, frameHeight: Int): Boolean = frameHeight >= frameWidth

/**
 * The two halves of a split frame: the first picture above (or on the left),
 * the second below (or on the right), each cut to the half's shape so it
 * covers it whole. A half's shape is wider than the frame's when the halves
 * are one above the other, so the fitted picture is the frame's width and
 * half its height, and the other way round: scale 1 either way.
 */
internal fun splitPlacements(frameWidth: Int, frameHeight: Int, first: Pair<Int, Int>, second: Pair<Int, Int>): Pair<Placement, Placement> {
    val across = splitsAcross(frameWidth, frameHeight)
    val half = if (across) frameWidth * 2.0 / frameHeight else frameWidth / (frameHeight * 2.0)
    fun place(size: Pair<Int, Int>, sign: Double) = cropTo(size.first, size.second, half).let {
        if (across) it.copy(offsetY = 0.25 * sign) else it.copy(offsetX = 0.25 * sign)
    }
    return place(first, -1.0) to place(second, 1.0)
}

/** How wide the circle of a reaction is: a share of the frame's shorter side. */
internal const val REACTION_SIZE = 0.38

/** How far the circle sits from the frame's edges: a share of the frame's shorter side. */
internal const val REACTION_MARGIN = 0.05

/**
 * The face of a reaction: cut square from the middle of the picture, as wide
 * as [REACTION_SIZE] of the frame's shorter side, in the top left corner
 * (the apps' buttons and words are low and on the right). A square fits to
 * the frame's shorter side, so its scale is that share.
 */
internal fun reactionPlacement(frameWidth: Int, frameHeight: Int, face: Pair<Int, Int>): Placement {
    val short = minOf(frameWidth, frameHeight).toDouble()
    val reach = short * (REACTION_MARGIN + REACTION_SIZE / 2)
    return cropTo(face.first, face.second, 1.0).copy(
        scale = REACTION_SIZE,
        offsetX = -0.5 + reach / frameWidth,
        offsetY = -0.5 + reach / frameHeight,
    )
}

/** The circle a reaction's face is seen through: the whole square, with a soft edge. */
internal fun reactionMask(): JSONObject = JSONObject()
    .put("source", JSONObject().put("kind", "shape").put("shape", "circle").put("width", 1.0).put("height", 1.0))
    .put("feather", 0.02)

/** The three layouts, each a card; the next step is choosing the second video. */
@Composable
fun LayoutsPanel(hasPicture: Boolean, onPick: (Layout) -> Unit, onClose: () -> Unit) {
    ToolPanel(stringResource(R.string.phoneLayouts_title), onClose = onClose) {
        PanelLabel(stringResource(if (hasPicture) R.string.phoneLayouts_explain else R.string.phoneLayouts_needsVideo))
        if (!hasPicture) return@ToolPanel
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (layout in Layout.entries) {
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Palette.surface)
                        .clickable { onPick(layout) }.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(stringResource(layout.title), color = Palette.text, fontSize = 15.sp)
                    Text(stringResource(layout.explain), color = Palette.muted, fontSize = 12.sp)
                }
            }
        }
    }
}
