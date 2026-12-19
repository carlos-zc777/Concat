// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

package app.concat.editor.ui.settings

import android.app.Application
import android.content.ClipData
import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import app.concat.editor.R
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.OutlinedTextField
import app.concat.editor.ui.editor.SimpleMode
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.concat.editor.BuildConfig
import app.concat.editor.api.ModelInfo
import app.concat.editor.api.VersionInfo
import app.concat.editor.concat
import app.concat.editor.storage.Space
import app.concat.editor.models.sizeLabel
import app.concat.editor.ui.Palette
import app.concat.editor.ui.Updates
import app.concat.editor.ui.editor.ModelFacts
import app.concat.editor.ui.icons.ConcatIcons
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class SettingsViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application.concat
    val models = app.models
    val fake get() = app.api.engine.isFake
    val agents = app.agents

    fun setAgents(on: Boolean) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { agents.set(on) }
    }

    fun newAgentKey() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { agents.newKey() }
    }
    private val _version = MutableStateFlow<VersionInfo?>(null)
    val version: StateFlow<VersionInfo?> = _version

    /** What Corte keeps on the phone, once measured; and how much the last cleaning freed. */
    private val _space = MutableStateFlow<Space.Report?>(null)
    val space: StateFlow<Space.Report?> = _space
    private val _freed = MutableStateFlow<Long?>(null)
    val freed: StateFlow<Long?> = _freed
    private val _cleaning = MutableStateFlow(false)
    val cleaning: StateFlow<Boolean> = _cleaning

    fun measureSpace() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            _space.value = runCatching { Space.measure(getApplication()) }.getOrNull()
        }
    }

    fun cleanSpace() {
        if (_cleaning.value) return
        _cleaning.value = true
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            _freed.value = runCatching { Space.clean(getApplication()) }.getOrDefault(0L)
            _space.value = runCatching { Space.measure(getApplication()) }.getOrNull()
            _cleaning.value = false
        }
    }

    fun load() {
        models.refresh()
        viewModelScope.launch {
            _version.value = try {
                app.api.version()
            } catch (_: Exception) {
                null
            }
        }
    }
}

/**
 * Settings: the speech models (download, delete) and what this build is.
 * There is no log to share: the API offers none, so the engine's lines go
 * to logcat only.
 */
