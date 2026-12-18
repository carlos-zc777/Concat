// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui.editor

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.concat.editor.R
import app.concat.editor.concat
import app.concat.editor.ui.components.AccentButton
import app.concat.editor.ui.components.GhostButton
import app.concat.editor.ui.components.PanelLabel
import app.concat.editor.ui.components.ToolPanel
import app.concat.editor.ui.theme.ConcatColors
import app.concat.editor.ui.theme.ConcatType
import app.concat.editor.ui.theme.Spacing

/** What goes with a video when it is published: kept on the phone, one set per project. */
data class PublishNotes(val title: String = "", val description: String = "", val tags: String = "") {
    /** Everything at once, to paste. */
    fun whole(): String = listOf(title, description, tags).filter { it.isNotBlank() }.joinToString("\n\n")

    companion object {
        private const val PREFS = "app.corte.publish"

        fun read(context: Context, project: String): PublishNotes {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return PublishNotes(
                prefs.getString("$project#title", "").orEmpty(),
                prefs.getString("$project#description", "").orEmpty(),
                prefs.getString("$project#tags", "").orEmpty(),
            )
        }

        fun write(context: Context, project: String, notes: PublishNotes) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("$project#title", notes.title)
                .putString("$project#description", notes.description)
                .putString("$project#tags", notes.tags)
                .apply()
        }
    }
}

/** [text] on the clipboard. */
internal fun copyText(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
}

/** The YouTube app's package. */
private const val YOUTUBE = "com.google.android.youtube"

/**
 * The video at [video] handed to the YouTube app to upload, with the title
 * and the description it may take; any other app that takes a video when
 * YouTube is not there. The description is on the clipboard either way,
 * since YouTube's upload screen does not always fill it in.
 */
fun uploadToYouTube(context: Context, video: Uri, notes: PublishNotes): Boolean {
    copyText(context, notes.title, notes.description.ifBlank { notes.whole() })
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "video/mp4"
        putExtra(Intent.EXTRA_STREAM, video)
        if (notes.title.isNotBlank()) {
            putExtra(Intent.EXTRA_TITLE, notes.title)
            putExtra(Intent.EXTRA_SUBJECT, notes.title)
        }
        if (notes.description.isNotBlank()) putExtra(Intent.EXTRA_TEXT, notes.description)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    return try {
        context.startActivity(Intent(send).setPackage(YOUTUBE))
        true
    } catch (missing: ActivityNotFoundException) {
        context.startActivity(Intent.createChooser(send, context.getString(R.string.phoneExport_shareVideo)))
        false
    }
}

/** Title, description with chapters, and tags, ready for when the video is exported. */
@Composable
fun PublishPanel(boost: BoostViewModel, project: String, onExport: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val ui by boost.ui.collectAsStateWithLifecycle()
    var notes by remember(project) { mutableStateOf(PublishNotes.read(context, project)) }
    fun change(next: PublishNotes) {
        notes = next
        PublishNotes.write(context, project, next)
    }
    val store = context.applicationContext.concat.models
    val models by store.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { store.refresh() }
    val model = FILLER_MODELS.firstOrNull { id -> models.info.transcribers.any { it.id == id && it.downloaded } }
    val language = if (LocalConfiguration.current.locales[0].language == "en") "en" else "es"
    var copied by remember { mutableStateOf(false) }
    val working = ui.working
    ToolPanel(
        stringResource(R.string.phonePublish_title), onClose = onClose,
        actions = {
            AccentButton(stringResource(R.string.common_export), onClick = onExport, modifier = Modifier.padding(end = Spacing.sm), height = androidx.compose.ui.unit.Dp(34f))
        },
    ) {
        if (working != null) return@ToolPanel WorkingRow(working, boost::cancel)
        ui.said?.let { Text(it, style = ConcatType.label, color = ConcatColors.fg) }
        PanelLabel(stringResource(R.string.phonePublish_explain))
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            GhostButton(
                stringResource(R.string.phonePublish_chapters),
                onClick = { if (model != null) boost.chapters(model, language) { made -> change(notes.copy(description = withChapters(notes.description, made))) } },
                modifier = Modifier.weight(1f), enabled = model != null,
            )
            GhostButton(
                stringResource(if (copied) R.string.phonePublish_copied else R.string.phonePublish_copy),
                onClick = {
                    copyText(context, notes.title, notes.whole())
                    copied = true
                },
                modifier = Modifier.weight(1f), enabled = notes.whole().isNotBlank(),
            )
        }
        if (model == null) PanelLabel(stringResource(R.string.phoneClean_needsModel))
        OutlinedTextField(notes.title, { change(notes.copy(title = it)) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.phonePublish_videoTitle)) }, maxLines = 2)
        OutlinedTextField(notes.description, { change(notes.copy(description = it)) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.phonePublish_description)) }, maxLines = 8)
        OutlinedTextField(notes.tags, { change(notes.copy(tags = it)) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.phonePublish_tags)) }, maxLines = 3)
    }
}
