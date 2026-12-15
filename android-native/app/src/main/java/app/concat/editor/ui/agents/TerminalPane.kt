// SPDX-License-Identifier: Apache-2.0
// From Kai (https://github.com/SimonSchubert/Kai), Copyright Simon Schubert,
// Apache License 2.0; changed for Corte. See THIRD_PARTY_NOTICES.md.

package app.concat.editor.ui.agents

import android.content.ClipboardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.concat.editor.R
import app.concat.editor.linux.LinuxSession
import app.concat.editor.linux.terminal.MIN_COLUMNS
import app.concat.editor.linux.terminal.MIN_ROWS
import app.concat.editor.linux.terminal.TerminalInputView
import app.concat.editor.linux.terminal.TerminalKey
import app.concat.editor.linux.terminal.TerminalKeyEncoder
import app.concat.editor.linux.terminal.TerminalModifiers
import app.concat.editor.linux.terminal.TerminalMouseEncoder
import app.concat.editor.linux.terminal.TerminalSnapshot
import app.concat.editor.ui.theme.ConcatColors
import kotlinx.coroutines.delay

/** The sixteen colours a terminal names. */
private val PALETTE = listOf(
    Color(0xFF0B0F17), Color(0xFFE5484D), Color(0xFF30A46C), Color(0xFFD9A400), Color(0xFF3B82F6), Color(0xFFB45CD6), Color(0xFF22B8CF), Color(0xFFD5DAE3),
    Color(0xFF7C8698), Color(0xFFFF6B70), Color(0xFF4CC38A), Color(0xFFFFD60A), Color(0xFF6AA8FF), Color(0xFFD08CF0), Color(0xFF5CE1F2), Color(0xFFFFFFFF),
)

private val TEXT = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = 0.sp)

/** One agent's terminal, filling what it is given: the screen, the addresses it names, and the keys a phone has none of. */
@Composable
fun TerminalPane(session: LinuxSession, modifier: Modifier = Modifier) {
    val screen by session.shown.collectAsStateWithLifecycle()
    val running by session.running.collectAsStateWithLifecycle()
    var held by remember { mutableStateOf(TerminalModifiers.None) }
    var keyboard by remember { mutableIntStateOf(0) }
    fun key(key: TerminalKey, with: TerminalModifiers = TerminalModifiers.None) {
        session.send(TerminalKeyEncoder.encode(key, held + with, session.shown.value.applicationCursorKeys))
        held = TerminalModifiers.None
    }
    Column(modifier.background(PALETTE[0])) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp)) {
            val measurer = rememberTextMeasurer()
            val density = LocalDensity.current
            // Measured over a run of letters and over two lines: one alone is rounded up.
            val cell = remember(measurer, density) {
                val run = measurer.measure("M".repeat(64), TEXT, softWrap = false).size.width / 64f
                val one = measurer.measure("M", TEXT).size.height
                val two = measurer.measure("M\nM", TEXT).size.height
                Triple(run.coerceAtLeast(1f), one.coerceAtLeast(1), (two - one).coerceAtLeast(1))
            }
            val (wide, first, step) = cell
            val columns = (constraints.maxWidth / wide).toInt().coerceAtLeast(MIN_COLUMNS)
            val rows = (1 + (constraints.maxHeight - first) / step).coerceAtLeast(MIN_ROWS)
            var sized by remember(session) { mutableStateOf(false) }
            LaunchedEffect(session, columns, rows) {
                // The keyboard slides through sizes nothing should be drawn at.
                if (sized) delay(120)
                session.resize(columns, rows)
                sized = true
            }
            val now = rememberUpdatedState(screen)
            BasicText(
                remember(screen.revision, screen.columns, screen.rows) { drawn(screen) },
                style = TEXT.copy(color = PALETTE[7]),
                softWrap = false,
                maxLines = screen.rows.coerceAtLeast(1),
                modifier = Modifier.fillMaxSize().pointerInput(session, cell) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val column = (down.position.x / wide).toInt().coerceIn(0, now.value.columns - 1)
                        val row = (if (down.position.y < first) 0 else 1 + ((down.position.y - first) / step).toInt()).coerceIn(0, now.value.rows - 1)
                        var last = down.position
                        var pulled = 0f
                        var moved = 0f
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            val by = change.position - last
                            last = change.position
                            moved += by.getDistance()
                            pulled += by.y
                            // A drag is the wheel, a notch a line: to the app if it
                            // listens for one, as arrows if it does not.
                            while (kotlin.math.abs(pulled) >= step * 2) {
                                val up = pulled > 0
                                pulled -= if (up) step * 2f else -step * 2f
                                session.send(TerminalMouseEncoder.wheel(up, column, row, now.value.mouse).orEmpty())
                            }
                            if (!change.pressed) break
                        }
                        if (moved <= viewConfiguration.touchSlop) {
                            session.send(TerminalMouseEncoder.click(column, row, now.value.mouse).orEmpty())
                            keyboard++
                        }
                    }
                },
            )
            Keyboard(
                keyboard,
                onKey = { key, with -> key(key, with) },
                onText = { text, with ->
                    session.send(TerminalKeyEncoder.encodeText(text, held + with))
                    held = TerminalModifiers.None
                },
            )
        }
        // Where to sign in is often an address too long to read off the screen.
        if (screen.hyperlinks.isNotEmpty() && running) Links(screen.hyperlinks)
        Keys(
            held, onHold = { held = it }, onKey = { key(it) }, onKeyboard = { keyboard++ },
            onPaste = { session.paste(it) },
        )
    }
}