@Composable
fun SettingsScreen(onBack: () -> Unit, onAgents: () -> Unit = {}, onGuide: () -> Unit = {}, model: SettingsViewModel = viewModel()) {
    val models by model.models.state.collectAsStateWithLifecycle()
    val version by model.version.collectAsStateWithLifecycle()
    var deleting by remember { mutableStateOf<ModelInfo?>(null) }
    LaunchedEffect(Unit) { model.load() }
    BackHandler(onBack = onBack)

    Column(Modifier.fillMaxSize().background(Palette.background).safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(ConcatIcons.ChevronLeft, contentDescription = stringResource(R.string.phoneCommon_back), tint = Palette.text)
            }
            Text(stringResource(R.string.common_settings), color = Palette.text, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
        }
        LazyColumn(
            Modifier.fillMaxSize().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { Heading(stringResource(R.string.settings_language)) }
            item { LanguageRow() }
            item { Heading(stringResource(R.string.phoneSimple_heading)) }
            item { SimpleRow() }
            item { Heading(stringResource(R.string.phoneSpace_title)) }
            item { SpaceCard(model) }
            item { Heading(stringResource(R.string.phoneSettings_captionsModels)) }
            items(models.info.transcribers, key = { "t-${it.id}" }) { info ->
                ModelRow(info, models.downloads[info.id]?.fraction, onDownload = { model.models.download(info) }, onDelete = { deleting = info })
            }
            item { Heading(stringResource(R.string.phoneSettings_readAloudModels)) }
            items(models.info.speech, key = { "s-${it.id}" }) { info ->
                ModelRow(info, models.downloads[info.id]?.fraction, onDownload = { model.models.download(info) }, onDelete = { deleting = info })
            }
            if (!models.loaded) item { Text(stringResource(R.string.phoneCommon_loading), color = Palette.muted, fontSize = 12.sp) }
            item { Heading(stringResource(R.string.phoneAgent_title)) }
            item {
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Palette.surface).clickable(onClick = onAgents).padding(12.dp),
                ) {
                    Text(stringResource(R.string.phoneAgents_open), color = Palette.text, fontWeight = FontWeight.Medium)
                    Text(stringResource(R.string.phoneAgents_openExplain), color = Palette.muted, fontSize = 12.sp)
                }
            }
            item { AgentCard(model) }
            item { Heading(stringResource(R.string.phoneGuide_title)) }
            item {
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Palette.surface).clickable(onClick = onGuide).padding(12.dp),
                ) {
                    Text(stringResource(R.string.phoneGuide_open), color = Palette.text, fontWeight = FontWeight.Medium)
                    Text(stringResource(R.string.phoneGuide_openExplain), color = Palette.muted, fontSize = 12.sp)
                }
            }
            item { Heading(stringResource(R.string.phoneUpdate_heading)) }
            item { UpdateRow() }
            item { Heading(stringResource(R.string.settings_about)) }
            item {
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Palette.surface).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    About(stringResource(R.string.phoneSettings_app), BuildConfig.VERSION_NAME)
                    // The AGPL's due: whose work this is, its licence and its source.
                    Text(stringResource(R.string.phoneSettings_basedOn), color = Palette.muted, fontSize = 12.sp)
                    Text("github.com/carlos-zc777/Concat", color = Palette.muted, fontSize = 12.sp)
                    Text(stringResource(R.string.phoneAgents_credits), color = Palette.muted, fontSize = 12.sp)
                    // What a bug report needs, kept off the screen: copied whole.
                    val context = LocalContext.current
                    var copied by remember { mutableStateOf(false) }
                    TextButton(onClick = {
                        val details = detailsOf(version, model.fake).joinToString("\n")
                        context.getSystemService(android.content.ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText("Corte", details))
                        copied = true
                    }) {
                        Text(stringResource(if (copied) R.string.phoneSettings_copied else R.string.phoneSettings_copyDetails))
                    }
                }
            }
            item {
                var reporting by remember { mutableStateOf(false) }
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Palette.surface).clickable { reporting = true }.padding(12.dp),
                ) {
                    Text(stringResource(R.string.phoneReport_title), color = Palette.text, fontWeight = FontWeight.Medium)
                    Text(stringResource(R.string.phoneReport_explain), color = Palette.muted, fontSize = 12.sp)
                }
                if (reporting) ReportDialog(details = detailsOf(version, model.fake), onDismiss = { reporting = false })
            }
            item {
                val context = LocalContext.current
                var noLog by remember { mutableStateOf(false) }
                OutlinedButton(onClick = { noLog = !shareLatestLog(context) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.phoneSettings_shareLog))
                }
                if (noLog) Text(stringResource(R.string.phoneSettings_noLog), color = Palette.muted, fontSize = 12.sp)
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    deleting?.let { info ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            confirmButton = {
                TextButton(onClick = {
                    model.models.delete(info)
                    deleting = null
                }) { Text(stringResource(R.string.common_delete)) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.phoneSettings_keep)) } },
            text = { Text(stringResource(R.string.phoneSettings_deleteModel, info.label, sizeLabel(info.sizeBytes))) },
        )
    }
    models.error?.let { message ->
        AlertDialog(
            onDismissRequest = model.models::dismissError,
            confirmButton = { TextButton(onClick = model.models::dismissError) { Text(stringResource(R.string.phoneCommon_ok)) } },
            text = { Text(message) },
        )
    }
}

