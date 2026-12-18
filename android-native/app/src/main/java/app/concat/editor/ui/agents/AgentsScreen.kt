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
import app.concat.editor.linux.Chat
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

/** What the screen shows over the list: a conversation, or a terminal. */
private sealed interface Open {
    data class Talking(val chat: Chat) : Open
    data class Typing(val session: LinuxSession, val agent: Agent?) : Open
}

/**
 * The AI agents: which to install, and the one that is open on [project], or
 * on none. One that Corte knows is spoken with in a chat; any other, and the
 * plain shell, in its terminal. Each project has its own of both. Over the
 * editor going back shows the video while the agent goes on with it.
 */
@Composable
fun AgentsScreen(project: String?, onBack: () -> Unit) {
    val app = LocalContext.current.concat
    val linux = app.linux
    val editing = project != null
    val state by linux.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var shown by remember { mutableStateOf<Open?>(null) }
    var trouble by remember { mutableStateOf<String?>(null) }
    fun open(agent: Agent?, terminal: Boolean = false) {
        trouble = null
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    if (agent?.talk != null && !terminal) Open.Talking(linux.chat(agent, project)) else Open.Typing(linux.open(agent, project), agent)
                }
            }.onSuccess { shown = it }.onFailure { trouble = it.message ?: it.toString() }
        }
    }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { linux.refresh() }
        // Come back to what this project was being edited with.
        if (editing && shown == null) {
            val typing = linux.state.value.sessions.filterKeys { it.endsWith("|$project") }.values.lastOrNull { it.running.value }
            val custom = typing?.let { open -> linux.agents().firstOrNull { it.id == open.agentId && it.talk == null } }
            if (typing != null && custom != null) shown = Open.Typing(typing, custom)
            else withContext(Dispatchers.IO) { linux.last(project) }?.let { open(it) }
        }
    }
    // Out of the terminal of an agent one speaks with: back to the chat.
    fun leave() {
        val now = shown
        shown = null
        if (now is Open.Typing && now.agent?.talk != null) open(now.agent)
    }
    val at = shown
    // The terminal's keyboard does not stay over the list.
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(at == null) { if (at == null) keyboard?.hide() }
    BackHandler { if (at is Open.Typing && at.agent?.talk != null || at != null && !editing) leave() else onBack() }
    Column(
        Modifier.fillMaxSize().background(ConcatColors.page)
            // What is under it takes no touches.
            .clickable(remember { MutableInteractionSource() }, indication = null) {}
            .safeDrawingPadding().imePadding(),
    ) {
        Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { if (at != null) leave() else onBack() }) {
                Icon(ConcatIcons.ChevronLeft, stringResource(R.string.phoneCommon_back), tint = ConcatColors.fg)
            }
            val title = when (at) {
                null -> stringResource(R.string.phoneAgent_title)
                is Open.Talking -> at.chat.agent.title
                is Open.Typing -> at.agent?.title ?: stringResource(R.string.phoneAgents_shell)
            }
            Text(
                title, color = ConcatColors.fg, fontWeight = FontWeight.SemiBold, fontSize = 18.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            when (at) {
                is Open.Talking -> ChatMenu(at.chat, onTerminal = { open(at.chat.agent, terminal = true) })
                is Open.Typing -> TextButton(onClick = {
                    linux.close(at.session)
                    leave()
                }) { Text(stringResource(R.string.phoneAgent_close), color = ConcatColors.fgMuted) }
                null -> {}
            }
            if (at != null && editing) AccentButton(stringResource(R.string.phoneAgents_seeVideo), onBack, Modifier.padding(end = 8.dp), height = 34.dp)
        }
        when (at) {
            is Open.Talking -> ChatPane(
                at.chat, requests(animated = Agents.animations.id in state.agents),
                onAccount = { open(at.chat.agent, terminal = true) }, modifier = Modifier.fillMaxWidth().weight(1f),
            )
            is Open.Typing -> {
                val running by at.session.running.collectAsStateWithLifecycle()
                when {
                    at.agent?.talk != null -> Text(
                        stringResource(R.string.phoneChat_terminalExplain), color = ConcatColors.fgMuted, fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                    // A plain shell would run them as commands.
                    running && at.agent != null -> Requests(animated = Agents.animations.id in state.agents, onWrite = at.session::paste)
                }
                TerminalPane(at.session, Modifier.fillMaxWidth().weight(1f))
            }
            null -> AgentList(state, linux.agents(), project, trouble) { open(it) }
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
    R.string.phoneRequests_support to R.string.phoneRequests_supportText,
    R.string.phoneRequests_sounds to R.string.phoneRequests_soundsText,
    R.string.phoneRequests_shorts to R.string.phoneRequests_shortsText,
    R.string.phoneRequests_idea to R.string.phoneRequests_ideaText,
    R.string.phoneRequests_dub to R.string.phoneRequests_dubText,
    R.string.phoneRequests_chapters to R.string.phoneRequests_chaptersText,
    R.string.phoneRequests_publish to R.string.phoneRequests_publishText,
    R.string.phoneRequests_censor to R.string.phoneRequests_censorText,
)

/** Each one's label and what it asks. */
@Composable
private fun requests(animated: Boolean): List<Pair<String, String>> {
    val animation = R.string.phoneRequests_animation to R.string.phoneRequests_animationText
    return (if (animated) REQUESTS + animation else REQUESTS).map { (label, text) -> stringResource(label) to stringResource(text) }
}

@Composable
private fun Requests(animated: Boolean, onWrite: (String) -> Unit) {
    val texts = requests(animated)
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for ((label, text) in texts) ChoiceChip(label, selected = false, onClick = { onWrite(text) })
    }
}

@Composable
private fun AgentList(state: LinuxState, agents: List<Agent>, project: String?, trouble: String?, onOpen: (Agent?) -> Unit) {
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
                            stringResource(if (linux.underway(agent, project)) R.string.phoneAgents_resume else R.string.phoneAgents_start),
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
