// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui.agents

import android.net.Uri
import app.concat.editor.agent.AgentNotice
import android.os.Build
import android.content.Context
import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.concat.editor.R
import app.concat.editor.concat
import app.concat.editor.linux.Chat
import app.concat.editor.linux.Said
import app.concat.editor.linux.StepKind
import app.concat.editor.linux.Who
import app.concat.editor.ui.components.ChoiceChip
import app.concat.editor.ui.components.GhostButton
import app.concat.editor.ui.icons.ConcatIcons
import app.concat.editor.ui.theme.ConcatColors
import app.concat.editor.ui.theme.ConcatType
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A conversation with an agent: what was said, what it does meanwhile in plain words, and where to write. */
@Composable
fun ChatPane(chat: Chat, requests: List<Pair<String, String>>, onAccount: () -> Unit, modifier: Modifier = Modifier) {
    val state by chat.state.collectAsStateWithLifecycle()
    val linux = LocalContext.current.concat.linux
    var accountless by remember(chat) { mutableStateOf(false) }
    LaunchedEffect(chat, state.since) { accountless = withContext(Dispatchers.IO) { linux.accountless(chat.agent) } }
    var words by rememberSaveable(chat, stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    // What goes with the next words, already copied, and how many are being copied.
    var files by remember(chat) { mutableStateOf(emptyList<File>()) }
    var copying by remember(chat) { mutableIntStateOf(0) }
    var refused by remember(chat) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun hand(uris: List<Uri>) {
        refused = false
        for (uri in uris) {
            copying++
            scope.launch {
                withContext(Dispatchers.IO) { runCatching { linux.take(uri, chat.project) } }
                    .onSuccess { files = files + it }
                    .onFailure { refused = true }
                copying--
            }
        }
    }
    val pickPictures = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(20), ::hand)
    val pickSounds = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), ::hand)
    // Asked once, with the first request: it is for leaving while the agent works.
    val context = LocalContext.current
    val askNotices = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    fun notices() {
        val asked = context.getSharedPreferences("agents", Context.MODE_PRIVATE)
        if (Build.VERSION.SDK_INT < 33 || AgentNotice.allowed(context) || asked.getBoolean("notices", false)) return
        asked.edit().putBoolean("notices", true).apply()
        askNotices.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    LaunchedEffect(Unit) { AgentNotice.clear(context) }
    val since = state.since
    val list = rememberLazyListState()
    // One's own words are always seen, wherever one had scrolled to.
    LaunchedEffect(since) { if (since != null) list.scrollToItem(0) }
    // A request is written for the person to read, change and send.
    fun write(text: String) {
        val whole = if (words.text.isBlank()) text else words.text.trimEnd() + "\n" + text
        words = TextFieldValue(whole, TextRange(whole.length))
    }
    Column(modifier) {
        if (state.said.isEmpty()) {
            Welcome(chat.agent.title, requests, ::write, Modifier.fillMaxWidth().weight(1f))
        } else {
            // Upside down, so it stays with the last words as they come.
            LazyColumn(
                Modifier.fillMaxWidth().weight(1f).padding(horizontal = 12.dp), state = list, reverseLayout = true,
                verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.Bottom),
            ) {
                if (since != null) item { Waiting(since, state.heard, state.said.lastOrNull()) }
                val newest = state.said.lastOrNull()
                items(state.said.asReversed()) { one ->
                    // What it is doing right now is said by the line that waits.
                    if (since == null || one !== newest || one.who != Who.Step) Line(one, onAccount)
                }
            }
        }
        // Not twice, when its answer just said so.
        if (accountless && since == null && state.said.lastOrNull()?.who != Who.Trouble) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).clip(RoundedCornerShape(12.dp)).background(ConcatColors.launchPanel).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(R.string.phoneChat_accountFirst, chat.agent.title), color = ConcatColors.fgMuted, fontSize = 13.sp)
                GhostButton(stringResource(R.string.phoneChat_account), onAccount, height = 36.dp)
            }
        }
        if (state.said.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) { for ((label, text) in requests) ChoiceChip(label, selected = false, onClick = { write(text) }) }
        }
        if (files.isNotEmpty() || copying > 0 || refused) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                for (file in files) Handed(file) {
                    files = files - file
                    scope.launch(Dispatchers.IO) { file.delete() }
                }
                if (copying > 0) {
                    CircularProgressIndicator(Modifier.size(16.dp), color = ConcatColors.accent, strokeWidth = 2.dp)
                    Text(stringResource(R.string.phoneChat_copying), color = ConcatColors.fgMuted, fontSize = 13.sp)
                }
                if (refused) Text(stringResource(R.string.phoneChat_notCopied), color = ConcatColors.warn, fontSize = 13.sp)
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, bottom = 8.dp, top = 4.dp), verticalAlignment = Alignment.Bottom) {
            Attach(
                onPictures = { pickPictures.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) },
                onSounds = { pickSounds.launch(arrayOf("audio/*")) },
            )
            val hint = stringResource(R.string.phoneChat_write)
            BasicTextField(
                words, { words = it },
                Modifier.weight(1f).heightIn(min = 48.dp, max = 160.dp).clip(RoundedCornerShape(24.dp)).background(ConcatColors.launchField)
                    .padding(horizontal = 16.dp, vertical = 14.dp).semantics { contentDescription = hint },
                textStyle = ConcatType.body.copy(color = ConcatColors.fg, fontSize = 15.sp), cursorBrush = SolidColor(ConcatColors.accent),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                decorationBox = { field ->
                    Box {
                        if (words.text.isEmpty()) Text(hint, color = ConcatColors.fgDim, fontSize = 15.sp)
                        field()
                    }
                },
            )
            val ready = (words.text.isNotBlank() || files.isNotEmpty()) && copying == 0
            Box(
                Modifier.padding(start = 8.dp).size(48.dp).clip(CircleShape)
                    .background(if (since != null || !ready) ConcatColors.launchRaised else ConcatColors.accent)
                    .clickable(enabled = since != null || ready) {
                        if (since != null) chat.stop() else {
                            chat.ask(words.text, files)
                            files = emptyList()
                            notices()
                            words = TextFieldValue()
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (since != null) Icon(ConcatIcons.Stop, stringResource(R.string.phoneChat_stop), tint = ConcatColors.fg, modifier = Modifier.size(20.dp))
                else Icon(ConcatIcons.Send, stringResource(R.string.phoneChat_send), tint = if (ready) ConcatColors.onAccent else ConcatColors.fgDim, modifier = Modifier.size(22.dp))
            }
        }
    }
}

