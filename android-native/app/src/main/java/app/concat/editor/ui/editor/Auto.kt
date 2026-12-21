// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui.editor

import kotlinx.coroutines.flow.first
import app.concat.editor.export.ExportState
import app.concat.editor.export.ExportChoice
import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.concat.editor.R
import app.concat.editor.api.Clip
import app.concat.editor.api.ClipKind
import app.concat.editor.api.Peaks
import app.concat.editor.api.Commands
import app.concat.editor.api.ConcatApi
import app.concat.editor.api.JobTracker
import app.concat.editor.api.ProjectView
import app.concat.editor.api.errorMessage
import app.concat.editor.api.objects
import app.concat.editor.api.wasCancelled
import app.concat.editor.concat
import app.concat.editor.ui.components.AccentButton
import app.concat.editor.ui.components.IconAction
import app.concat.editor.ui.icons.ConcatIcons
import androidx.compose.ui.unit.dp
import app.concat.editor.ui.components.ChoiceChip
import app.concat.editor.ui.components.GhostButton
import app.concat.editor.ui.components.PanelLabel
import app.concat.editor.ui.components.ToolPanel
import app.concat.editor.ui.shortTimecode
import app.concat.editor.ui.theme.ConcatColors
import app.concat.editor.ui.theme.ConcatType
import app.concat.editor.ui.theme.Spacing
import java.io.File
import app.concat.editor.media.MediaCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** How a camera sets off and stops. */
private val SOFT = listOf(0.42, 0.0, 0.58, 1.0)

/** What stays of the noise: a little sounds natural. */
const val NOISE_NATURAL = 0.1
const val NOISE_STRONG = 0.0

/** One kind of job (`task.` or another's events), begun and waited for. Used from the main thread, one at a time. */
class Waiter(private val api: ConcatApi, private val prefix: String, scope: CoroutineScope) {
    private var answer: CompletableDeferred<JSONObject>? = null
    private var told: (JSONObject) -> Unit = {}
    private val tracker = JobTracker(prefix) { event ->
        if (event.optString("event") == "$prefix.progress") told(event) else answer?.complete(event)
    }
    val job get() = tracker.job

    init {
        scope.launch { api.rawEvents.collect { tracker.offer(it) } }
    }

    /** The event that ended the job [begin] names; its failure, thrown. */
    suspend fun run(progress: (JSONObject) -> Unit = {}, begin: suspend () -> String): JSONObject {
        val waiting = CompletableDeferred<JSONObject>()
        answer = waiting
        told = progress
        tracker.expect()
        try {
            tracker.start(begin())
            val event = waiting.await()
            if (event.wasCancelled()) throw CancellationException("stopped")
            if (event.optString("event") == "$prefix.failed") throw IllegalStateException(event.errorMessage(""))
            return event
        } finally {
            tracker.stop()
        }
    }
}

/** What is being done, and how far it is; [fetching] while a model downloads. */
data class Working(@StringRes val label: Int, val fetching: Boolean = false, val fraction: Float? = null)

/** A moment that would make a cover, and how it looks. */
data class CoverPick(val time: Double, val image: Bitmap)

/** What one tap of [AutoViewModel.clean] may do. */
enum class CleanStep(@StringRes val label: Int) {
    Pauses(R.string.phoneClean_pauses),
    Fillers(R.string.phoneClean_fillers),
    Voice(R.string.phoneClean_voice),
    Levels(R.string.phoneClean_levels),
    Colour(R.string.phoneClean_colour),
}

data class AutoUi(
    val working: Working? = null,
    /** The voice being set apart from the noise, by itself. */
    val cleaning: Working? = null,
    /** The moments found for a cover; null until they are looked for. */
    val covers: List<CoverPick>? = null,
    /** What the last cleaning did, a line each. */
    val report: List<String> = emptyList(),
    /** Where a Short is to start and end. */
    val from: Double? = null,
    val to: Double? = null,
)

/** The commands that make the clips of a `picture.follow` answer fill the frame and follow the person, in one step. */
internal fun followCommands(event: JSONObject): List<JSONObject> = event.optJSONArray("follow")?.objects().orEmpty().flatMap { clip ->
    val id = clip.getString("clipId")
    val keys = clip.optJSONArray("keys")?.objects().orEmpty()
    listOf(Commands.clearClipKeys(id, "offsetX"), Commands.fillFrame(id)) + when (keys.size) {
        0 -> emptyList()
        1 -> listOf(Commands.slideClip(id, keys[0].getDouble("value")))
        else -> keys.map { Commands.setClipKey(id, "offsetX", it.getDouble("at"), it.getDouble("value"), SOFT) }
    }
}

