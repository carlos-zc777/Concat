// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui.editor

import android.app.Application
import androidx.annotation.StringRes
import android.util.Log
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import app.concat.editor.ui.components.IconAction
import app.concat.editor.ui.icons.ConcatIcons
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.concat.editor.R
import app.concat.editor.api.Clip
import app.concat.editor.api.Commands
import app.concat.editor.api.ProjectView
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

/** One word heard (`fillers.done` `words`) and the stretch of sound that is its own, in seconds into the clip's own sound. */
data class SaidWord(
    val start: Double, val end: Double, val text: String,
    /** One of the fillers found. */
    val filler: Boolean,
    /** A filler and nothing else: "eh", not an "este" that may mean this. */
    val noise: Boolean = false,
)

/** The models that time their words well enough to cut by: the one that heard most fillers on a real phone first. */
internal val FILLER_MODELS = listOf("small", "base", BEST_FILLER_MODEL)

/** The one that hears best, at some seven times the time of the first: used when it is asked for, or when it is the only one. */
internal const val BEST_FILLER_MODEL = "large-v3-turbo-q5_0"

/** The languages whose fillers the engine knows. */
private val FILLER_LANGUAGES = listOf("es" to R.string.speech_spanish, "en" to R.string.phoneCaptions_english)

/**
 * The stretches of [clip] that [fillers] take, on the timeline, each on whole
 * frames inside the filler. Two with less than three frames between them are
 * cut as one: what would be left is a flicker.
 */
fun fillerCuts(fillers: List<Filler>, clip: Clip, fps: Double): List<Pause> = soundCuts(fillers.map { it.start to it.end }, clip, fps)