/** What may be handed over with the words: from the gallery, or sounds from the files. */
@Composable
private fun Attach(onPictures: () -> Unit, onSounds: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, modifier = Modifier.size(48.dp)) { Icon(ConcatIcons.Plus, stringResource(R.string.phoneChat_attach), tint = ConcatColors.fgMuted) }
        DropdownMenu(open, onDismissRequest = { open = false }, containerColor = ConcatColors.raised) {
            for ((label, go) in listOf(R.string.phoneChat_pictures to onPictures, R.string.phoneChat_sounds to onSounds)) {
                DropdownMenuItem(
                    text = { Text(stringResource(label), color = ConcatColors.fg) },
                    onClick = {
                        open = false
                        go()
                    },
                )
            }
        }
    }
}

/** A file to go with the next words, and the way to leave it out. */
@Composable
private fun Handed(file: File, onRemove: () -> Unit) {
    Row(
        Modifier.clip(RoundedCornerShape(12.dp)).background(ConcatColors.launchPanel).padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(file.name, color = ConcatColors.fg, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 180.dp))
        IconButton(onClick = onRemove, modifier = Modifier.size(40.dp)) {
            Icon(ConcatIcons.Close, stringResource(R.string.phoneChat_leaveOut, file.name), tint = ConcatColors.fgMuted, modifier = Modifier.size(16.dp))
        }
    }
}

/** A chat with nothing in it: what may be asked. */
@Composable
private fun Welcome(agent: String, requests: List<Pair<String, String>>, onWrite: (String) -> Unit, modifier: Modifier) {
    LazyColumn(modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.phoneChat_welcome), color = ConcatColors.fg, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                Text(stringResource(R.string.phoneChat_welcomeText, agent), color = ConcatColors.fgMuted, fontSize = 13.sp)
            }
        }
        items(requests) { (label, text) ->
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(ConcatColors.launchPanel).clickable { onWrite(text) }.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(label, color = ConcatColors.fg, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Text(text, color = ConcatColors.fgMuted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** What it is doing, and for how long it has been at it. */
@Composable
private fun Waiting(since: Long, heard: Long, last: Said?) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(since) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1000)
        }
    }
    val seconds = ((now - since) / 1000).coerceAtLeast(0)
    val doing = if (last?.who == Who.Step) stepName(last.text) else stringResource(R.string.phoneChat_thinking)
    Column(Modifier.padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CircularProgressIndicator(Modifier.size(16.dp), color = ConcatColors.accent, strokeWidth = 2.dp)
            Text("$doing · ${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}", color = ConcatColors.fgMuted, fontSize = 13.sp)
        }
        // A tool may take as long as it needs; words do not.
        if (last?.who != Who.Step && now - heard > 120_000) Text(stringResource(R.string.phoneChat_quiet), color = ConcatColors.fgDim, fontSize = 12.sp)
    }
}