/** The clips a reframe is about: the pictures of the main lane. */
internal fun mainPictures(view: ProjectView): List<Clip> {
    val main = view.tracks.getOrNull(mainTrackIndex(view))?.id
    return view.clips.filter { it.trackId == main && (it.kind == ClipKind.Video || it.kind == ClipKind.Image) }
}

/** How far a Short's mark looks for a pause, in seconds either way. */
private const val PAUSE_REACH = 0.6

/**
 * The quietest moment of [peaks] within [reach] seconds of [at], a time in
 * the file: where a cut falls between words. [at] itself when there is no
 * sound there to measure, or it is as quiet as anything near it.
 */
internal fun quietMoment(peaks: Peaks, at: Double, reach: Double): Double {
    val rate = peaks.perSecond.toDouble()
    val count = minOf(peaks.min.size, peaks.max.size)
    if (count == 0 || rate <= 0) return at
    val here = (at * rate).toInt()
    val first = maxOf(0, (here - reach * rate).toInt())
    val last = minOf(count - 1, (here + reach * rate).toInt())
    if (first > last) return at
    fun level(index: Int) = peaks.max[index] - peaks.min[index]
    // The nearest of the quietest, so a mark already in a pause stays put.
    val quietest = (first..last).minWith(compareBy<Int> { level(it) }.thenBy { kotlin.math.abs(it - here) })
    if (here in first..last && level(here) <= level(quietest)) return at
    return (quietest + 0.5) / rate
}

/** Cuts of one clip that touch, or leave only a flicker between them, as one. */
internal fun mergeCuts(cuts: List<Pause>, fps: Double): List<Pause> {
    val out = ArrayList<Pause>()
    for (cut in cuts.sortedBy { it.start }) {
        val last = out.lastOrNull()
        if (last != null && cut.start - last.end < 3.0 / fps) out[out.lastIndex] = Pause(last.start, maxOf(last.end, cut.end))
        else out += cut
    }
    return out
}

/** What the editor does by itself when asked once: a tall frame that follows the person, Shorts, covers, a clean voice, a clean video. */
class AutoViewModel(application: Application, private val path: String, private val editor: EditorViewModel) : AndroidViewModel(application) {
    private val app = application.concat
    private val api = app.api
    private val _ui = MutableStateFlow(AutoUi())
    val ui: StateFlow<AutoUi> = _ui
    private val tasks = Waiter(api, "task", viewModelScope)
    private val voices = Waiter(api, "task", viewModelScope)
    private val hearing = Waiter(api, "fillers", viewModelScope)
    private val finder = VoiceFinder(api, path, viewModelScope)
    private val measurer = Measurer(api, path, viewModelScope)
    private var running: Job? = null

    private fun t(@StringRes id: Int, vararg args: Any): String = getApplication<Application>().getString(id, *args)

    init {
        // The voice set apart whenever a clip asks for it: here, by an agent, or by an undo.
        viewModelScope.launch {
            editor.ui.map { ui -> ui.view?.clips.orEmpty().filter { it.noise != null }.mapNotNull { it.mediaId }.toSet() }
                .distinctUntilChanged().collectLatest { files ->
                    if (files.isEmpty()) return@collectLatest
                    try {
                        voices.run({ event -> _ui.update { it.copy(cleaning = progress(R.string.phoneClear_working, event)) } }) { api.voiceClean(path) }
                        editor.refreshPreview()
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        Log.w(TAG, "voice.clean failed", error)
                        editor.tell(error.message?.ifBlank { null } ?: t(R.string.phoneJobs_didNotWork))
                    } finally {
                        _ui.update { it.copy(cleaning = null) }
                    }
                }
        }
        viewModelScope.launch {
            api.rawEvents.collect { if (it.optString("event") == "task.done" && it.optString("task") == "voice.clean") editor.refreshPreview() }
        }
    }

    private fun progress(@StringRes label: Int, event: JSONObject) =
        Working(label, event.optBoolean("fetching"), event.optDouble("fraction", 0.0).toFloat())