/** [fillerCuts] for any stretches of the clip's own sound, in seconds into it. */
fun soundCuts(stretches: List<Pair<Double, Double>>, clip: Clip, fps: Double): List<Pause> {
    if (clip.speed <= 0.0) return emptyList()
    val out = ArrayList<Pause>()
    for ((start, end) in stretches.sortedBy { it.first }) {
        val from = (clip.start + start / clip.speed).coerceIn(clip.start, clip.end)
        val to = (clip.start + end / clip.speed).coerceIn(clip.start, clip.end)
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

/**
 * The clips of one lane that have sound, heard one after another as one
 * sound (`fillers.find` `then`): a video already cut into pieces is heard
 * whole. Times in that sound are placed back on the timeline here.
 */
class Lane(val clips: List<Clip>) {
    /** Where each clip starts in the lane's sound, and where the last ends. */
    private val offsets: List<Double> = clips.runningFold(0.0) { at, clip -> at + clip.duration * clip.speed }

    /** [seconds] into the lane's sound, on the timeline. */
    fun timeline(seconds: Double): Double {
        if (clips.isEmpty()) return 0.0
        val index = offsets.indexOfLast { it <= seconds }.coerceIn(0, clips.lastIndex)
        val clip = clips[index]
        return (clip.start + (seconds - offsets[index]) / clip.speed.coerceAtLeast(1e-6)).coerceIn(clip.start, clip.end)
    }

    /** [stretches] of the lane's sound as cuts on each clip they fall in; a clip covered whole is one cut its own length. */
    fun cuts(stretches: List<Pair<Double, Double>>, fps: Double): List<Pair<Clip, List<Pause>>> = clips.mapIndexedNotNull { index, clip ->
        if (clip.speed <= 0.0) return@mapIndexedNotNull null
        val from = offsets[index]
        val window = offsets[index + 1] - from
        val local = stretches.mapNotNull { (start, end) ->
            val a = maxOf(start, from) - from
            val b = minOf(end, from + window) - from
            if (b > a) a to b else null
        }
        val edge = clip.speed / fps
        val whole = local.any { (a, b) -> a <= edge && b >= window - edge }
        val pauses = if (whole) listOf(Pause(clip.start, clip.end)) else soundCuts(local, clip, fps)
        if (pauses.isEmpty()) null else clip to pauses
    }

    /**
     * [cuts] made, the last clip first so the earlier ones' times hold, the
     * lane closed up, and what is on [view]'s other lanes - pictures, titles,
     * captions, music - cut, shortened and moved up with it: one undo step.
     */
    fun command(cuts: List<Pair<Clip, List<Pause>>>, view: ProjectView? = null): JSONObject = withFollowers(
        view, clips, cuts.flatMap { (_, pauses) -> pauses.map { it.start to it.end } },
        cuts.sortedByDescending { it.first.start }.flatMap { (clip, pauses) ->
            if (pauses.size == 1 && pauses[0].start <= clip.start + 1e-6 && pauses[0].end >= clip.end - 1e-6) listOf(Commands.removeClips(listOf(clip.id)))
            else pauseCommands(clip, pauses)
        },
    )
}

/** The clips with sound on [clip]'s lane, in order: what the panels hear as one. */
fun laneOf(clip: Clip?, clips: List<Clip>): Lane =
    Lane(if (clip == null) emptyList() else clips.filter { it.trackId == clip.trackId && it.kind.hasSound }.sortedBy { it.start })

/** What a `fillers.done` says: the fillers, and every word heard. */
internal fun heardOf(event: JSONObject): Pair<List<Filler>, List<SaidWord>> {
    val found = event.optJSONArray("fillers")?.objects()?.map {
        Filler(
            it.optDouble("start"), it.optDouble("end"), it.optString("text"), it.optString("before"), it.optString("after"),
            it.optBoolean("maybe"), it.optBoolean("clean"),
        )
    }.orEmpty()
    val words = event.optJSONArray("words")?.objects()?.map { word ->
        val start = word.optDouble("start")
        val end = word.optDouble("end")
        val here = found.filter { it.start < end && it.end > start && it.text.isNotEmpty() && word.optString("text").contains(it.text, ignoreCase = true) }
        SaidWord(start, end, word.optString("text"), filler = here.isNotEmpty(), noise = here.any { !it.maybe })
    }.orEmpty()
    return found to words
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
    /** Every word heard, for cutting by the text. */
    val words: List<SaidWord> = emptyList(),
    /** Which of [words] go, by index. */
    val gone: Set<Int> = emptySet(),
    /** The word last tapped: a long press marks everything from it. */
    val anchor: Int? = null,
    /** What was said twice, and which of it stays, by index. */
    val repeats: List<Repeat> = emptyList(),
    val repeatsStay: Set<Int> = emptySet(),
    val error: String? = null,
)

/** The stretches the [gone] words of [words] take, a run of neighbours as one. */
fun goneStretches(words: List<SaidWord>, gone: Set<Int>): List<Pair<Double, Double>> {
    val out = ArrayList<Pair<Double, Double>>()
    var last = -2
    for (index in gone.sorted()) {
        val word = words.getOrNull(index) ?: continue
        if (index == last + 1 && out.isNotEmpty()) out[out.lastIndex] = out.last().first to word.end
        else out += word.start to word.end
        last = index
    }
    return out
}

/** [words] in paragraphs, by index: one ends after a sentence of eight words or more, or at forty. */
private fun paragraphs(words: List<SaidWord>): List<IntRange> {
    val out = ArrayList<IntRange>()
    var from = 0
    for (index in words.indices) {
        val length = index - from + 1
        val sentence = words[index].text.trimEnd().lastOrNull()?.let { it in ".?!…" } == true
        if ((sentence && length >= 8) || length >= 40 || index == words.lastIndex) {
            out += from..index
            from = index + 1
        }
    }
    return out
}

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
                val (found, words) = heardOf(event)
                // What is surely a filler goes; a word that may be one, or one
                // that runs into its neighbour, stays until a person says so.
                val stay = found.indices.filter { found[it].maybe || !found[it].clean }.toSet()
                val repeats = repeatsOf(words)
                Log.i("corte-editor", "repeats: ${repeats.size} in ${words.size} words, ${repeats.count { it.sure }} sure")
                _ui.update {
                    it.copy(
                        step = FillersStep.Review, fillers = found, stay = stay, words = words, gone = emptySet(), anchor = null,
                        // Something said again further on may be meant: it stays until a person says so.
                        repeats = repeats, repeatsStay = repeats.indices.filter { index -> !repeats[index].sure }.toSet(),
                    )
                }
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

    /** Back to the start when [lane] is not what was heard, or not as it was. */
    fun show(lane: Lane) {
        val now = _ui.value
        if (now.step == FillersStep.Review && now.heard != lane.clips.map(::soundOf)) reset()
    }

    fun reset() = _ui.update { FillersUi(language = it.language, model = it.model) }

    fun listen(lane: Lane) {
        val model = _ui.value.model ?: return
        val first = lane.clips.firstOrNull() ?: return
        val language = _ui.value.language
        _ui.update { it.copy(step = FillersStep.Listening, heard = lane.clips.map(::soundOf), fraction = 0f, error = null) }
        tracker.expect()
        viewModelScope.launch {
            try {
                tracker.start(api.fillersFind(path, first.id, model, language, lane.clips.drop(1).map { it.id }))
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

    fun setRepeatStay(index: Int, stays: Boolean) = _ui.update { it.copy(repeatsStay = if (stays) it.repeatsStay + index else it.repeatsStay - index) }

    /** Every word that is only sometimes a filler, kept or let go at once. */
    fun setMaybes(stay: Boolean) = _ui.update { ui ->
        val maybes = ui.fillers.indices.filter { ui.fillers[it].maybe }.toSet()
        ui.copy(stay = if (stay) ui.stay + maybes else ui.stay - maybes)
    }

    /** One word in or out of what goes; it becomes where a long press marks from. */
    fun toggleWord(index: Int) = _ui.update { ui ->
        ui.copy(gone = if (index in ui.gone) ui.gone - index else ui.gone + index, anchor = index)
    }

    /** Every word from the one last tapped to [index], set as that one is: a whole sentence in two touches. */
    fun markTo(index: Int) = _ui.update { ui ->
        val anchor = ui.anchor ?: return@update ui.copy(gone = ui.gone + index, anchor = index)
        val range = minOf(anchor, index)..maxOf(anchor, index)
        ui.copy(gone = if (anchor in ui.gone) ui.gone + range else ui.gone - range.toSet(), anchor = index)
    }

    fun cut(editor: EditorViewModel, lane: Lane, cuts: List<Pair<Clip, List<Pause>>>, @StringRes label: Int = R.string.phoneFillers_title) {
        if (cuts.isEmpty()) return
        editor.edit(t(label)) { api.apply(path, lane.command(cuts, editor.ui.value.view)) }
        reset()
    }
}

/** The filler words of the selected clip: heard when asked, then looked over one by one and cut. */
@Composable
fun FillersPanel(model: FillersViewModel, editor: EditorViewModel, clip: Clip?, clips: List<Clip>, fps: Double, onClose: () -> Unit) =
    HearPanel(model, editor, clip, clips, fps, onClose, HearMode.Fillers)

/** Everything said in the selected clip, written out: words tapped away are cut from the video. Heard as [FillersPanel] hears. */
@Composable
fun WordsPanel(model: FillersViewModel, editor: EditorViewModel, clip: Clip?, clips: List<Clip>, fps: Double, onClose: () -> Unit) =
    HearPanel(model, editor, clip, clips, fps, onClose, HearMode.Words)

/** What was said twice in the selected clip's lane: the first take of each goes. Heard as [FillersPanel] hears. */
@Composable
fun RepeatsPanel(model: FillersViewModel, editor: EditorViewModel, clip: Clip?, clips: List<Clip>, fps: Double, onClose: () -> Unit) =
    HearPanel(model, editor, clip, clips, fps, onClose, HearMode.Repeats)

/** What is done with the words heard. */
private enum class HearMode(
    @StringRes val title: Int, @StringRes val listening: Int, @StringRes val find: Int, @StringRes val none: Int,
) {
    Fillers(R.string.phoneFillers_title, R.string.phoneFillers_listening, R.string.phoneFillers_find, R.string.phoneFillers_none),
    Words(R.string.phoneText_title, R.string.phoneText_listening, R.string.phoneText_find, R.string.phoneText_none),
    Repeats(R.string.phoneRepeats_title, R.string.phoneText_listening, R.string.phoneRepeats_find, R.string.phoneRepeats_none),
}

@Composable
private fun HearPanel(model: FillersViewModel, editor: EditorViewModel, clip: Clip?, clips: List<Clip>, fps: Double, onClose: () -> Unit, mode: HearMode) {
    val ui by model.ui.collectAsStateWithLifecycle()
    val store = editor.models
    val models by store.state.collectAsStateWithLifecycle()
    val sounding = clip?.takeIf { it.kind.hasSound }
    val offered = FILLER_MODELS.mapNotNull { id -> models.info.transcribers.firstOrNull { it.id == id } }
    LaunchedEffect(Unit) { store.refresh() }
    val lane = remember(sounding, clips) { laneOf(sounding, clips) }
    LaunchedEffect(lane.clips.map(::soundOf)) { if (sounding != null) model.show(lane) }
    LaunchedEffect(offered) {
        if (offered.none { it.id == ui.model && it.downloaded }) offered.firstOrNull { it.downloaded }?.let { model.chooseModel(it.id) }
    }
    val going = ui.fillers.filterIndexed { index, _ -> index !in ui.stay }
    val shown = when (mode) {
        HearMode.Fillers -> ui.fillers
        HearMode.Words -> ui.words
        HearMode.Repeats -> ui.repeats
    }
    val review = sounding != null && ui.step == FillersStep.Review && shown.isNotEmpty()
    val retaken = ui.repeats.filterIndexed { index, _ -> index !in ui.repeatsStay }
    val stretches = lane.cuts(
        when (mode) {
            HearMode.Fillers -> going.map { it.start to it.end }
            HearMode.Words -> goneStretches(ui.words, ui.gone)
            HearMode.Repeats -> retaken.map { ui.words[it.first].start to ui.words[it.again].start }
        },
        fps,
    )
    val count = when (mode) {
        HearMode.Fillers -> going.size
        HearMode.Words -> ui.gone.size
        HearMode.Repeats -> retaken.size
    }
    var query by remember { mutableStateOf("") }
    val hits = remember(query, ui.words) { if (mode == HearMode.Words) saidAt(ui.words, query) else emptyList() }
    var hit by remember(query) { mutableIntStateOf(-1) }
    ToolPanel(
        stringResource(mode.title),
        onClose = onClose,
        scroll = false,
        actions = {
            if (review) {
                AccentButton(
                    stringResource(R.string.phonePauses_cut, count),
                    onClick = {
                        model.cut(editor, lane, stretches, mode.title)
                        onClose()
                    },
                    modifier = Modifier.padding(end = Spacing.sm),
                    enabled = stretches.isNotEmpty(),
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
                        PanelLabel(stringResource(mode.listening))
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
                            stringResource(mode.find),
                            onClick = { model.listen(lane) },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = offered.any { it.id == ui.model && it.downloaded },
                        )
                        ModelPicker(offered, ui.model, models.downloads, { model.chooseModel(it.id) }, store::download)
                    }
                }
                mode == HearMode.Repeats && shown.isNotEmpty() -> {
                    item { PanelLabel(stringResource(R.string.phoneRepeats_hint)) }
                    itemsIndexed(ui.repeats) { index, repeat ->
                        val at = lane.timeline(ui.words[repeat.first].start)
                        RepeatRow(ui.words, repeat, at, stays = index in ui.repeatsStay, onStay = { model.setRepeatStay(index, it) }) {
                            editor.scrubTo((at - 1.0).coerceAtLeast(0.0))
                        }
                    }
                }
                mode == HearMode.Words && shown.isNotEmpty() -> {
                    item {
                        SearchSaid(query, { query = it }, hits.size, hit) { step ->
                            hit = if (hit < 0) (if (step > 0) 0 else hits.lastIndex) else (hit + step).mod(hits.size)
                            editor.scrubTo(lane.timeline(ui.words[hits[hit]].start))
                        }
                    }
                    item {
                        PanelLabel(
                            if (ui.gone.isEmpty()) stringResource(R.string.phoneText_hint)
                            else stringResource(R.string.phoneText_summary, ui.gone.size, "%.1f".format(stretches.sumOf { (_, pauses) -> pauses.sumOf { it.length } })),
                        )
                    }
                    val length = query.split(' ').count { plainWord(it).isNotEmpty() }
                    val lit = hits.flatMap { it until it + length }.toSet()
                    items(paragraphs(ui.words).filter { range -> lit.isEmpty() || range.any { it in lit } }, key = { it.first }) { range ->
                        WordParagraph(ui.words, range, ui.gone, lit, lane, model::toggleWord, model::markTo) { editor.scrubTo(it) }
                    }
                }
                shown.isEmpty() -> item {
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                        PanelLabel(stringResource(mode.none))
                        GhostButton(stringResource(R.string.phonePauses_again), onClick = model::reset, modifier = Modifier.fillMaxWidth())
                    }
                }
                else -> {
                    item { PanelLabel(stringResource(R.string.phoneFillers_hint)) }
                    item { PanelLabel(stringResource(R.string.phoneFillers_hereHint)) }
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
                            at = lane.timeline(filler.start),
                            stays = index in ui.stay,
                            onStay = { model.setStay(index, it) },
                        ) { editor.scrubTo((lane.timeline(filler.start) - 1.0).coerceAtLeast(0.0)) }
                    }
                }
            }
        }
    }
}

