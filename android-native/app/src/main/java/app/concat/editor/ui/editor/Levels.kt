// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui.editor

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import app.concat.editor.R
import app.concat.editor.api.Clip
import app.concat.editor.api.ClipKind
import app.concat.editor.api.ConcatApi
import app.concat.editor.api.JobTracker
import app.concat.editor.api.ProjectView
import app.concat.editor.api.errorMessage
import app.concat.editor.api.objects
import app.concat.editor.ui.components.AccentButton
import app.concat.editor.ui.components.ChoiceChip
import app.concat.editor.ui.components.PanelLabel
import app.concat.editor.ui.components.ToolPanel
import app.concat.editor.ui.shortTimecode
import app.concat.editor.ui.theme.ConcatColors
import app.concat.editor.ui.theme.ConcatType
import app.concat.editor.ui.theme.Spacing
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject

/** What `clips.measure` found: each clip's new volume, and the colour panel's knobs for each picture (none for one that is fine). */
data class Measured(val volumes: Map<String, Double>, val looks: Map<String, Map<String, Double>>)

/** `clips.measure`, one at a time. Used from the main thread. */
class Measurer(private val api: ConcatApi, private val path: String, scope: CoroutineScope) {
    private var answer: CompletableDeferred<JSONObject>? = null
    private val tracker = JobTracker("measure") { answer?.complete(it) }

    init {
        scope.launch { api.rawEvents.collect { tracker.offer(it) } }
    }

    suspend fun measure(voices: List<String> = emptyList(), music: List<String> = emptyList(), colour: List<String> = emptyList()): Measured {
        val waiting = CompletableDeferred<JSONObject>()
        answer = waiting
        tracker.expect()
        try {
            tracker.start(api.clipsMeasure(path, voices, music, colour))
            val event = waiting.await()
            if (event.optString("event") == "measure.failed") throw IllegalStateException(event.errorMessage(""))
            return Measured(
                volumes = event.optJSONArray("levels")?.objects()?.associate { it.getString("clipId") to it.getDouble("volume") }.orEmpty(),
                looks = event.optJSONArray("looks")?.objects()?.associate { look ->
                    val params = look.getJSONObject("params")
                    look.getString("clipId") to params.keys().asSequence().associateWith { params.getDouble(it) }
                }.orEmpty(),
            )
        } finally {
            tracker.stop()
        }
    }
}

/** The clips whose volume there is something to do about: those that are heard. */
internal fun heardClips(view: ProjectView): List<Clip> {
    val silent = view.tracks.filter { it.muted }.map { it.id }.toSet()
    return view.clips.filter { it.kind.hasSound && !it.muted && it.trackId !in silent }
}

/** The ones that seem to only go with the rest: sound of its own over a video that has its own. A person says better. */
internal fun musicOf(clips: List<Clip>): Set<String> = clips.filter { one ->
    one.kind == ClipKind.Audio && clips.any { it.kind == ClipKind.Video && it.start < one.end && it.end > one.start }
}.map { it.id }.toSet()

/** Every clip's volume at once: the voices level with one another, the music under them. */
@Composable
fun LevelsPanel(view: ProjectView, model: EditorViewModel, busy: Boolean, onClose: () -> Unit) {
    val clips = remember(view) { heardClips(view) }
    val guessed = remember(clips.map { it.id }) { musicOf(clips) }
    // What a person said of a clip, over what was guessed.
    var said by remember { mutableStateOf(emptyMap<String, Boolean>()) }
    fun music(clip: Clip) = said[clip.id] ?: (clip.id in guessed)
    val moving = clips.filter { it.volumeKeyed }
    val still = clips - moving.toSet()
    ToolPanel(
        stringResource(R.string.phoneLevels_title),
        onClose = onClose,
        scroll = false,
        actions = {
            if (still.isNotEmpty() && !busy) {
                AccentButton(
                    stringResource(R.string.phoneLevels_do),
                    onClick = { model.matchVolumes(still.filter { !music(it) }, still.filter { music(it) }) },
                    modifier = Modifier.padding(end = Spacing.sm),
                )
            }
        },
    ) {
        if (busy) {
            PanelLabel(stringResource(R.string.phoneLevels_listening))
            LinearProgressIndicator(Modifier.fillMaxWidth(), color = ConcatColors.accent, trackColor = ConcatColors.raised)
            return@ToolPanel
        }
        if (clips.isEmpty()) {
            PanelLabel(stringResource(R.string.phoneCaptions_noSound))
            return@ToolPanel
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            item { PanelLabel(stringResource(R.string.phoneLevels_explain)) }
            if (moving.isNotEmpty()) item { PanelLabel(stringResource(R.string.phoneLevels_moving, moving.size)) }
            items(still, key = { it.id }) { clip ->
                Row(
                    Modifier.fillMaxWidth().clickable { model.scrubTo(clip.start) },
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                ) {
                    Text(shortTimecode(clip.start), style = ConcatType.timecode, color = ConcatColors.fgMuted)
                    Text(
                        "${clip.name} · ${(clip.volume * 100).toInt()}%", style = ConcatType.label, color = ConcatColors.fg,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                    )
                    ChoiceChip(stringResource(R.string.phoneLevels_voice), selected = !music(clip), onClick = { said = said + (clip.id to false) })
                    ChoiceChip(stringResource(R.string.phoneLevels_music), selected = music(clip), onClick = { said = said + (clip.id to true) })
                }
            }
        }
    }
}