    /** One thing at a time, its trouble said. */
    private fun work(@StringRes label: Int, body: suspend () -> Unit) {
        if (_ui.value.working != null) return
        _ui.update { it.copy(working = Working(label)) }
        running = viewModelScope.launch {
            try {
                body()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "${t(label)} failed", error)
                editor.tell(error.message?.ifBlank { null } ?: t(R.string.phoneJobs_didNotWork))
            } finally {
                _ui.update { it.copy(working = null) }
            }
        }
    }

    fun cancel() {
        val jobs = listOfNotNull(tasks.job, hearing.job)
        running?.cancel()
        viewModelScope.launch { for (job in jobs) runCatching { api.taskCancel(job) }.onFailure { runCatching { api.captionsCancel(job) } } }
    }

    // -- a frame that follows the person --

    /** The clips of [target] that should, following the person; how many have nobody in them. */
    private suspend fun follow(target: String, view: ProjectView): Pair<List<JSONObject>, Int> {
        val clips = mainPictures(view)
        if (clips.isEmpty()) throw IllegalStateException(t(R.string.phoneEditor_selectClipFirst))
        val event = tasks.run({ event -> _ui.update { it.copy(working = progress(R.string.phoneFollow_working, event)) } }) {
            api.pictureFollow(target, clips.map { it.id })
        }
        val nobody = event.optJSONArray("follow")?.objects().orEmpty().count { !it.optBoolean("person") }
        Log.i(TAG, "follow: ${clips.size} clips, $nobody without anybody, ${event.optJSONArray("follow")?.objects().orEmpty().sumOf { it.optJSONArray("keys")?.length() ?: 0 }} keys")
        return followCommands(event) to nobody
    }

    /** The frame made [width] by [height], and the main lane filling it and following whoever is in it. */
    fun reframe(width: Int, height: Int) = work(R.string.phoneFollow_working) {
        val before = editor.ui.value.view ?: return@work
        val view = if (before.width == width && before.height == height) before
        else editor.editNow(t(R.string.phoneFollow_do)) { api.setVideo(path, width, height, before.rateNum, before.rateDen) } ?: return@work
        val (commands, nobody) = follow(path, view)
        editor.editNow(t(R.string.phoneFollow_do)) { api.apply(path, Commands.batch(commands)) }
        editor.tell(if (nobody == 0) t(R.string.phoneFollow_done) else t(R.string.phoneFollow_nobody, nobody))
    }

    // -- both shapes at once --

    /**
     * The video exported as it is, then in the other shape - a tall one wide,
     * a wide one tall - as a project of its own beside it, its picture
     * filling the frame and following whoever is in it. Two videos in the
     * gallery; the second project stays, to change and export again.
     */
    fun exportBoth(choice: ExportChoice) = work(R.string.phoneBoth_working) {
        val view = editor.ui.value.view ?: return@work
        val tall = view.height >= view.width
        val (width, height) = if (tall) 1920 to 1080 else 1080 to 1920
        val name = getApplication<Application>().getString(if (tall) R.string.phoneBoth_wideName else R.string.phoneBoth_tallName, view.name.ifBlank { "Corte" })
        runCatching { api.save(path) }
        val made = api.projectExtract(path, name, 0.0, view.duration)
        try {
            val turned = api.setVideo(made, width, height, view.rateNum, view.rateDen)
            val (commands, _) = follow(made, turned)
            if (commands.isNotEmpty()) api.apply(made, Commands.batch(commands))
            editor.writeCard(made, api.get(made))
        } finally {
            api.close(made, save = true)
        }
        val exports = app.exports
        exports.start(path, view.name.ifBlank { "Corte" }, view.width, view.height, choice).getOrThrow()
        val first = exports.state.first { it !is ExportState.Running }
        if (first !is ExportState.Done) return@work
        api.open(made)
        try {
            exports.dismiss()
            exports.start(made, name, width, height, choice).getOrThrow()
            exports.state.first { it !is ExportState.Running }
        } finally {
            api.close(made, save = false)
        }
        Log.i(TAG, "both: $made")
        editor.tell(t(R.string.phoneBoth_done))
    }

    // -- Shorts --

    // Each mark lands at once where the playhead is, then moves to the pause
    // near it when the sound has been measured: a long video takes a moment.
    fun markFrom() {
        val now = editor.ui.value.position
        _ui.update { ui -> ui.copy(from = now, to = ui.to?.takeIf { it > now }) }
        viewModelScope.launch {
            val at = inPause(now)
            _ui.update { ui -> if (ui.from == now && ui.to?.let { it > at } != false) ui.copy(from = at) else ui }
        }
    }

    fun markTo() {
        val now = editor.ui.value.position
        _ui.update { ui -> ui.copy(to = now, from = ui.from?.takeIf { it < now }) }
        viewModelScope.launch {
            val at = inPause(now)
            _ui.update { ui -> if (ui.to == now && ui.from?.let { it < at } != false) ui.copy(to = at) else ui }
        }
    }

    /** [at] moved to the quietest moment near it in the sound under it, so a Short is not cut in a word. */
    private suspend fun inPause(at: Double): Double {
        val view = editor.ui.value.view ?: return at
        val clip = view.clips
            .filter { (it.kind == ClipKind.Video || it.kind == ClipKind.Audio) && at >= it.start && at <= it.start + it.duration }
            .sortedBy { if (it.trackId == view.tracks.getOrNull(mainTrackIndex(view))?.id) 0 else 1 }
            .firstOrNull() ?: return at
        val file = view.media.firstOrNull { it.id == clip.mediaId }?.path ?: return at
        val peaks = try {
            api.mediaPeaks(path, file, MediaCache.PER_SECOND)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            return at
        }
        val speed = clip.speed.takeIf { it > 0 } ?: 1.0
        val source = clip.sourceStart + (at - clip.start) * speed
        val quiet = quietMoment(peaks, source, PAUSE_REACH * speed)
        return (clip.start + (quiet - clip.sourceStart) / speed).coerceIn(clip.start, clip.start + clip.duration)
    }

    /** The stretch marked, as a project of its own in the list of projects. */
    fun makeShort(name: String, tall: Boolean) {
        val (from, to) = (_ui.value.from ?: 0.0) to (_ui.value.to ?: return)
        val view = editor.ui.value.view ?: return
        work(R.string.phoneShort_working) {
            val made = api.projectExtract(path, name.trim().ifEmpty { t(R.string.phoneShort_name, view.name) }, from, to)
            try {
                if (tall) {
                    val turned = api.setVideo(made, 1080, 1920, view.rateNum, view.rateDen)
                    val (commands, _) = follow(made, turned)
                    api.apply(made, Commands.batch(commands))
                }
                editor.writeCard(made, api.get(made))
            } finally {
                api.close(made, save = true)
            }
            // Opened once more, so the list of projects knows its new shape.
            api.open(made)
            api.close(made, save = false)
            Log.i(TAG, "short: $from-$to in $made")
            _ui.update { it.copy(from = null, to = null) }
            editor.tell(t(R.string.phoneShort_done))
        }
    }

    // -- covers --

    /** Looks for the best moments for a cover, unless it has. */
    fun findCovers(again: Boolean = false) {
        if (_ui.value.covers != null && !again) return
        val view = editor.ui.value.view ?: return
        work(R.string.phoneCover_looking) {
            val event = tasks.run({ event -> _ui.update { it.copy(working = progress(R.string.phoneCover_looking, event)) } }) { api.coverFind(path, 6) }
            val tall = view.height >= view.width
            val width = if (tall) 180 else 320
            val height = (width * view.height / view.width.coerceAtLeast(1)).coerceAtLeast(2)
            val picks = event.optJSONArray("covers")?.objects().orEmpty().mapNotNull { one ->
                val file = File(getApplication<Application>().cacheDir, "cover-pick.png")
                val time = one.getDouble("time")
                runCatching {
                    api.previewFrameTo(path, time, file.absolutePath, width, height)
                    withContext(Dispatchers.IO) { BitmapFactory.decodeFile(file.absolutePath) }
                }.getOrNull()?.let { CoverPick(time, it) }
            }
            Log.i(TAG, "covers: ${picks.map { "%.1f".format(it.time) }}")
            _ui.update { it.copy(covers = picks) }
        }
    }

    /** [title] written on the cover there is, or with nothing to write, the cover without one. */
    fun titleCover(title: String) = work(R.string.phoneCover_title) {
        val view = editor.ui.value.view ?: return@work
        val now = view.cover?.optString("path").orEmpty().ifEmpty { null }?.let(::File)
        val plain = now?.let(CoverArt::plain)
        val picture = plain ?: File(getApplication<Application>().cacheDir, "cover-plain.png").also {
            api.projectCover(path, it.absolutePath, view.width, view.height)
        }
        if (title.isBlank()) {
            if (plain != null) editor.editNow(t(R.string.phoneCover_title)) { api.apply(path, Commands.setCover(picture = plain.absolutePath)) }
            return@work
        }
        val made = withContext(Dispatchers.IO) { CoverArt.write(picture, title, app.mediaDir) }
        Log.i(TAG, "cover: titled")
        editor.editNow(t(R.string.phoneCover_title)) { api.apply(path, Commands.setCover(picture = made.absolutePath)) }
    }

    /** The cover as a picture in the phone's gallery, to upload beside the video. */
    fun saveCover() = work(R.string.phoneCover_saving) {
        val view = editor.ui.value.view ?: return@work
        val file = File(getApplication<Application>().cacheDir, "Portada ${System.currentTimeMillis()}.png")
        api.projectCover(path, file.absolutePath, view.width, view.height)
        withContext(Dispatchers.IO) {
            CoverArt.publish(getApplication(), file)
            file.delete()
        }
        editor.tell(t(R.string.phoneCover_saved))
    }

    // -- a clean voice --

    /** The noise under the voice of [clips] turned down to [keep], or with null as it was recorded. */
    fun clearVoice(clips: List<Clip>, keep: Double?) {
        if (clips.isEmpty()) return
        editor.edit(t(R.string.phoneClear_title)) { api.apply(path, Commands.batch(clips.map { Commands.setClipVoice(it.id, keep) })) }
    }

    // -- a clean video in one tap --

    /** Everything in [steps], one after another, each its own undo step; cuts come first, since they change the rest. */
    fun clean(steps: Set<CleanStep>, language: String, model: String?) = work(R.string.phoneClean_title) { cleanNow(steps, language, model) }

    /** [clean], waited for; its report kept in the panel for what comes after. */
    private suspend fun cleanNow(steps: Set<CleanStep>, language: String, model: String?) {
        _ui.update { it.copy(report = emptyList()) }
        val report = ArrayList<String>()
        fun lane(): Lane {
            val view = editor.ui.value.view ?: return Lane(emptyList())
            val main = view.tracks.getOrNull(mainTrackIndex(view))?.id
            val spoken = spokenTrack(view, main)
            return laneOf(view.clips.firstOrNull { it.trackId == spoken && it.kind.hasSound && !it.muted }, view.clips)
        }
        // One that does not work does not stop the rest.
        suspend fun step(which: CleanStep, body: suspend () -> String) {
            if (which !in steps) return
            _ui.update { it.copy(working = Working(which.label)) }
            report += try {
                body()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "clean: $which failed", error)
                t(R.string.phoneClean_failed, t(which.label), error.message?.ifBlank { null } ?: t(R.string.phoneJobs_didNotWork))
            }
            _ui.update { it.copy(report = report.toList()) }
        }

        val fps = editor.ui.value.view?.fps ?: return
        suspend fun cut(cuts: List<Pair<Clip, List<Pause>>>, @StringRes said: Int, @StringRes none: Int, step: CleanStep): String {
            val real = cuts.filter { it.second.isNotEmpty() }
            if (real.isEmpty()) return t(none)
            val seconds = real.sumOf { (_, pauses) -> pauses.sumOf { it.length } }
            editor.editNow(t(step.label)) { api.apply(path, lane().command(real, editor.ui.value.view)) }
            return t(said, real.sumOf { it.second.size }, "%.1f".format(seconds))
        }

        step(CleanStep.Fillers) {
            val heard = lane()
            val first = heard.clips.firstOrNull() ?: return@step t(R.string.phoneCaptions_noSound)
            val event = hearing.run({ event -> _ui.update { it.copy(working = Working(CleanStep.Fillers.label, fraction = event.optDouble("fraction", 0.0).toFloat())) } }) {
                api.fillersFind(path, first.id, model.orEmpty(), language, heard.clips.drop(1).map { it.id })
            }
            val (fillers, words) = heardOf(event)
            val stretches = fillers.filter { !it.maybe && it.clean }.map { it.start to it.end } +
                repeatsOf(words).filter { it.sure }.map { words[it.first].start to words[it.again].start }
            cut(heard.cuts(stretches, fps).map { (clip, pauses) -> clip to mergeCuts(pauses, fps) }, R.string.phoneClean_fillersDone, R.string.phoneClean_fillersNone, CleanStep.Fillers)
        }
        step(CleanStep.Pauses) {
            val heard = lane()
            if (heard.clips.isEmpty()) return@step t(R.string.phoneCaptions_noSound)
            val found = finder.hear(heard.clips) { done -> _ui.update { it.copy(working = Working(CleanStep.Pauses.label, fraction = done)) } }
            cut(heard.clips.map { it to pausesOf(found.speech[it.id].orEmpty(), it, fps, 0.5) }, R.string.phoneClean_pausesDone, R.string.phoneClean_pausesNone, CleanStep.Pauses)
        }
        step(CleanStep.Voice) {
            val clips = lane().clips
            if (clips.isEmpty()) return@step t(R.string.phoneCaptions_noSound)
            editor.editNow(t(CleanStep.Voice.label)) { api.apply(path, Commands.batch(clips.map { Commands.setClipVoice(it.id, NOISE_NATURAL) })) }
            t(R.string.phoneClean_voiceDone)
        }
        step(CleanStep.Levels) {
            val heard = editor.ui.value.view?.let(::heardClips).orEmpty().filter { !it.volumeKeyed }
            val music = musicOf(heard)
            val volumes = measurer.measure(voices = heard.map { it.id }.filter { it !in music }, music = music.toList()).volumes
            if (volumes.isEmpty()) return@step t(R.string.phoneCaptions_noSound)
            editor.matched(volumes)
            editor.editNow(t(CleanStep.Levels.label)) { api.apply(path, Commands.batch(volumes.map { (id, volume) -> Commands.updateClip(id, JSONObject().put("volume", volume)) })) }
            t(R.string.phoneLevels_done, volumes.size)
        }
        step(CleanStep.Colour) {
            val view = editor.ui.value.view ?: return@step t(R.string.phoneColour_fine)
            val looks = measurer.measure(colour = filmed(view).map { it.id }).looks.filterValues { it.isNotEmpty() }
            if (looks.isEmpty()) return@step t(R.string.phoneColour_fine)
            editor.editNow(t(CleanStep.Colour.label)) { api.apply(path, Commands.batch(colourCommands(editor.ui.value.view ?: view, looks))) }
            t(R.string.phoneColour_done, looks.size)
        }
        Log.i(TAG, "clean: $report")
    }

    /**
     * A recipe: the cleaning it names, then the zoom, the emojis and the
     * bar it asks for, one after another, each said in the report. One
     * that does not work does not stop the rest.
     */
    fun runRecipe(recipe: Recipe, boost: BoostViewModel, language: String, model: String?) = work(R.string.phoneClean_title) {
        cleanNow(recipe.clean, language, model)
        val report = _ui.value.report.toMutableList()
        suspend fun extra(@StringRes label: Int, body: suspend () -> String?) {
            _ui.update { it.copy(working = Working(label)) }
            val said = try {
                body()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "recipe: ${t(label)} failed", error)
                t(R.string.phoneClean_failed, t(label), error.message?.ifBlank { null } ?: t(R.string.phoneJobs_didNotWork))
            }
            if (said != null) report += said
            _ui.update { it.copy(report = report.toList()) }
        }
        recipe.zoom?.let { style -> extra(R.string.phoneZoom_title) { boost.zoomNow(style) } }
        if (recipe.emojis) {
            extra(R.string.phoneEmoji_title) {
                if (model == null) t(R.string.phoneClean_needsModel) else boost.emojisNow(model, language, top = true)
            }
        }
        if (recipe.bar) extra(R.string.phoneBar_title) { boost.putBarNow(BAR_COLOURS[0], top = false) }
        Log.i(TAG, "recipe ${recipe.name}: $report")
    }

    private companion object {
        const val TAG = "concat-editor"
    }
}