/** Looking for something said: the words, how many times they are, and the next and the one before. */
@Composable
private fun SearchSaid(query: String, onQuery: (String) -> Unit, count: Int, at: Int, onStep: (Int) -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(Radii.md)).background(ConcatColors.launchField).padding(start = Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicTextField(
            value = query,
            onValueChange = onQuery,
            singleLine = true,
            textStyle = ConcatType.label.copy(color = ConcatColors.fg),
            cursorBrush = SolidColor(ConcatColors.accent),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = {
                // Out of the way of what was found.
                keyboard?.hide()
                if (count > 0) onStep(1)
            }),
            modifier = Modifier.weight(1f).padding(vertical = 10.dp),
            decorationBox = { field ->
                Box {
                    if (query.isEmpty()) Text(stringResource(R.string.phoneText_search), style = ConcatType.label, color = ConcatColors.fgDim)
                    field()
                }
            },
        )
        if (query.isNotBlank()) {
            Text(
                if (at >= 0) "${at + 1}/$count" else "$count",
                style = ConcatType.label,
                color = if (count > 0) ConcatColors.fg else ConcatColors.warn,
                modifier = Modifier.padding(horizontal = Spacing.sm),
            )
            IconAction(ConcatIcons.ChevronLeft, stringResource(R.string.phoneText_previous), { onStep(-1) }, enabled = count > 0, size = 18.dp, box = 36.dp)
            IconAction(ConcatIcons.ChevronRight, stringResource(R.string.phoneText_next), { onStep(1) }, enabled = count > 0, size = 18.dp, box = 36.dp)
        }
    }
}

