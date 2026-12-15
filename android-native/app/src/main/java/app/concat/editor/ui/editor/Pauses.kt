// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui.editor

import android.app.Application
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.concat.editor.R
import app.concat.editor.api.Clip
import app.concat.editor.api.Commands
import app.concat.editor.api.JobTracker
import app.concat.editor.api.errorMessage
import app.concat.editor.api.objects
import app.concat.editor.concat
import app.concat.editor.ui.components.AccentButton
import app.concat.editor.ui.components.ChoiceChip
import app.concat.editor.ui.components.GhostButton
import app.concat.editor.ui.components.PanelLabel
import app.concat.editor.ui.components.ToolPanel
import app.concat.editor.ui.shortTimecode
import app.concat.editor.ui.theme.ConcatColors
import app.concat.editor.ui.theme.ConcatType
import app.concat.editor.ui.theme.Radii
import app.concat.editor.ui.theme.Spacing
import kotlin.math.ceil
import kotlin.math.floor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject

/** A stretch of a clip where nobody speaks, in seconds on the timeline. */
data class Pause(val start: Double, val end: Double) {
    val length get() = end - start
}

/** How long a silence has to be to count as a pause: what the chips offer. */
private val PAUSE_LENGTHS = listOf(0.3, 0.5, 0.8, 1.2)

/** Silence left beside the speech, so no word loses its first or last sound. */
private const val PAUSE_AIR = 0.12

/**
 * The pauses of [clip] at least [longerThan] seconds long, between the
 * stretches of [speech] (seconds into the clip's own sound). Each starts and
 * ends on a frame, and leaves [PAUSE_AIR] beside the speech. None when nobody
 * speaks: the whole clip is not a pause.
 */
fun pausesOf(speech: List<Pair<Double, Double>>, clip: Clip, fps: Double, longerThan: Double): List<Pause> {
    if (speech.isEmpty() || clip.speed <= 0.0) return emptyList()
    val out = ArrayList<Pause>()
    var from = 0.0
    for ((start, end) in speech + listOf(Pair(Double.NaN, Double.NaN))) {
        val last = start.isNaN()
        val to = if (last) clip.duration else (start / clip.speed).coerceIn(0.0, clip.duration)
        if (to - from >= longerThan) {
            // Rounded towards the silence, a hair of float error aside.
            val head = if (from <= 0.0) clip.start else ceil((clip.start + from + PAUSE_AIR) * fps - 1e-6) / fps
            val tail = if (last) clip.end else floor((clip.start + to - PAUSE_AIR) * fps + 1e-6) / fps
            if (tail - head >= 2.0 / fps) out += Pause(head, tail)
        }
        if (!last) from = maxOf(from, (end / clip.speed).coerceIn(0.0, clip.duration))
    }
    return out
}

/**
 * [pauses] cut out of [clip] and the lane closed up, as one undo step. The
 * last goes first, so the others' times still hold and the clip that is left
 * at the front keeps its id.
 */
fun cutPauses(clip: Clip, pauses: List<Pause>): JSONObject = Commands.batch(pauseCommands(clip, pauses))

/** [cutPauses]'s commands, to run among others'. */
fun pauseCommands(clip: Clip, pauses: List<Pause>): List<JSONObject> {
    val commands = ArrayList<JSONObject>()
    for (pause in pauses.sortedByDescending { it.start }) {
        if (pause.start <= clip.start + 1e-6) {
            commands += Commands.trimClip(clip.id, "start", pause.end - clip.start, ripple = true)
            continue
        }
        if (pause.end < clip.end - 1e-6) commands += Commands.splitClips(listOf(clip.id), pause.end)
        commands += Commands.trimClip(clip.id, "end", -pause.length, ripple = true)
    }
    return commands
}

enum class PausesStep { Idle, Listening, Review }