/** The app's language: the phone's own, or one of the 27 Corte speaks. */
@Composable
private fun LanguageRow() {
    val context = LocalContext.current
    val activity = context as? Activity ?: return
    val tags = stringArrayResource(R.array.concat_language_tags)
    val names = stringArrayResource(R.array.concat_language_names)
    val phone = stringResource(R.string.settings_phoneLanguage)
    var choosing by remember { mutableStateOf(false) }
    val picked = AppLanguage.picked(context)
    val shown = picked?.let { tag -> tags.indexOfFirst { it.equals(tag, ignoreCase = true) }.takeIf { it >= 0 }?.let { names[it] } } ?: phone
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Palette.surface)
            .clickable { choosing = true }.padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(shown, color = Palette.text, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Icon(ConcatIcons.ChevronRight, contentDescription = null, tint = Palette.muted)
    }
    if (choosing) {
        AlertDialog(
            onDismissRequest = { choosing = false },
            confirmButton = {},
            title = { Text(stringResource(R.string.settings_language)) },
            text = {
                LazyColumn {
                    item { LanguageChoice(phone, picked == null) { choosing = false; AppLanguage.pick(activity, null) } }
                    items(tags.indices.toList()) { i ->
                        LanguageChoice(names[i], picked.equals(tags[i], ignoreCase = true)) {
                            choosing = false
                            AppLanguage.pick(activity, tags[i])
                        }
                    }
                }
            },
        )
    }
}

@Composable
private fun LanguageChoice(name: String, chosen: Boolean, onClick: () -> Unit) =
    Text(
        name,
        color = if (chosen) Palette.accent else Palette.text,
        fontSize = 15.sp,
        fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Normal,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp),
    )

/** Whether Corte asks for newer versions by itself, and asking now. */
@Composable
private fun UpdateRow() {
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var wanted by remember { mutableStateOf(Updates.wanted(context)) }
    var said by remember { mutableStateOf<String?>(null) }
    var page by remember { mutableStateOf<String?>(null) }
    var asking by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Palette.surface).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth().toggleable(value = wanted, role = Role.Switch, onValueChange = {
                wanted = it
                Updates.setWanted(context, it)
            }),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.phoneUpdate_wanted), color = Palette.text, fontWeight = FontWeight.Medium)
                Text(stringResource(R.string.phoneUpdate_wantedExplain), color = Palette.muted, fontSize = 12.sp)
            }
            Switch(checked = wanted, onCheckedChange = null)
        }
        said?.let { Text(it, color = Palette.muted, fontSize = 12.sp) }
        OutlinedButton(
            onClick = {
                page?.let { found ->
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(found)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    return@OutlinedButton
                }
                asking = true
                scope.launch {
                    runCatching { Updates.ask() }
                        .onSuccess { found ->
                            page = found?.page
                            said = if (found == null) context.getString(R.string.phoneUpdate_none) else context.getString(R.string.phoneUpdate_title, found.version)
                        }
                        .onFailure { said = context.getString(R.string.phoneUpdate_noNetwork) }
                    asking = false
                }
            },
            enabled = !asking, modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(if (page != null) R.string.phoneUpdate_get else R.string.phoneUpdate_ask)) }
    }
}