/** One thing said twice: the first take struck out, how the second goes, and whether the first stays. */
@Composable
private fun RepeatRow(words: List<SaidWord>, repeat: Repeat, at: Double, stays: Boolean, onStay: (Boolean) -> Unit, onGo: () -> Unit) {
    fun text(from: Int, to: Int) = words.subList(from, to.coerceAtMost(words.size)).joinToString(" ") { it.text }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(Radii.md)).background(ConcatColors.raised).clickable(onClick = onGo)
            .padding(start = Spacing.md, end = Spacing.sm, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Text(shortTimecode(at), style = ConcatType.timecode, color = ConcatColors.fgMuted)
        Column(Modifier.weight(1f)) {
            Text(
                text(repeat.first, repeat.again),
                style = ConcatType.label.copy(textDecoration = if (stays) null else TextDecoration.LineThrough),
                color = if (stays) ConcatColors.fg else ConcatColors.danger,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text(repeat.again, repeat.again + repeat.same + 5) + "…",
                style = ConcatType.label,
                color = ConcatColors.fg,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!repeat.sure) Text(stringResource(R.string.phoneRepeats_maybe), style = ConcatType.caption, color = ConcatColors.warn)
        }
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

/** One paragraph of what was said: its time, which takes the playhead there, and its words, each tapped in or out. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
private fun WordParagraph(
    words: List<SaidWord>,
    range: IntRange,
    gone: Set<Int>,
    /** Found by the search. */
    lit: Set<Int>,
    lane: Lane,
    onTap: (Int) -> Unit,
    onLongPress: (Int) -> Unit,
    onGo: (Double) -> Unit,
) {
    val at = lane.timeline(words[range.first].start)
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(Radii.md)).background(ConcatColors.raised).padding(Spacing.sm),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            shortTimecode(at),
            style = ConcatType.timecode,
            color = ConcatColors.accent,
            modifier = Modifier.clip(RoundedCornerShape(Radii.md)).clickable { onGo(at) }.padding(horizontal = 4.dp, vertical = 2.dp),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            for (index in range) {
                val word = words[index]
                val out = index in gone
                Text(
                    word.text,
                    style = ConcatType.label.copy(
                        textDecoration = if (out) TextDecoration.LineThrough else null,
                        fontStyle = if (word.filler) FontStyle.Italic else null,
                    ),
                    color = when {
                        out -> ConcatColors.danger
                        word.filler -> ConcatColors.fgMuted
                        else -> ConcatColors.fg
                    },
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(
                            when {
                                out -> ConcatColors.danger.copy(alpha = 0.15f)
                                index in lit -> ConcatColors.accent.copy(alpha = 0.3f)
                                else -> ConcatColors.raised
                            },
                        )
                        .combinedClickable(onClick = { onTap(index) }, onLongClick = { onLongPress(index) })
                        .padding(horizontal = 3.dp, vertical = 2.dp),
                )
            }
        }
    }
}
