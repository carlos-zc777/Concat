// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui.editor

import android.app.Application
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.concat.editor.R
import app.concat.editor.api.Clip
import app.concat.editor.api.JobTracker
import app.concat.editor.api.errorMessage
import app.concat.editor.api.objects
import app.concat.editor.api.wasCancelled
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

/** One filler heard (`fillers.done`), in seconds into the clip's own sound. */
data class Filler(
    val start: Double, val end: Double, val text: String, val before: String, val after: String,
    /** A word that is only sometimes a filler. */
    val maybe: Boolean,
    /** Nothing else goes with it when it is cut. */
    val clean: Boolean,
)

/** The models that time their words well enough to cut by: the one that heard most fillers on a real phone first. */
private val FILLER_MODELS = listOf("small", "base")

/** The languages whose fillers the engine knows. */
private val FILLER_LANGUAGES = listOf("es" to R.string.speech_spanish, "en" to R.string.phoneCaptions_english)

/**
 * The stretches of [clip] that [fillers] take, on the timeline, each on whole
 * frames inside the filler. Two with less than three frames between them are
 * cut as one: what would be left is a flicker.
 */
fun fillerCuts(fillers: List<Filler>, clip: Clip, fps: Double): List<Pause> {
    if (clip.speed <= 0.0) return emptyList()
    val out = ArrayList<Pause>()
    for (filler in fillers.sortedBy { it.start }) {
        val from = (clip.start + filler.start / clip.speed).coerceIn(clip.start, clip.end)
        val to = (clip.start + filler.end / clip.speed).coerceIn(clip.start, clip.end)
        val head = if (from - clip.start < 2.0 / fps) clip.start else ceil(from * fps - 1e-6) / fps
        val tail = if (clip.end - to < 2.0 / fps) clip.end else floor(to * fps + 1e-6) / fps
        val last = out.lastOrNull()
        when {
            tail - head < 2.0 / fps -> Unit
            last != null && head - last.end < 3.0 / fps -> out[out.lastIndex] = Pause(last.start, maxOf(last.end, tail))
            else -> out += Pause(head, tail)
        }
    }
    // Never the whole clip: there would be nothing left to keep its id.
    return out.filter { it.length < clip.duration - 2.0 / fps }
}

enum class FillersStep { Setup, Listening, Review }

data class FillersUi(
    val step: FillersStep = FillersStep.Setup,
    val heard: List<Any>? = null,
    val language: String,
    val model: String? = null,
    val fraction: Float = 0f,
    val fillers: List<Filler> = emptyList(),
    /** Which of [fillers] stay in the video, by index. */
    val stay: Set<Int> = emptySet(),
    val error: String? = null,
)

/** Finding one project's filler words: `fillers.find` as a job, its answer looked over, then cut through the editor. */
class FillersViewModel(application: Application, private val path: String) : AndroidViewModel(application) {
    private val api = application.concat.api
    private val _ui = MutableStateFlow(
        FillersUi(language = if (application.resources.configuration.locales[0].language == "en") "en" else "es"),
    )
    val ui: StateFlow<FillersUi> = _ui
    private val tracker = JobTracker("fillers", ::handle)

    init {
        viewModelScope.launch { api.rawEvents.collect { tracker.offer(it) } }
    }

    private fun t(@StringRes id: Int): String = getApplication<Application>().getString(id)

    private fun handle(event: JSONObject) {
        when (event.optString("event")) {
            "fillers.progress" -> _ui.update { it.copy(fraction = event.optDouble("fraction", 0.0).toFloat()) }
            "fillers.done" -> {
                tracker.stop()
                val found = event.optJSONArray("fillers")?.objects()?.map {
                    Filler(
                        it.optDouble("start"), it.optDouble("end"), it.optString("text"), it.optString("before"), it.optString("after"),
                        it.optBoolean("maybe"), it.optBoolean("clean"),
                    )
                }.orEmpty()
                // What is surely a filler goes; a word that may be one, or one
                // that runs into its neighbour, stays until a person says so.
                val stay = found.indices.filter { found[it].maybe || !found[it].clean }.toSet()
                _ui.update { it.copy(step = FillersStep.Review, fillers = found, stay = stay) }
            }
            "fillers.failed" -> {
                tracker.stop()
                _ui.update {
                    it.copy(step = FillersStep.Setup, error = if (event.wasCancelled()) null else event.errorMessage(t(R.string.phoneJobs_didNotWork)))
                }
            }
        }
    }