/** What is under way, its bar, and a way to stop it. */
@Composable
internal fun WorkingRow(working: Working, onCancel: (() -> Unit)? = null) {
    val done = working.fraction
    PanelLabel(
        if (working.fetching) stringResource(R.string.phoneCutout_fetching, ((done ?: 0f) * 100).toInt())
        else stringResource(working.label) + if (done != null && done > 0f) " · ${(done * 100).toInt()}%" else "…",
    )
    if (done != null && done > 0f) {
        LinearProgressIndicator({ done }, Modifier.fillMaxWidth(), color = ConcatColors.accent, trackColor = ConcatColors.raised)
    } else {
        LinearProgressIndicator(Modifier.fillMaxWidth(), color = ConcatColors.accent, trackColor = ConcatColors.raised)
    }
    if (onCancel != null) GhostButton(stringResource(R.string.common_cancel), onClick = onCancel, modifier = Modifier.fillMaxWidth())
}

@Composable
internal fun SwitchRow(text: String, on: Boolean, onChange: (Boolean) -> Unit, note: String? = null, enabled: Boolean = true) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
            Text(text, style = ConcatType.label, color = if (enabled) ConcatColors.fg else ConcatColors.fgDim)
            if (note != null) Text(note, style = ConcatType.caption, color = ConcatColors.fgMuted)
        }
        Switch(
            checked = on && enabled, onCheckedChange = onChange, enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = ConcatColors.onAccent, checkedTrackColor = ConcatColors.accent,
                uncheckedThumbColor = ConcatColors.fgDim, uncheckedTrackColor = ConcatColors.raised,
            ),
        )
    }
}

