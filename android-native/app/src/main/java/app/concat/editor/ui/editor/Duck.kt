// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui.editor

import android.app.Application
import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.concat.editor.R
import app.concat.editor.api.Clip
import app.concat.editor.api.Commands
import app.concat.editor.api.ProjectView
import app.concat.editor.concat
import app.concat.editor.ui.components.AccentButton
import app.concat.editor.ui.components.ChoiceChip
import app.concat.editor.ui.components.GhostButton
import app.concat.editor.ui.components.PanelLabel
import app.concat.editor.ui.components.ToolPanel
import app.concat.editor.ui.theme.ConcatColors
import app.concat.editor.ui.theme.ConcatType
import app.concat.editor.ui.theme.Spacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** How much of the music stays under the voice. */
enum class DuckLevel(@StringRes val label: Int, val gain: Double) {
    Little(R.string.phoneDuck_little, 0.5),
    Normal(R.string.phoneDuck_normal, 0.25),
    Much(R.string.phoneDuck_much, 0.1),
}

/** How long the music takes to go down before the voice, and to come back after it. */
private const val DUCK_DOWN = 0.35
private const val DUCK_UP = 0.6

/** A pause shorter than this does not bring the music back: it would only bob up and down. */
private const val DUCK_HOLD = 1.5

/** Whether the volume of [clip] moves by itself, set here or by an agent. */
val Clip.volumeKeyed get() = keys["volume"]?.isNotEmpty() == true

/** The clips that may speak over [music]: those with sound that are heard on other lanes while it plays. */
fun voicesOver(music: Clip, view: ProjectView): List<Clip> {
    val silent = view.tracks.filter { it.muted }.map { it.id }.toSet()
    return view.clips.filter {
        it.kind.hasSound && !it.muted && it.trackId != music.trackId && it.trackId !in silent && it.start < music.end && it.end > music.start
    }
}

/** [stretches] of the timeline as the volume's keys on [music], each `(0..1 into the clip, volume)`, in order. */
fun duckKeys(music: Clip, stretches: List<Pair<Double, Double>>, gain: Double): List<Pair<Double, Double>> {
    val spoken = ArrayList<Pair<Double, Double>>()
    for ((start, end) in stretches.map { maxOf(it.first, music.start) to minOf(it.second, music.end) }.filter { it.second > it.first }.sortedBy { it.first }) {
        val last = spoken.lastOrNull()
        if (last != null && start - last.second < DUCK_HOLD) spoken[spoken.lastIndex] = last.first to maxOf(last.second, end)
        else spoken += start to end
    }
    val low = music.volume * gain
    val out = ArrayList<Pair<Double, Double>>()
    fun key(time: Double, volume: Double) {
        out += ((time - music.start) / music.duration.coerceAtLeast(1e-6)).coerceIn(0.0, 1.0) to volume
    }
    for ((start, end) in spoken) {
        // From the start of the music, it starts low.
        if (start - DUCK_DOWN > music.start) key(start - DUCK_DOWN, music.volume)
        key(start, low)
        key(end, low)
        if (end + DUCK_UP < music.end) key(end + DUCK_UP, music.volume)
    }
    return out
}

data class DuckUi(val level: DuckLevel = DuckLevel.Normal, val busy: Boolean = false, val fraction: Float = 0f, val note: String? = null)

/** Taking one project's music down while somebody speaks. */
class DuckViewModel(application: Application, private val path: String) : AndroidViewModel(application) {
    private val api = application.concat.api
    private val finder = VoiceFinder(api, path, viewModelScope)
    private val _ui = MutableStateFlow(DuckUi())
    val ui: StateFlow<DuckUi> = _ui

    private fun t(@StringRes id: Int): String = getApplication<Application>().getString(id)

    fun choose(level: DuckLevel) = _ui.update { it.copy(level = level) }

    fun duck(editor: EditorViewModel, music: Clip, view: ProjectView) {
        if (_ui.value.busy) return
        val voices = voicesOver(music, view)
        if (voices.isEmpty()) {
            _ui.update { it.copy(note = t(R.string.phoneDuck_nobody)) }
            return
        }
        val gain = _ui.value.level.gain
        _ui.update { it.copy(busy = true, fraction = 0f, note = null) }
        viewModelScope.launch {
            val note = try {
                val heard = finder.hear(voices) { done -> _ui.update { it.copy(fraction = done) } }
                val spoken = voices.flatMap { clip ->
                    heard.speech[clip.id].orEmpty().map { (start, end) ->
                        (clip.start + start / clip.speed.coerceAtLeast(1e-6)).coerceAtMost(clip.end) to
                            (clip.start + end / clip.speed.coerceAtLeast(1e-6)).coerceAtMost(clip.end)
                    }
                }
                val keys = duckKeys(music, spoken, gain)
                Log.i("corte-editor", "duck: ${keys.size} keys for ${spoken.size} stretches of voice")
                if (keys.isEmpty()) {
                    t(R.string.phoneDuck_nobody)
                } else {
                    editor.edit(t(R.string.phoneDuck_title)) {
                        api.apply(
                            path,
                            Commands.batch(
                                listOf(Commands.clearClipKeys(music.id, "volume")) +
                                    keys.map { (at, volume) -> Commands.setClipKey(music.id, "volume", at, volume) },
                            ),
                        )
                    }
                    t(R.string.phoneDuck_done)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                error.message?.ifBlank { null } ?: t(R.string.phoneJobs_didNotWork)
            }
            _ui.update { it.copy(busy = false, note = note) }
        }
    }

    fun undo(editor: EditorViewModel, music: Clip) {
        editor.edit(t(R.string.phoneDuck_title)) { api.apply(path, Commands.clearClipKeys(music.id, "volume")) }
        _ui.update { it.copy(note = null) }
    }

    fun opened() = _ui.update { if (it.busy) it else it.copy(note = null) }
}

/** The selected music, taken down while somebody speaks over it. */
@Composable
fun DuckPanel(model: DuckViewModel, editor: EditorViewModel, music: Clip, view: ProjectView, onClose: () -> Unit) {
    val ui by model.ui.collectAsStateWithLifecycle()
    LaunchedEffect(music.id) { model.opened() }
    ToolPanel(stringResource(R.string.phoneDuck_title), onClose = onClose) {
        PanelLabel(stringResource(R.string.phoneDuck_explain))
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            for (level in DuckLevel.entries) {
                ChoiceChip(stringResource(level.label), selected = level == ui.level, onClick = { model.choose(level) }, enabled = !ui.busy)
            }
        }
        ui.note?.let { Text(it, style = ConcatType.label, color = ConcatColors.fg) }
        if (ui.busy) {
            PanelLabel(stringResource(R.string.phoneDuck_listening))
            if (ui.fraction > 0f) {
                LinearProgressIndicator({ ui.fraction }, Modifier.fillMaxWidth(), color = ConcatColors.accent, trackColor = ConcatColors.raised)
            } else {
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = ConcatColors.accent, trackColor = ConcatColors.raised)
            }
        } else {
            AccentButton(stringResource(R.string.phoneDuck_do), onClick = { model.duck(editor, music, view) }, modifier = Modifier.fillMaxWidth())
            if (music.volumeKeyed) {
                GhostButton(stringResource(R.string.phoneDuck_undo), onClick = { model.undo(editor, music) }, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}
