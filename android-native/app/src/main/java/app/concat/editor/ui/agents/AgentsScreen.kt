// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui.agents

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.concat.editor.R
import app.concat.editor.concat
import app.concat.editor.linux.Agent
import app.concat.editor.linux.Agents
import app.concat.editor.linux.LinuxSession
import app.concat.editor.linux.LinuxState
import app.concat.editor.ui.components.AccentButton
import app.concat.editor.ui.components.ChoiceChip
import app.concat.editor.ui.components.GhostButton
import app.concat.editor.ui.icons.ConcatIcons
import app.concat.editor.ui.theme.ConcatColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The AI agents: which to install, and the terminal of the one that is open.
 * Over the editor ([editing]) going back shows the video while the agent
 * goes on with it.
 */
@Composable
fun AgentsScreen(editing: Boolean, onBack: () -> Unit) {
    val app = LocalContext.current.concat
    val linux = app.linux
    val state by linux.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var shown by remember { mutableStateOf<LinuxSession?>(null) }
    var trouble by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { linux.refresh() }
        // Come back from the video to what was open.
        if (editing && shown == null) shown = linux.state.value.sessions.values.lastOrNull { it.running.value }
    }
    fun open(agent: Agent?) {
        trouble = null
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { linux.open(agent) } }
                .onSuccess { shown = it }
                .onFailure { trouble = it.message ?: it.toString() }
        }
    }
    val session = shown
    // The terminal's keyboard does not stay over the list.
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(session == null) { if (session == null) keyboard?.hide() }
    BackHandler { if (session != null && !editing) shown = null else onBack() }
    Column(
        Modifier.fillMaxSize().background(ConcatColors.page)
            // What is under it takes no touches.
            .clickable(remember { MutableInteractionSource() }, indication = null) {}
            .safeDrawingPadding().imePadding(),
    ) {
        Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { if (session != null) shown = null else onBack() }) {
                Icon(ConcatIcons.ChevronLeft, stringResource(R.string.phoneCommon_back), tint = ConcatColors.fg)
            }
            val title = session?.let { open -> linux.agents().firstOrNull { it.id == open.agentId }?.title ?: stringResource(R.string.phoneAgents_shell) }
            Text(
                title ?: stringResource(R.string.phoneAgent_title), color = ConcatColors.fg, fontWeight = FontWeight.SemiBold, fontSize = 18.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            if (session != null) {
                TextButton(onClick = {
                    linux.close(session)
                    shown = null
                }) { Text(stringResource(R.string.phoneAgent_close), color = ConcatColors.fgMuted) }
                if (editing) AccentButton(stringResource(R.string.phoneAgents_seeVideo), onBack, Modifier.padding(end = 8.dp), height = 34.dp)
            }
        }
        if (session != null) {
            // A plain shell would run them as commands.
            val running by session.running.collectAsStateWithLifecycle()
            if (running && linux.agents().any { it.id == session.agentId }) Requests(animated = Agents.animations.id in state.agents, onWrite = session::paste)
            TerminalPane(session, Modifier.fillMaxWidth().weight(1f))
        } else {
            AgentList(state, linux.agents(), trouble, ::open)
        }
    }
}

/** Things people ask for, written into the agent's line by a tap and sent by the person. */
private val REQUESTS = listOf(
    R.string.phoneRequests_director to R.string.phoneRequests_directorText,
    R.string.phoneRequests_check to R.string.phoneRequests_checkText,
    R.string.phoneRequests_clean to R.string.phoneRequests_cleanText,
    R.string.phoneRequests_captions to R.string.phoneRequests_captionsText,
    R.string.phoneRequests_hook to R.string.phoneRequests_hookText,
    R.string.phoneRequests_zooms to R.string.phoneRequests_zoomsText,
    R.string.phoneRequests_chapters to R.string.phoneRequests_chaptersText,
)

@Composable
private fun Requests(animated: Boolean, onWrite: (String) -> Unit) {
    val animation = R.string.phoneRequests_animation to R.string.phoneRequests_animationText
    val texts = (if (animated) REQUESTS + animation else REQUESTS).map { (label, text) -> stringResource(label) to stringResource(text) }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for ((label, text) in texts) ChoiceChip(label, selected = false, onClick = { onWrite(text) })
    }
}