/** The noise under the selected clip's voice, or under the whole lane's. */
@Composable
fun ClearVoicePanel(clip: Clip, view: ProjectView, auto: AutoViewModel, onClose: () -> Unit) {
    val ui by auto.ui.collectAsStateWithLifecycle()
    val lane = laneOf(clip, view.clips).clips
    var whole by remember(clip.id) { mutableStateOf(lane.size > 1) }
    val clips = if (whole) lane else listOf(clip)
    ToolPanel(stringResource(R.string.phoneClear_title), onClose = onClose) {
        PanelLabel(stringResource(R.string.phoneClear_explain))
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            for ((label, keep) in listOf(R.string.phoneClear_off to null, R.string.phoneClear_natural to NOISE_NATURAL, R.string.phoneClear_strong to NOISE_STRONG)) {
                ChoiceChip(stringResource(label), selected = clip.noise == keep, onClick = { auto.clearVoice(clips, keep) })
            }
        }
        if (lane.size > 1) SwitchRow(stringResource(R.string.phoneClear_whole, lane.size), whole, { whole = it })
        val cleaning = ui.cleaning
        if (cleaning != null) WorkingRow(cleaning) else if (clip.noise != null) PanelLabel(stringResource(R.string.phoneClear_done))
    }
}

/** A stretch of this video made a Short: marked with the playhead, named, done. */
@Composable
fun ShortPanel(view: ProjectView, position: Double, auto: AutoViewModel, onAgents: () -> Unit, onClose: () -> Unit) {
    val ui by auto.ui.collectAsStateWithLifecycle()
    var name by remember { mutableStateOf("") }
    var tall by remember { mutableStateOf(true) }
    val working = ui.working
    ToolPanel(
        stringResource(R.string.phoneShort_title), onClose = onClose,
        actions = {
            if (working == null) {
                AccentButton(
                    stringResource(R.string.phoneShort_make), onClick = { auto.makeShort(name, tall) },
                    modifier = Modifier.padding(end = Spacing.sm), enabled = ui.to != null, height = androidx.compose.ui.unit.Dp(34f),
                )
            }
        },
    ) {
        if (working != null) return@ToolPanel WorkingRow(working, auto::cancel)
        PanelLabel(stringResource(R.string.phoneShort_explain))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            GhostButton(stringResource(R.string.phoneShort_from, ui.from?.let(::shortTimecode) ?: "00:00"), onClick = auto::markFrom, modifier = Modifier.weight(1f))
            GhostButton(stringResource(R.string.phoneShort_to, ui.to?.let(::shortTimecode) ?: "--:--"), onClick = auto::markTo, modifier = Modifier.weight(1f))
        }
        OutlinedTextField(
            name, { name = it }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text(stringResource(R.string.phoneShort_nameLabel)) },
        )
        SwitchRow(stringResource(R.string.phoneShort_tall), tall, { tall = it })
        GhostButton(stringResource(R.string.phoneShort_agent), onClick = onAgents, modifier = Modifier.fillMaxWidth())
    }
}

