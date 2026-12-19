// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.concat.editor.R
import app.concat.editor.api.objects
import app.concat.editor.ui.components.AccentButton
import app.concat.editor.ui.components.GhostButton
import app.concat.editor.ui.components.IconAction
import app.concat.editor.ui.components.PanelLabel
import app.concat.editor.ui.components.ToolPanel
import app.concat.editor.ui.icons.ConcatIcons
import app.concat.editor.ui.shortTimecode
import app.concat.editor.ui.theme.ConcatColors
import app.concat.editor.ui.theme.ConcatType
import app.concat.editor.ui.theme.Radii
import app.concat.editor.ui.theme.Spacing
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** A picture an agent says the video wants: [what] should be seen, from [start] for [duration] seconds. */
data class Wanted(val start: Double, val duration: Double, val what: String)

/** The list of them, in the project's folder, where the agents' `support_pictures` writes it. */
class WantedList(project: String) {
    private val file = File(project, "apoyo.json")

    fun read(): List<Wanted> = runCatching {
        if (!file.exists()) emptyList()
        else JSONArray(file.readText()).objects().map { Wanted(it.getDouble("start"), it.getDouble("duration"), it.getString("what")) }
    }.getOrDefault(emptyList())

    fun write(list: List<Wanted>) {
        if (list.isEmpty()) {
            file.delete()
            return
        }
        val out = JSONArray()
        list.forEach { out.put(JSONObject().put("start", it.start).put("duration", it.duration).put("what", it.what)) }
        file.writeText(out.toString())
    }
}

/** The pictures wanted, one after another: picked from the gallery, each lands in its place. */
@Composable
fun SupportPanel(wanted: List<Wanted>, editor: EditorViewModel, onPick: (Wanted) -> Unit, onAgents: () -> Unit, onClose: () -> Unit, onSearch: (Wanted) -> Unit = {}) {
    ToolPanel(stringResource(R.string.phoneSupport_title), onClose = onClose, scroll = false) {
        if (wanted.isEmpty()) {
            PanelLabel(stringResource(R.string.phoneSupport_none))
            AccentButton(stringResource(R.string.phoneSupport_ask), onClick = onAgents, modifier = Modifier.fillMaxWidth())
            return@ToolPanel
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            item { PanelLabel(stringResource(R.string.phoneSupport_explain)) }
            items(wanted) { one ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(Radii.md)).background(ConcatColors.raised).clickable { editor.scrubTo(one.start) }
                        .padding(start = Spacing.md, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(one.what, style = ConcatType.body, color = ConcatColors.fg, maxLines = 2)
                        Text("${shortTimecode(one.start)} · ${"%.1f".format(one.duration)} s", style = ConcatType.label, color = ConcatColors.fgMuted)
                    }
                    GhostButton(stringResource(R.string.phoneStock_internet), onClick = { onSearch(one) }, height = 34.dp)
                    AccentButton(stringResource(R.string.phoneSupport_pick), onClick = { onPick(one) }, height = 34.dp)
                    IconAction(ConcatIcons.Close, stringResource(R.string.phoneSupport_leave), onClick = { editor.leaveWanted(one) }, size = 16.dp, box = 40.dp, tint = ConcatColors.fgMuted)
                }
            }
        }
    }
}