/** The door AI agents edit through: on or off, and how to set an agent up with it. */
@Composable
private fun AgentCard(model: SettingsViewModel) {
    val door by model.agents.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Palette.surface).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // The whole row is the switch: a tap on the words turns it too.
        Row(
            Modifier.fillMaxWidth().toggleable(
                value = door.on,
                role = Role.Switch,
                onValueChange = { copied = false; model.setAgents(it) },
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.phoneAgent_allow), color = Palette.text, fontWeight = FontWeight.Medium)
                Text(stringResource(R.string.phoneAgent_explain), color = Palette.muted, fontSize = 12.sp)
            }
            Switch(checked = door.on, onCheckedChange = null)
        }
        door.error?.let { Text(stringResource(R.string.phoneAgent_failed, it), color = Palette.muted, fontSize = 12.sp) }
        if (door.on) {
            About(stringResource(R.string.phoneAgent_address), door.address)
            About(stringResource(R.string.phoneAgent_key), door.token)
            Text(stringResource(R.string.phoneAgent_howTo), color = Palette.muted, fontSize = 12.sp)
            OutlinedButton(
                onClick = {
                    context.getSystemService(android.content.ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("Corte", door.claudeCommand))
                    copied = true
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(if (copied) R.string.phoneSettings_copied else R.string.phoneAgent_copyCommand)) }
            TextButton(onClick = { copied = false; model.newAgentKey() }) { Text(stringResource(R.string.phoneAgent_newKey)) }
        }
    }
}

/** Space: what each part of Corte takes, and one button for what can go. */
@Composable
private fun SpaceCard(model: SettingsViewModel) {
    val report by model.space.collectAsStateWithLifecycle()
    val freed by model.freed.collectAsStateWithLifecycle()
    val cleaning by model.cleaning.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { model.measureSpace() }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Palette.surface).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val now = report
        if (now == null) {
            Text(stringResource(R.string.phoneSpace_measuring), color = Palette.muted, fontSize = 13.sp)
            return@Column
        }
        Text(stringResource(R.string.phoneSpace_total, spaceLabel(now.total)), color = Palette.text, fontWeight = FontWeight.Medium)
        for (part in now.parts.filter { it.bytes > 0 }.sortedByDescending { it.bytes }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(SPACE_PARTS.getValue(part.key)), color = Palette.text, fontSize = 13.sp)
                    when {
                        part.spare > 0 -> Text(stringResource(R.string.phoneSpace_spare, spaceLabel(part.spare)), color = Palette.accent, fontSize = 11.sp)
                        part.key in SPACE_HINTS -> Text(stringResource(SPACE_HINTS.getValue(part.key)), color = Palette.muted, fontSize = 11.sp)
                    }
                }
                Text(spaceLabel(part.bytes), color = Palette.muted, fontSize = 13.sp)
            }
        }
        freed?.let {
            Text(
                if (it > 0) stringResource(R.string.phoneSpace_cleaned, spaceLabel(it)) else stringResource(R.string.phoneSpace_nothing),
                color = Palette.accent, fontSize = 12.sp,
            )
        }
        OutlinedButton(onClick = model::cleanSpace, enabled = !cleaning && now.spare > 0, modifier = Modifier.fillMaxWidth()) {
            Text(
                when {
                    cleaning -> stringResource(R.string.phoneSpace_cleaning)
                    now.spare > 0 -> stringResource(R.string.phoneSpace_clean, spaceLabel(now.spare))
                    else -> stringResource(R.string.phoneSpace_nothing)
                },
            )
        }
        Text(stringResource(R.string.phoneSpace_safe), color = Palette.muted, fontSize = 11.sp)
    }
}

private val SPACE_PARTS = mapOf(
    Space.PROJECTS to R.string.phoneSpace_projects,
    Space.PREVIEWS to R.string.phoneSpace_previews,
    Space.IMPORTED to R.string.phoneSpace_imported,
    Space.EXPORTS to R.string.phoneSpace_exports,
    Space.LINUX to R.string.phoneSpace_linux,
    Space.AGENTS_WORK to R.string.phoneSpace_agentsWork,
    Space.MODELS to R.string.phoneSpace_models,
    Space.TEMPORARY to R.string.phoneSpace_temporary,
)

private val SPACE_HINTS = mapOf(
    Space.PREVIEWS to R.string.phoneSpace_previewsHint,
    Space.LINUX to R.string.phoneSpace_linuxHint,
    Space.MODELS to R.string.phoneSpace_modelsHint,
)

