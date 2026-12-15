// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui.editor

import android.content.Context
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.concat.editor.R
import app.concat.editor.api.objects
import app.concat.editor.ui.components.ChoiceChip
import app.concat.editor.ui.components.IconAction
import app.concat.editor.ui.components.PanelLabel
import app.concat.editor.ui.icons.ConcatIcons
import app.concat.editor.ui.theme.ConcatColors
import app.concat.editor.ui.theme.ConcatType
import app.concat.editor.ui.theme.Spacing
import org.json.JSONArray
import org.json.JSONObject

/** A look a person kept to use again: a title's style without its words, and where it sits. */
data class MyStyle(val name: String, val style: JSONObject, val offsetX: Double, val offsetY: Double, val scale: Double)

/** The looks kept on this phone, for every project. */
object MyStyles {
    private const val PREFS = "styles"
    private const val KEY = "mine"

    /** What of a title's style is its words' and not its look. */
    private val WORDS = listOf("content", "runs", "words")

    fun look(style: JSONObject): JSONObject = JSONObject(style.toString()).apply { WORDS.forEach(::remove) }

    fun all(context: Context): List<MyStyle> = runCatching {
        JSONArray(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "[]")).objects().map {
            MyStyle(it.getString("name"), it.getJSONObject("style"), it.optDouble("offsetX", 0.0), it.optDouble("offsetY", 0.0), it.optDouble("scale", 1.0))
        }
    }.getOrDefault(emptyList())

    /** Keeps [style], in place of one of the same name. */
    fun keep(context: Context, style: MyStyle) = write(context, all(context).filter { it.name != style.name } + style)

    fun forget(context: Context, name: String) = write(context, all(context).filter { it.name != name })

    private fun write(context: Context, styles: List<MyStyle>) {
        val json = JSONArray()
        for (it in styles) {
            json.put(
                JSONObject().put("name", it.name).put("style", it.style).put("offsetX", it.offsetX).put("offsetY", it.offsetY).put("scale", it.scale),
            )
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, json.toString()).apply()
    }
}

/** The person's own looks as chips: a tap dresses the selected text in one, "+" keeps how it looks now. */
@Composable
fun MyStylesRow(current: MyStyle?, onPick: (MyStyle) -> Unit) {
    val context = LocalContext.current
    var styles by remember { mutableStateOf(MyStyles.all(context)) }
    var picked by remember { mutableStateOf<String?>(null) }
    var naming by remember { mutableStateOf(false) }
    PanelLabel(stringResource(R.string.phoneStyles_title))
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        if (current != null) ChoiceChip(stringResource(R.string.phoneStyles_keep), selected = false, onClick = { naming = true })
        for (style in styles) {
            ChoiceChip(style.name, selected = style.name == picked, onClick = {
                picked = style.name
                onPick(style)
            })
            if (style.name == picked) {
                IconAction(ConcatIcons.Trash, stringResource(R.string.phoneStyles_forget), {
                    MyStyles.forget(context, style.name)
                    styles = MyStyles.all(context)
                    picked = null
                }, tint = ConcatColors.fgMuted)
            }
        }
    }
    if (naming && current != null) {
        val first = stringResource(R.string.phoneStyles_name, styles.size + 1)
        var name by remember { mutableStateOf(first) }
        AlertDialog(
            onDismissRequest = { naming = false },
            containerColor = ConcatColors.launchRaised,
            title = { Text(stringResource(R.string.phoneStyles_keep), style = ConcatType.title) },
            text = { OutlinedTextField(name, { name = it }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = {
                    MyStyles.keep(context, current.copy(name = name.trim()))
                    styles = MyStyles.all(context)
                    picked = name.trim()
                    naming = false
                }, enabled = name.isNotBlank()) { Text(stringResource(R.string.phoneStyles_save)) }
            },
            dismissButton = { TextButton(onClick = { naming = false }) { Text(stringResource(R.string.common_cancel)) } },
        )
    }
}