/**
 * One tap for what most videos need: the cleaning steps, and if wanted a
 * zoom, emojis and a progress bar after them. What is switched on can be
 * saved as a recipe and done again on the next video with one tap.
 */
@Composable
fun CleanPanel(auto: AutoViewModel, boost: BoostViewModel, editor: EditorViewModel, onClose: () -> Unit) {
    val ui by auto.ui.collectAsStateWithLifecycle()
    val view = editor.ui.collectAsStateWithLifecycle().value.view
    // Where the history stood when the last run began: what "before" goes back to.
    var startedAt by remember { mutableStateOf<Long?>(null) }
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val store = context.concat.models
    val models by store.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { store.refresh() }
    val ready = FILLER_MODELS.filter { id -> models.info.transcribers.any { it.id == id && it.downloaded } }
    var best by remember { mutableStateOf(false) }
    val model = if (best && BEST_FILLER_MODEL in ready) BEST_FILLER_MODEL else ready.firstOrNull()
    val language = if (androidx.compose.ui.platform.LocalConfiguration.current.locales[0].language == "en") "en" else "es"
    var off by remember { mutableStateOf(emptySet<CleanStep>()) }
    var zoom by remember { mutableStateOf(false) }
    var emojis by remember { mutableStateOf(false) }
    var bar by remember { mutableStateOf(false) }
    var recipes by remember { mutableStateOf(Recipes.load(context)) }
    var naming by remember { mutableStateOf<String?>(null) }
    val steps = CleanStep.entries.filter { it !in off && (it != CleanStep.Fillers || model != null) }.toSet()
    val now = Recipe("", steps, if (zoom) ZoomStyle.Soft else null, emojis && model != null, bar)
    val anything = steps.isNotEmpty() || now.zoom != null || now.emojis || now.bar
    val working = ui.working
    ToolPanel(
        stringResource(R.string.phoneClean_title), onClose = onClose,
        actions = {
            if (working == null) {
                AccentButton(
                    stringResource(R.string.phoneClean_do), onClick = { startedAt = view?.stepsMade; auto.runRecipe(now, boost, language, model) },
                    modifier = Modifier.padding(end = Spacing.sm), enabled = anything, height = androidx.compose.ui.unit.Dp(34f),
                )
            }
        },
    ) {
        for (line in ui.report) Text(line, style = ConcatType.label, color = ConcatColors.fg)
        if (working != null) return@ToolPanel WorkingRow(working, auto::cancel)
        PanelLabel(stringResource(if (ui.report.isEmpty()) R.string.phoneClean_explain else R.string.phoneClean_done))
        val since = startedAt
        if (ui.report.isNotEmpty() && since != null && view != null) {
            HoldToCompare((view.stepsMade - since).toInt(), canRedo = view.canRedo, model = editor)
        }
        if (recipes.isNotEmpty()) {
            PanelLabel(stringResource(R.string.phoneRecipe_saved))
            for (recipe in recipes) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    GhostButton(
                        recipe.name, onClick = { startedAt = view?.stepsMade; auto.runRecipe(recipe.copy(clean = recipe.clean.filter { it != CleanStep.Fillers || model != null }.toSet()), boost, language, model) },
                        modifier = Modifier.weight(1f), icon = ConcatIcons.Play,
                    )
                    IconAction(ConcatIcons.Trash, stringResource(R.string.phoneRecipe_delete, recipe.name), {
                        recipes = recipes - recipe
                        Recipes.save(context, recipes)
                    }, size = 18.dp)
                }
            }
        }
        for (step in CleanStep.entries) {
            val missing = step == CleanStep.Fillers && model == null
            SwitchRow(
                stringResource(step.label), step !in off, { on -> off = if (on) off - step else off + step },
                note = if (missing) stringResource(R.string.phoneClean_needsModel) else null, enabled = !missing,
            )
        }
        // Only a choice where there is another to choose from.
        if (BEST_FILLER_MODEL in ready && ready.size > 1) {
            SwitchRow(stringResource(R.string.phoneClean_best), best, { best = it }, note = stringResource(R.string.phoneClean_bestNote))
        }
        PanelLabel(stringResource(R.string.phoneRecipe_extras))
        SwitchRow(stringResource(R.string.phoneZoom_title), zoom, { zoom = it }, note = stringResource(R.string.phoneZoom_soft))
        SwitchRow(
            stringResource(R.string.phoneEmoji_title), emojis && model != null, { emojis = it },
            note = if (model == null) stringResource(R.string.phoneClean_needsModel) else null, enabled = model != null,
        )
        SwitchRow(stringResource(R.string.phoneBar_title), bar, { bar = it })
        val name = naming
        if (name == null) {
            GhostButton(stringResource(R.string.phoneRecipe_save), onClick = { naming = "" }, modifier = Modifier.fillMaxWidth(), enabled = anything)
        } else {
            OutlinedTextField(
                name, { naming = it.take(40) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.phoneRecipe_name)) },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                GhostButton(stringResource(R.string.common_cancel), onClick = { naming = null }, modifier = Modifier.weight(1f))
                AccentButton(
                    stringResource(R.string.phoneRecipe_keep), onClick = {
                        recipes = Recipes.with(recipes, now.copy(name = name.trim()))
                        Recipes.save(context, recipes)
                        naming = null
                    },
                    modifier = Modifier.weight(1f), enabled = name.isNotBlank(),
                )
            }
        }
    }
}