    fun chooseLanguage(code: String) = _ui.update { it.copy(language = code) }
    fun chooseModel(id: String) = _ui.update { it.copy(model = id) }

    /** Back to the start when [clip] is not the one that was heard, or not as it was. */
    fun show(clip: Clip) {
        val now = _ui.value
        if (now.step == FillersStep.Review && now.heard != soundOf(clip)) reset()
    }

    fun reset() = _ui.update { FillersUi(language = it.language, model = it.model) }

    fun listen(clip: Clip) {
        val model = _ui.value.model ?: return
        val language = _ui.value.language
        _ui.update { it.copy(step = FillersStep.Listening, heard = soundOf(clip), fraction = 0f, error = null) }
        tracker.expect()
        viewModelScope.launch {
            try {
                tracker.start(api.fillersFind(path, clip.id, model, language))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                tracker.stop()
                _ui.update { it.copy(step = FillersStep.Setup, error = error.message ?: t(R.string.phoneJobs_didNotWork)) }
            }
        }
    }

    fun cancel() {
        val job = tracker.job
        if (job == null) {
            tracker.stop()
            reset()
            return
        }
        viewModelScope.launch {
            try {
                api.captionsCancel(job)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                tracker.stop()
                reset()
            }
        }
    }

    fun setStay(index: Int, stays: Boolean) = _ui.update { it.copy(stay = if (stays) it.stay + index else it.stay - index) }

    /** Every word that is only sometimes a filler, kept or let go at once. */
    fun setMaybes(stay: Boolean) = _ui.update { ui ->
        val maybes = ui.fillers.indices.filter { ui.fillers[it].maybe }.toSet()
        ui.copy(stay = if (stay) ui.stay + maybes else ui.stay - maybes)
    }

    fun cut(editor: EditorViewModel, clip: Clip, cuts: List<Pause>) {
        if (cuts.isEmpty()) return
        editor.edit(t(R.string.phoneFillers_title)) { api.apply(path, cutPauses(clip, cuts)) }
        reset()
    }
}