@Composable
private fun Line(one: Said, onAccount: () -> Unit) {
    when (one.who) {
        Who.Me -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            SelectionContainer {
                Text(
                    (listOf(one.text).filter { it.isNotEmpty() } + one.files.map { "+ $it" }).joinToString("\n"),
                    color = ConcatColors.fg, fontSize = 15.sp, lineHeight = 21.sp,
                    modifier = Modifier.padding(start = 40.dp).widthIn(max = 520.dp).clip(RoundedCornerShape(16.dp)).background(ConcatColors.fieldActive)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
        }
        Who.Agent -> SelectionContainer {
            Text(remember(one.text) { styled(one.text) }, color = ConcatColors.fg, fontSize = 15.sp, lineHeight = 22.sp, modifier = Modifier.fillMaxWidth())
        }
        Who.Step -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(ConcatIcons.Check, null, tint = ConcatColors.accent, modifier = Modifier.size(14.dp))
            Text(stepName(one.text) + if (one.times > 1) " ×${one.times}" else "", color = ConcatColors.fgDim, fontSize = 13.sp)
        }
        Who.Stopped -> Text(stringResource(R.string.phoneChat_stopped), color = ConcatColors.fgDim, fontSize = 13.sp)
        Who.Trouble -> Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(ConcatColors.launchPanel).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val account = ACCOUNT.containsMatchIn(one.text) && !LIMIT.containsMatchIn(one.text)
            Text(stringResource(when {
                LIMIT.containsMatchIn(one.text) -> R.string.phoneChat_limit
                account -> R.string.phoneChat_noAccount
                else -> R.string.phoneChat_trouble
            }), color = ConcatColors.warn, fontSize = 14.sp)
            SelectionContainer { Text(one.text, color = ConcatColors.fgMuted, fontSize = 12.sp) }
            if (account) GhostButton(stringResource(R.string.phoneChat_account), onAccount, height = 36.dp)
        }
    }
}

private val LIMIT = Regex("(?i)limit reached|limit exceeded|usage limit|rate.?limit|quota|hit your .{0,20}limit|credit balance")

/** Troubles that end by signing in. */
private val ACCOUNT = Regex("(?i)log ?in\\b|logged|\\bsign(ed)? in|\\bauth|api.?key|unauthorized|credential|\\b401\\b")

@Composable
private fun stepName(name: String): String = stringResource(
    when (runCatching { StepKind.valueOf(name) }.getOrDefault(StepKind.Other)) {
        StepKind.Read -> R.string.phoneSteps_read
        StepKind.Measure -> R.string.phoneSteps_measure
        StepKind.Hear -> R.string.phoneSteps_hear
        StepKind.Pauses -> R.string.phoneSteps_pauses
        StepKind.Scenes -> R.string.phoneSteps_scenes
        StepKind.Look -> R.string.phoneSteps_look
        StepKind.Cut -> R.string.phoneSteps_cut
        StepKind.Captions -> R.string.phoneSteps_captions
        StepKind.Title -> R.string.phoneSteps_title
        StepKind.Cutout -> R.string.phoneSteps_cutout
        StepKind.Levels -> R.string.phoneSteps_levels
        StepKind.Colour -> R.string.phoneSteps_colour
        StepKind.Voice -> R.string.phoneSteps_voice
        StepKind.Support -> R.string.phoneSteps_support
        StepKind.Add -> R.string.phoneSteps_add
        StepKind.Edit -> R.string.phoneSteps_edit
        StepKind.Undo -> R.string.phoneSteps_undo
        StepKind.Save -> R.string.phoneSteps_save
        StepKind.Export -> R.string.phoneSteps_export
        StepKind.Animate -> R.string.phoneSteps_animate
        StepKind.Shell -> R.string.phoneSteps_shell
        StepKind.File -> R.string.phoneSteps_file
        StepKind.Web -> R.string.phoneSteps_web
        StepKind.Other -> R.string.phoneSteps_other
    },
)

private val INLINE = Regex("\\*\\*(.+?)\\*\\*|`([^`]+)`")

/** The little of Markdown that agents write in: titles, bold, code and lists. The rest stays as it is. */
internal fun styled(text: String): AnnotatedString = buildAnnotatedString {
    var code = false
    var first = true
    for (raw in text.trim().lines()) {
        if (raw.trimStart().startsWith("```")) {
            code = !code
            continue
        }
        if (!first) append('\n')
        first = false
        if (code) {
            withStyle(SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp)) { append(raw) }
            continue
        }
        val title = raw.startsWith("#")
        val line = (if (title) raw.trimStart('#').trim() else raw).replace(Regex("^(\\s*)[-*] "), "$1• ")
        if (title) pushStyle(SpanStyle(fontWeight = FontWeight.SemiBold, fontSize = 17.sp))
        var at = 0
        for (found in INLINE.findAll(line)) {
            append(line.substring(at, found.range.first))
            val bold = found.groupValues[1]
            if (bold.isNotEmpty()) withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(bold) }
            else withStyle(SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = ConcatColors.accentHover)) { append(found.groupValues[2]) }
            at = found.range.last + 1
        }
        append(line.substring(at))
        if (title) pop()
    }
}

/** What else may be done with a conversation. */
@Composable
internal fun ChatMenu(chat: Chat, onTerminal: () -> Unit) {
    val state by chat.state.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(ConcatIcons.More, stringResource(R.string.phoneChat_more), tint = ConcatColors.fg) }
        DropdownMenu(open, onDismissRequest = { open = false }, containerColor = ConcatColors.raised) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.phoneChat_new), color = ConcatColors.fg) }, enabled = state.since == null && state.said.isNotEmpty(),
                onClick = {
                    open = false
                    chat.clear()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.phoneChat_terminal), color = ConcatColors.fg) },
                onClick = {
                    open = false
                    onTerminal()
                },
            )
        }
    }
}