/** The unseen view that the phone's keyboard types into. */
@Composable
private fun Keyboard(show: Int, onKey: (TerminalKey, TerminalModifiers) -> Unit, onText: (String, TerminalModifiers) -> Unit) {
    var view by remember { mutableStateOf<TerminalInputView?>(null) }
    LaunchedEffect(show, view) { if (show > 0) view?.showKeyboard() }
    AndroidView(
        factory = { context -> TerminalInputView(context).also { view = it } },
        modifier = Modifier.size(1.dp),
        update = {
            it.onKey = onKey
            it.onText = onText
        },
    )
}

@Composable
private fun Links(links: List<String>) {
    val browser = LocalUriHandler.current
    Column(Modifier.fillMaxWidth().background(ConcatColors.raised).padding(horizontal = 12.dp, vertical = 6.dp)) {
        Text(stringResource(R.string.phoneAgents_openLink), color = ConcatColors.fgMuted, fontSize = 11.sp)
        for (link in links) {
            Text(
                link, color = ConcatColors.accent, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().clickable { runCatching { browser.openUri(link) } }.padding(vertical = 6.dp),
            )
        }
    }
}

/** The keys agents are driven with that no phone's keyboard has. */
@Composable
private fun Keys(
    held: TerminalModifiers,
    onHold: (TerminalModifiers) -> Unit,
    onKey: (TerminalKey) -> Unit,
    onKeyboard: () -> Unit,
    onPaste: (String) -> Unit,
) {
    val context = LocalContext.current
    Row(
        Modifier.fillMaxWidth().background(ConcatColors.page).padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Cap("esc") { onKey(TerminalKey.Escape) }
            Cap("↑") { onKey(TerminalKey.Up) }
            Cap("↓") { onKey(TerminalKey.Down) }
            Cap(stringResource(R.string.phoneAgents_paste)) {
                val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
                clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.let { onPaste(it.toString()) }
            }
            Cap("tab") { onKey(TerminalKey.Tab) }
            Cap("ctrl", held.ctrl) { onHold(held.copy(ctrl = !held.ctrl)) }
            Cap("←") { onKey(TerminalKey.Left) }
            Cap("→") { onKey(TerminalKey.Right) }
            Cap("shift", held.shift) { onHold(held.copy(shift = !held.shift)) }
            Cap("alt", held.alt) { onHold(held.copy(alt = !held.alt)) }
        }
        Cap(stringResource(R.string.phoneAgents_keyboard)) { onKeyboard() }
        Cap("⏎", lit = true) { onKey(TerminalKey.Enter) }
    }
}

@Composable
private fun Cap(text: String, lit: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.height(36.dp).defaultMinSize(minWidth = 40.dp).clip(RoundedCornerShape(8.dp))
            .background(if (lit) ConcatColors.accent.copy(alpha = 0.25f) else ConcatColors.raised).clickable(onClick = onClick).padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = if (lit) ConcatColors.accent else ConcatColors.fg, fontSize = 13.sp, maxLines = 1) }
}

/** The screen as one text, a span for each run of cells that look alike. */
private fun drawn(screen: TerminalSnapshot): AnnotatedString = buildAnnotatedString {
    val run = StringBuilder()
    var fg = -1
    var bg = -1
    var bold = false
    var cursor = false
    fun flush() {
        if (run.isEmpty()) return
        val ink = PALETTE.getOrElse(fg) { PALETTE[7] }
        val paper = PALETTE.getOrElse(bg) { PALETTE[0] }
        withStyle(
            SpanStyle(
                color = if (cursor) paper else ink,
                background = if (cursor) ink else if (bg == 0) Color.Unspecified else paper,
                fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
            ),
        ) { append(run.toString()) }
        run.setLength(0)
    }
    for (row in 0 until screen.rows) {
        for (column in 0 until screen.columns) {
            val cell = screen.cellAt(column, row)
            val here = screen.cursorVisible && column == screen.cursorCol && row == screen.cursorRow
            if (cell.fg != fg || cell.bg != bg || cell.bold != bold || here != cursor) flush()
            fg = cell.fg
            bg = cell.bg
            bold = cell.bold
            cursor = here
            run.append(if (cell.char == Char.MIN_VALUE) ' ' else cell.char)
        }
        flush()
        if (row < screen.rows - 1) append('\n')
    }
}
