// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui.editor

import android.content.Context
import android.media.MediaPlayer
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.concat.editor.R
import app.concat.editor.ui.components.AccentButton
import app.concat.editor.ui.components.ConcatIcon
import app.concat.editor.ui.components.PanelLabel
import app.concat.editor.ui.components.ToolPanel
import app.concat.editor.ui.icons.ConcatIcons
import app.concat.editor.ui.theme.ConcatColors
import app.concat.editor.ui.theme.ConcatType
import app.concat.editor.ui.theme.Radii
import app.concat.editor.ui.theme.Spacing
import java.io.File

/**
 * Corte's own sound effects (`scripts/sonidos.py` makes them, of no
 * recording): the file in the app's assets, its name, and [peak], the second
 * of it that should fall on the playhead: a whoosh passes on the cut.
 */
enum class SoundEffect(val file: String, @StringRes val label: Int, val peak: Double = 0.0) {
    Hit("golpe", R.string.phoneSounds_hit),
    Tap("golpe-seco", R.string.phoneSounds_tap),
    Impact("impacto", R.string.phoneSounds_impact),
    Pop("pop", R.string.phoneSounds_pop),
    Bubble("burbuja", R.string.phoneSounds_bubble),
    Click("clic", R.string.phoneSounds_click),
    Key("tecla", R.string.phoneSounds_key),
    Camera("camara", R.string.phoneSounds_camera),
    Whoosh("silbido", R.string.phoneSounds_whoosh, 0.31),
    QuickWhoosh("silbido-rapido", R.string.phoneSounds_quickWhoosh, 0.11),
    DeepWhoosh("silbido-grave", R.string.phoneSounds_deepWhoosh, 0.47),
    Riser("subida", R.string.phoneSounds_riser, 2.15),
    Drop("bajada", R.string.phoneSounds_drop),
    Bell("campana", R.string.phoneSounds_bell),
    Success("exito", R.string.phoneSounds_success),
    Wrong("error", R.string.phoneSounds_wrong),
    Glitch("fallo-digital", R.string.phoneSounds_glitch),
    Heart("latido", R.string.phoneSounds_heart),
    ;

    companion object {
        const val FOLDER = "sonidos"

        /** Puts them all in [folder], the ones that are not there yet. */
        fun unpack(context: Context, folder: File) {
            folder.mkdirs()
            for (one in entries) one.unpack(context, folder)
        }
    }

    /** This one in [folder], where the engine can read it. */
    fun unpack(context: Context, folder: File): File {
        folder.mkdirs()
        val target = File(folder, "$file.wav")
        if (target.length() == 0L) context.assets.open("$FOLDER/$file.wav").use { from -> target.outputStream().use { from.copyTo(it) } }
        return target
    }
}

/** The sound effects: a tap plays one, the button puts it at the playhead. */
@Composable
fun SoundsPanel(onPlace: (SoundEffect) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    fun play(one: SoundEffect) {
        player?.release()
        player = runCatching {
            context.assets.openFd("${SoundEffect.FOLDER}/${one.file}.wav").use { asset ->
                MediaPlayer().apply {
                    setDataSource(asset.fileDescriptor, asset.startOffset, asset.length)
                    prepare()
                    start()
                }
            }
        }.getOrNull()
    }
    DisposableEffect(Unit) { onDispose { player?.release() } }
    ToolPanel(stringResource(R.string.phoneSounds_title), onClose = onClose, scroll = false) {
        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            item { PanelLabel(stringResource(R.string.phoneSounds_explain)) }
            items(SoundEffect.entries) { one ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(Radii.md)).background(ConcatColors.raised)
                        .clickable(onClickLabel = stringResource(R.string.phoneVoices_listen)) { play(one) }.padding(start = Spacing.md, top = 4.dp, bottom = 4.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.md),
                ) {
                    ConcatIcon(ConcatIcons.Play, tint = ConcatColors.fgMuted, size = 16.dp)
                    Text(stringResource(one.label), style = ConcatType.body, color = ConcatColors.fg, modifier = Modifier.weight(1f))
                    AccentButton(stringResource(R.string.phoneSounds_place), onClick = { onPlace(one) }, height = 34.dp)
                }
            }
        }
    }
}