/** The filler words of the selected clip: heard when asked, then looked over one by one and cut. */
@Composable
fun FillersPanel(model: FillersViewModel, editor: EditorViewModel, clip: Clip?, fps: Double, onClose: () -> Unit) {
    val ui by model.ui.collectAsStateWithLifecycle()
    val store = editor.models
    val models by store.state.collectAsStateWithLifecycle()
    val sounding = clip?.takeIf { it.kind.hasSound }
    val offered = FILLER_MODELS.mapNotNull { id -> models.info.transcribers.firstOrNull { it.id == id } }
    LaunchedEffect(Unit) { store.refresh() }
    LaunchedEffect(sounding?.let(::soundOf)) { sounding?.let(model::show) }
    LaunchedEffect(offered) {
        if (offered.none { it.id == ui.model && it.downloaded }) offered.firstOrNull { it.downloaded }?.let { model.chooseModel(it.id) }
    }
    val going = ui.fillers.filterIndexed { index, _ -> index !in ui.stay }
    val review = sounding != null && ui.step == FillersStep.Review && ui.fillers.isNotEmpty()
    ToolPanel(
        stringResource(R.string.phoneFillers_title),
        onClose = onClose,
        scroll = false,
        actions = {
            if (review && sounding != null) {
                AccentButton(
                    stringResource(R.string.phonePauses_cut, going.size),
                    onClick = {
                        model.cut(editor, sounding, fillerCuts(going, sounding, fps))
                        onClose()
                    },
                    modifier = Modifier.padding(end = Spacing.sm),
                    enabled = going.isNotEmpty(),
                    height = 34.dp,
                )
            }
        },
    ) {
        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            when {
                sounding == null -> item { PanelLabel(stringResource(R.string.phoneCaptions_noSound)) }
                ui.step == FillersStep.Listening -> item {
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                        PanelLabel(stringResource(R.string.phoneFillers_listening))
                        if (ui.fraction > 0f) {
                            LinearProgressIndicator({ ui.fraction }, Modifier.fillMaxWidth(), color = ConcatColors.accent, trackColor = ConcatColors.raised)
                        } else {
                            LinearProgressIndicator(Modifier.fillMaxWidth(), color = ConcatColors.accent, trackColor = ConcatColors.raised)
                        }
                        GhostButton(stringResource(R.string.common_cancel), onClick = model::cancel, modifier = Modifier.fillMaxWidth())
                    }
                }
                ui.step == FillersStep.Setup -> item {
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                        ui.error?.let { Text(it, style = ConcatType.label, color = ConcatColors.warn) }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                            PanelLabel(stringResource(R.string.phoneFillers_spoken))
                            for ((code, name) in FILLER_LANGUAGES) {
                                ChoiceChip(stringResource(name), selected = code == ui.language, onClick = { model.chooseLanguage(code) })
                            }
                        }
                        AccentButton(
                            stringResource(R.string.phoneFillers_find),
                            onClick = { model.listen(sounding) },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = offered.any { it.id == ui.model && it.downloaded },
                        )
                        ModelPicker(offered, ui.model, models.downloads, { model.chooseModel(it.id) }, store::download)
                    }
                }
                ui.fillers.isEmpty() -> item {
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                        PanelLabel(stringResource(R.string.phoneFillers_none))
                        GhostButton(stringResource(R.string.phonePauses_again), onClick = model::reset, modifier = Modifier.fillMaxWidth())
                    }
                }
                else -> {
                    item { PanelLabel(stringResource(R.string.phoneFillers_hint)) }
                    val maybes = ui.fillers.indices.filter { ui.fillers[it].maybe }
                    if (maybes.isNotEmpty()) {
                        item {
                            val anyStays = maybes.any { it in ui.stay }
                            GhostButton(
                                stringResource(if (anyStays) R.string.phoneFillers_dropMaybes else R.string.phoneFillers_keepMaybes, maybes.size),
                                onClick = { model.setMaybes(stay = !anyStays) },
                                modifier = Modifier.fillMaxWidth(),
                                height = 34.dp,
                            )
                        }
                    }
                    itemsIndexed(ui.fillers) { index, filler ->
                        FillerRow(
                            filler,
                            at = sounding.start + filler.start / sounding.speed,
                            stays = index in ui.stay,
                            onStay = { model.setStay(index, it) },
                        ) { editor.scrubTo((sounding.start + filler.start / sounding.speed - 1.0).coerceAtLeast(sounding.start)) }
                    }
                }
            }
        }
    }
}

/** One filler among the words round it, and whether it stays. A tap takes the playhead to just before it. */
@Composable
private fun FillerRow(filler: Filler, at: Double, stays: Boolean, onStay: (Boolean) -> Unit, onGo: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(Radii.md)).background(ConcatColors.raised).clickable(onClick = onGo)
            .padding(start = Spacing.md, end = Spacing.sm, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Text(shortTimecode(at), style = ConcatType.timecode, color = ConcatColors.fgMuted)
        Column(Modifier.weight(1f)) {
            Text(
                buildAnnotatedString {
                    append(filler.before.split(' ').takeLast(2).joinToString(" "))
                    append(" ")
                    withStyle(SpanStyle(color = if (stays) ConcatColors.accent else ConcatColors.danger, fontWeight = FontWeight.Bold)) { append(filler.text) }
                    append(" ")
                    append(filler.after)
                },
                style = ConcatType.label,
                color = ConcatColors.fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!filler.clean) Text(stringResource(R.string.phoneFillers_joined), style = ConcatType.caption, color = ConcatColors.warn)
        }
        Text(
            stringResource(if (stays) R.string.phoneFillers_stays else R.string.phoneFillers_goes),
            style = ConcatType.caption,
            color = if (stays) ConcatColors.fgMuted else ConcatColors.danger,
            textAlign = TextAlign.End,
        )
        Switch(
            checked = stays,
            onCheckedChange = onStay,
            colors = SwitchDefaults.colors(
                checkedThumbColor = ConcatColors.onAccent, checkedTrackColor = ConcatColors.accent,
                uncheckedThumbColor = ConcatColors.fgDim, uncheckedTrackColor = ConcatColors.launchPanel,
            ),
        )
    }
}