data class PausesUi(
    val step: PausesStep = PausesStep.Idle,
    /** What was listened to: the clip as it was then, so a changed one is heard again. */
    val heard: List<Any>? = null,
    val speech: List<Pair<Double, Double>> = emptyList(),
    val unsure: Boolean = false,
    val longerThan: Double = 0.5,
    /** The pauses to leave as they are. */
    val kept: Set<Pause> = emptySet(),
    val error: String? = null,
)

/** What of a clip decides where its speech falls. */
internal fun soundOf(clip: Clip): List<Any> = listOf(clip.id, clip.mediaId, clip.start, clip.duration, clip.sourceStart, clip.speed)

/** Finding one project's pauses: `pauses.find` as a job, its answer held for choosing, then cut through the editor. */
class PausesViewModel(application: Application, private val path: String) : AndroidViewModel(application) {
    private val api = application.concat.api
    private val _ui = MutableStateFlow(PausesUi())
    val ui: StateFlow<PausesUi> = _ui
    private val tracker = JobTracker("pauses", ::handle)

    init {
        viewModelScope.launch { api.rawEvents.collect { tracker.offer(it) } }
    }

    private fun t(@StringRes id: Int): String = getApplication<Application>().getString(id)

    private fun handle(event: JSONObject) {
        when (event.optString("event")) {
            "pauses.done" -> {
                tracker.stop()
                val speech = event.optJSONArray("speech")?.objects()?.map { it.optDouble("start") to it.optDouble("end") }.orEmpty()
                _ui.update { it.copy(step = PausesStep.Review, speech = speech, unsure = event.optBoolean("unsure"), kept = emptySet()) }
            }
            "pauses.failed" -> {
                tracker.stop()
                _ui.update { it.copy(step = PausesStep.Idle, error = event.errorMessage(t(R.string.phoneJobs_didNotWork))) }
            }
        }
    }

    /** Listens to [clip], unless it was just heard as it stands. */
    fun listen(clip: Clip, again: Boolean = false) {
        val sound = soundOf(clip)
        val now = _ui.value
        if (!again && now.heard == sound) return
        _ui.update { PausesUi(step = PausesStep.Listening, heard = sound, longerThan = it.longerThan) }
        tracker.expect()
        viewModelScope.launch {
            try {
                tracker.start(api.pausesFind(path, clip.id))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                tracker.stop()
                _ui.update { it.copy(step = PausesStep.Idle, error = error.message ?: t(R.string.phoneJobs_didNotWork)) }
            }
        }
    }

    fun chooseLength(seconds: Double) = _ui.update { it.copy(longerThan = seconds, kept = emptySet()) }

    fun toggle(pause: Pause) = _ui.update { it.copy(kept = if (pause in it.kept) it.kept - pause else it.kept + pause) }

    fun cut(editor: EditorViewModel, clip: Clip, pauses: List<Pause>) {
        if (pauses.isEmpty()) return
        editor.edit(t(R.string.phonePauses_title)) { api.apply(path, cutPauses(clip, pauses)) }
        _ui.update { PausesUi(longerThan = it.longerThan) }
    }
}

