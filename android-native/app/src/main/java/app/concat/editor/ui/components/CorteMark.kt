// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.concat.editor.ui.theme.ConcatColors

/** Corte's mark, as on its launcher icon: a cyan C with a cut across it. */
@Composable
fun CorteMark(modifier: Modifier = Modifier, size: Dp = 34.dp) {
    Canvas(modifier.size(size)) {
        val side = this.size.minDimension
        val thick = side * 0.18f
        val inset = side * 0.21f
        drawArc(
            color = ConcatColors.accent,
            startAngle = 40f,
            sweepAngle = 280f,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = Size(side - inset * 2, side - inset * 2),
            style = Stroke(width = thick, cap = StrokeCap.Round),
        )
        drawLine(
            color = ConcatColors.fgHot,
            start = Offset(side * 0.2f, side * 0.88f),
            end = Offset(side * 0.8f, side * 0.12f),
            strokeWidth = side * 0.085f,
            cap = StrokeCap.Round,
        )
    }
}