private fun spaceLabel(bytes: Long): String = when {
    bytes >= 1_000_000_000 -> "%.1f GB".format(bytes / 1e9)
    bytes >= 1_000_000 -> "${bytes / 1_000_000} MB"
    else -> "${(bytes / 1000).coerceAtLeast(1)} KB"
}

@Composable
private fun Heading(text: String) =
    Text(text, color = Palette.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 16.dp, bottom = 4.dp))

@Composable
private fun About(label: String, value: String) {
    Row {
        Text(label, color = Palette.muted, fontSize = 13.sp, modifier = Modifier.width(88.dp))
        Text(value, color = Palette.text, fontSize = 13.sp)
    }
}

@Composable
private fun ModelRow(info: ModelInfo, progress: Float?, onDownload: () -> Unit, onDelete: () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Palette.surface).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(info.label, color = Palette.text, fontWeight = FontWeight.Medium)
                ModelFacts(info)
            }
            when {
                progress != null -> Text("${(progress * 100).toInt()}%", color = Palette.accent, fontSize = 12.sp)
                info.downloaded && info.sizeBytes > 0 -> OutlinedButton(onClick = onDelete) { Text(stringResource(R.string.common_delete)) }
                info.downloaded -> Text(stringResource(R.string.phoneSettings_ready), color = Palette.muted, fontSize = 12.sp)
                else -> OutlinedButton(onClick = onDownload) { Text(stringResource(R.string.settings_download)) }
            }
        }
        if (progress != null) {
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        }
    }
}

/**
 * Hands this run's log - the newest file in the engine's log folder - to
 * the share sheet, for a bug report. False when there is none.
 */
private fun shareLatestLog(context: Context): Boolean {
    val folder = File(context.filesDir, "app.concat.editor/logs")
    val newest = folder.listFiles { file -> file.isFile && file.name.endsWith(".log") }
        ?.maxByOrNull { it.lastModified() }
        ?: return false
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", newest)
    val send = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.phoneSettings_logSubject, newest.name))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    // The chooser reads the file too, for its preview; the grant reaches
    // it through the clip.
    send.clipData = ClipData.newRawUri(newest.name, uri)
    context.startActivity(Intent.createChooser(send, context.getString(R.string.phoneSettings_shareLog)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    return true
}

/** What a bug report needs to know of this build and this phone. */
private fun detailsOf(version: VersionInfo?, fake: Boolean): List<String> = listOf(
    "Corte ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}, Concat ${BuildConfig.CONCAT_VERSION})",
    "Engine ${version?.concat ?: "?"}, API ${version?.apiVersion ?: "?"}" + if (fake) ", in memory" else "",
    "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})",
    "ABI ${android.os.Build.SUPPORTED_ABIS.firstOrNull() ?: "?"}",
)

/** Simple mode on or off: fewer tools in the editor's bar. */
@Composable
private fun SimpleRow() {
    val context = LocalContext.current
    val on = SimpleMode.isOn(context)
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Palette.surface)
            .clickable { SimpleMode.set(context, !on) }.padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.phoneSimple_title), color = Palette.text, fontWeight = FontWeight.Medium)
            Text(stringResource(R.string.phoneSimple_explain), color = Palette.muted, fontSize = 12.sp)
        }
        Switch(checked = on, onCheckedChange = { SimpleMode.set(context, it) })
    }
}

/** What happened, in the person's words, then the share sheet with the report. */
@Composable
private fun ReportDialog(details: List<String>, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var said by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.phoneReport_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.phoneReport_ask), color = Palette.muted, fontSize = 13.sp)
                OutlinedTextField(
                    value = said,
                    onValueChange = { said = it.take(2000) },
                    placeholder = { Text(stringResource(R.string.phoneReport_hint)) },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(stringResource(R.string.phoneReport_private), color = Palette.muted, fontSize = 12.sp)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                Report.share(context, said, details)
                onDismiss()
            }) { Text(stringResource(R.string.phoneReport_send)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}