/** The pauses of the selected clip: found as the panel opens, then looked over and cut. */
@Composable
fun PausesPanel(pauses: PausesViewModel, editor: EditorViewModel, clip: Clip?, fps: Double, onClose: () -> Unit) {
    val ui by pauses.ui.collectAsStateWithLifecycle()
    val sounding = clip?.takeIf { it.kind.hasSound }
    LaunchedEffect(sounding?.let(::soundOf)) { sounding?.let { pauses.listen(it) } }
    val found = remember(ui.speech, ui.longerThan, sounding, fps) {
        sounding?.let { pausesOf(ui.speech, it, fps, ui.longerThan) }.orEmpty()
    }
    val chosen = found.filter { it !in ui.kept }
    val ready = sounding != null && ui.step == PausesStep.Review
    ToolPanel(
        stringResource(R.string.phonePauses_title),
        onClose = onClose,
        scroll = false,
        actions = {
            if (ready && sounding != null && found.isNotEmpty()) {
                AccentButton(
                    stringResource(R.string.phonePauses_cut, chosen.size),
                    onClick = {
                        pauses.cut(editor, sounding, chosen)
                        onClose()
                    },
                    modifier = Modifier.padding(end = Spacing.sm),
                    enabled = chosen.isNotEmpty(),
                    height = 34.dp,
                )
            }
        },
    ) {
        when {
            sounding == null -> PanelLabel(stringResource(R.string.phoneCaptions_noSound))
            ui.step == PausesStep.Idle -> {
                ui.error?.let { Text(it, style = ConcatType.label, color = ConcatColors.warn) }
                GhostButton(stringResource(R.string.phonePauses_again), onClick = { pauses.listen(sounding, again = true) }, modifier = Modifier.fillMaxWidth())
            }
            ui.step == PausesStep.Listening -> {
                PanelLabel(stringResource(R.string.phonePauses_listening))
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = ConcatColors.accent, trackColor = ConcatColors.raised)
            }
            ui.speech.isEmpty() -> PanelLabel(stringResource(R.string.phonePauses_noVoice))
            else -> LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                item { PausesStrip(sounding, found, ui.kept) }
                item {
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                    ) {
                        PanelLabel(stringResource(R.string.phonePauses_longerThan))
                        for (length in PAUSE_LENGTHS) {
                            ChoiceChip("%.1f s".format(length), selected = length == ui.longerThan, onClick = { pauses.chooseLength(length) })
                        }
                    }
                }
                if (ui.unsure) item { Text(stringResource(R.string.phonePauses_unsure), style = ConcatType.label, color = ConcatColors.warn) }
                item {
                    PanelLabel(
                        if (found.isEmpty()) stringResource(R.string.phonePauses_none)
                        else stringResource(R.string.phonePauses_summary, chosen.size, "%.1f".format(chosen.sumOf { it.length })),
                    )
                }
                items(found, key = { it.start }) { pause ->
                    PauseRow(pause, cut = pause !in ui.kept, onToggle = { pauses.toggle(pause) }) {
                        // A little before it, so a tap on play lets the cut be judged.
                        editor.scrubTo((pause.start - 1.0).coerceAtLeast(sounding.start))
                    }
                }
            }
        }
    }
}

/** One pause: whether it goes, when it is and how long. A tap takes the playhead there. */
@Composable
private fun PauseRow(pause: Pause, cut: Boolean, onToggle: () -> Unit, onGo: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(40.dp).clip(RoundedCornerShape(Radii.md)).background(ConcatColors.raised).clickable(onClick = onGo)
            .padding(end = Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = cut,
            onCheckedChange = { onToggle() },
            colors = CheckboxDefaults.colors(checkedColor = ConcatColors.accent, checkmarkColor = ConcatColors.onAccent, uncheckedColor = ConcatColors.fgDim),
        )
        Text(shortTimecode(pause.start), style = ConcatType.timecode, color = if (cut) ConcatColors.fg else ConcatColors.fgDim, modifier = Modifier.weight(1f))
        Text("%.1f s".format(pause.length), style = ConcatType.label, color = ConcatColors.fgMuted)
    }
}

/** The whole clip as a bar: what stays in the accent, the pauses that go in red, the ones kept dimmed. */
@Composable
private fun PausesStrip(clip: Clip, pauses: List<Pause>, kept: Set<Pause>) {
    Canvas(Modifier.fillMaxWidth().height(22.dp).clip(RoundedCornerShape(Radii.md))) {
        drawRect(ConcatColors.accent.copy(alpha = 0.55f))
        val scale = size.width / clip.duration.coerceAtLeast(1e-6).toFloat()
        for (pause in pauses) {
            val left = (pause.start - clip.start).toFloat() * scale
            val room = Size((pause.length.toFloat() * scale).coerceAtLeast(2f), size.height)
            drawRect(ConcatColors.launchPanel, Offset(left, 0f), room)
            drawRect(if (pause in kept) ConcatColors.fgDim.copy(alpha = 0.5f) else ConcatColors.danger, Offset(left, 0f), room)
        }
    }
}