@Composable
private fun AgentList(state: LinuxState, agents: List<Agent>, trouble: String?, onOpen: (Agent?) -> Unit) {
    val linux = LocalContext.current.concat.linux
    var adding by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    // The list again when one of the person's own comes or goes.
    var changes by remember { mutableStateOf(0) }
    val shown = remember(agents, changes) { linux.agents() }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Text(stringResource(R.string.phoneAgents_explain), color = ConcatColors.fgMuted, fontSize = 13.sp, modifier = Modifier.padding(bottom = 4.dp)) }
        if (!state.possible) item { Text(stringResource(R.string.phoneAgents_notPossible), color = ConcatColors.warn, fontSize = 13.sp) }
        if (!state.installed && state.possible) item { Text(stringResource(R.string.phoneAgents_firstTime), color = ConcatColors.fgMuted, fontSize = 13.sp) }
        (trouble ?: state.error)?.let { item { Text(stringResource(R.string.phoneAgents_failed, it), color = ConcatColors.warn, fontSize = 12.sp) } }
        if (state.installing == "") item { Text(state.step, color = ConcatColors.fgMuted, fontSize = 13.sp) }
        items(shown, key = { it.id }) { agent ->
            Card {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(agent.title, color = ConcatColors.fg, fontWeight = FontWeight.Medium, fontSize = 16.sp)
                        val line = if (agent.custom) agent.command else agent.maker
                        Text(line, color = ConcatColors.fgMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (agent.custom && state.installing == null) {
                        IconButton(onClick = {
                            linux.forget(agent)
                            changes++
                        }) { Icon(ConcatIcons.Trash, stringResource(R.string.common_delete), tint = ConcatColors.fgMuted) }
                    }
                    when {
                        state.installing == agent.id -> TextButton(onClick = linux::cancel) { Text(stringResource(R.string.common_cancel)) }
                        agent.id in state.agents -> AccentButton(
                            stringResource(if (state.sessions[agent.id]?.running?.value == true) R.string.phoneAgents_resume else R.string.phoneAgents_start),
                            onClick = { onOpen(agent) }, height = 36.dp,
                        )
                        else -> GhostButton(
                            stringResource(R.string.phoneAgents_install), onClick = { linux.install(agent) },
                            enabled = state.possible && state.installing == null, height = 36.dp,
                        )
                    }
                }
                if (state.installing == agent.id) Progress(state)
            }
        }
        if (state.possible) item { Animations(state) }
        if (state.possible) {
            item {
                GhostButton(
                    stringResource(R.string.phoneAgents_other), onClick = { adding = true }, modifier = Modifier.fillMaxWidth(),
                    enabled = state.installing == null, icon = ConcatIcons.Plus,
                )
            }
        }
        if (state.installed && state.installing == null) {
            item { GhostButton(stringResource(R.string.phoneAgents_shell), onClick = { onOpen(null) }, modifier = Modifier.fillMaxWidth()) }
            item {
                TextButton(onClick = { removing = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.phoneAgents_remove), color = ConcatColors.danger)
                }
            }
        }
        item { Text(stringResource(R.string.phoneAgents_account), color = ConcatColors.fgMuted, fontSize = 12.sp, modifier = Modifier.padding(vertical = 12.dp)) }
    }
    if (adding) {
        OtherAgent(onDismiss = { adding = false }) { title, install, command ->
            adding = false
            val agent = linux.add(title, install, command)
            changes++
            linux.install(agent)
        }
    }
    if (removing) {
        AlertDialog(
            onDismissRequest = { removing = false },
            title = { Text(stringResource(R.string.phoneAgents_remove)) },
            text = { Text(stringResource(R.string.phoneAgents_removeExplain)) },
            confirmButton = {
                TextButton(onClick = {
                    removing = false
                    linux.remove()
                }) { Text(stringResource(R.string.common_delete), color = ConcatColors.danger) }
            },
            dismissButton = { TextButton(onClick = { removing = false }) { Text(stringResource(R.string.common_cancel)) } },
        )
    }
}

/** Remotion, for whoever wants animations: about a gigabyte, so never unasked. */
@Composable
private fun Animations(state: LinuxState) {
    val linux = LocalContext.current.concat.linux
    val tool = Agents.animations
    val there = tool.id in state.agents
    Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                Text(stringResource(R.string.phoneAnimations_title), color = ConcatColors.fg, fontWeight = FontWeight.Medium, fontSize = 16.sp)
                Text(
                    stringResource(if (there) R.string.phoneAnimations_ready else R.string.phoneAnimations_explain),
                    color = ConcatColors.fgMuted, fontSize = 12.sp,
                )
            }
            when {
                state.installing == tool.id -> TextButton(onClick = linux::cancel) { Text(stringResource(R.string.common_cancel)) }
                there -> Icon(ConcatIcons.Check, stringResource(R.string.phoneAnimations_installed), tint = ConcatColors.accent)
                else -> GhostButton(
                    stringResource(R.string.phoneAgents_install), onClick = { linux.install(tool) },
                    enabled = state.installing == null, height = 36.dp,
                )
            }
        }
        if (state.installing == tool.id) Progress(state)
    }
}

/** How an install is going. */
@Composable
private fun Progress(state: LinuxState) {
    Spacer(Modifier.height(8.dp))
    Text(state.step, color = ConcatColors.fg, fontSize = 13.sp)
    if (state.detail.isNotEmpty()) Text(state.detail, color = ConcatColors.fgMuted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Spacer(Modifier.height(6.dp))
    val fraction = state.fraction
    if (fraction != null) {
        LinearProgressIndicator({ fraction }, Modifier.fillMaxWidth(), color = ConcatColors.accent, trackColor = ConcatColors.raised)
    } else {
        LinearProgressIndicator(Modifier.fillMaxWidth(), color = ConcatColors.accent, trackColor = ConcatColors.raised)
    }
}

@Composable
private fun Card(content: @Composable () -> Unit) =
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(ConcatColors.launchPanel).padding(12.dp)) { content() }

/** Any agent Corte does not know: its name, what installs it and what opens it, from its maker's page. */
@Composable
private fun OtherAgent(onDismiss: () -> Unit, onAdd: (String, String, String) -> Unit) {
    var title by remember { mutableStateOf("") }
    var install by remember { mutableStateOf("") }
    var command by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.phoneAgents_other)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.phoneAgents_otherExplain), fontSize = 13.sp)
                OutlinedTextField(title, { title = it }, label = { Text(stringResource(R.string.phoneAgents_otherName)) }, singleLine = true)
                OutlinedTextField(install, { install = it }, label = { Text(stringResource(R.string.phoneAgents_otherInstall)) })
                OutlinedTextField(command, { command = it }, label = { Text(stringResource(R.string.phoneAgents_otherCommand)) }, singleLine = true)
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onAdd(title, install, command) },
                enabled = title.any { it.isLetterOrDigit() } && install.isNotBlank() && command.isNotBlank(),
            ) { Text(stringResource(R.string.phoneAgents_install)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}
