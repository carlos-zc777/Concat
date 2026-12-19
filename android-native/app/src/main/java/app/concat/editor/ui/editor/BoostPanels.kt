// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui.editor

import android.app.Application
import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.ui.Alignment
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.concat.editor.R
import app.concat.editor.api.Clip
import app.concat.editor.api.ClipKind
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
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Straight from one key to the next: a bar that moves at an even pace. */
private val EVEN = listOf(0.0, 0.0, 1.0, 1.0)

/** In and out gently. */
private val GENTLE = listOf(0.42, 0.0, 0.58, 1.0)

/** How finely a song's loudness is read to find its beats. */
private const val BEAT_RATE = 100

/** The progress bar's colours. */
internal val BAR_COLOURS = listOf("#22d3ee", "#ef4444", "#facc15", "#ffffff")

data class BoostUi(
    val working: Working? = null,
    /** Sentences that would make a hook; null until heard. */
    val hooks: List<String>? = null,
    /** Where emojis would come up: each word heard and its emoji; null until heard. */
    val emojis: List<Pair<HeardWord, String>>? = null,
    /** What the last thing done said. */
    val said: String? = null,
)

/**
 * The tools that keep people watching and get the video out: zooms by the
 * phrase, a hook, a progress bar, cuts on the beat (2.1); words covered and
 * chapters (2.2). Each is one undo step where it can be.
 */
class BoostViewModel(application: Application, private val path: String, private val editor: EditorViewModel) : AndroidViewModel(application) {
    private val app = application.concat
    private val api = app.api
    private val _ui = MutableStateFlow(BoostUi())
    val ui: StateFlow<BoostUi> = _ui
    private val hearing = Waiter(api, "fillers", viewModelScope)
    private val finder = VoiceFinder(api, path, viewModelScope)
    private var running: Job? = null

    private fun t(@StringRes id: Int, vararg args: Any): String = getApplication<Application>().getString(id, *args)

    /** One thing at a time; what it ends with is said in the panel and below the preview. */
    private fun work(@StringRes label: Int, body: suspend () -> String?) {
        if (_ui.value.working != null) return
        _ui.update { it.copy(working = Working(label), said = null) }
        running = viewModelScope.launch {
            try {
                val said = body()
                if (said != null) {
                    _ui.update { it.copy(said = said) }
                    editor.tell(said)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "${t(label)} failed", error)
                val said = error.message?.ifBlank { null } ?: t(R.string.phoneJobs_didNotWork)
                _ui.update { it.copy(said = said) }
                editor.tell(said)
            } finally {
                _ui.update { it.copy(working = null) }
            }
        }
    }

    fun cancel() {
        val job = hearing.job
        running?.cancel()
        if (job != null) viewModelScope.launch { runCatching { api.captionsCancel(job) } }
    }

    /** The lane where somebody speaks, its sounding clips in order. */
    private fun spoken(view: ProjectView): Lane {
        val main = view.tracks.getOrNull(mainTrackIndex(view))?.id
        val lane = spokenTrack(view, main)
        return laneOf(view.clips.firstOrNull { it.trackId == lane && it.kind.hasSound && !it.muted }, view.clips)
    }

    /** Every word said on the spoken lane, in seconds on the timeline. */
    private suspend fun words(@StringRes label: Int, model: String, language: String): List<HeardWord> {
        val view = editor.ui.value.view ?: return emptyList()
        val lane = spoken(view)
        val first = lane.clips.firstOrNull() ?: throw IllegalStateException(t(R.string.phoneCaptions_noSound))
        val event = hearing.run({ event -> _ui.update { it.copy(working = Working(label, fraction = event.optDouble("fraction", 0.0).toFloat())) } }) {
            api.fillersFind(path, first.id, model, language, lane.clips.drop(1).map { it.id })
        }
        val (_, said) = heardOf(event)
        return said.map { HeardWord(lane.timeline(it.start), lane.timeline(it.end), it.text, it.filler) }
    }

    // -- zoom --

    fun zoom(style: ZoomStyle) = work(R.string.phoneZoom_working) { zoomNow(style) }

    /** [zoom], waited for: what it ends with to say. */
    suspend fun zoomNow(style: ZoomStyle): String? {
        val view = editor.ui.value.view ?: return null
        val lane = spoken(view)
        if (lane.clips.isEmpty()) return t(R.string.phoneCaptions_noSound)
        val found = finder.hear(lane.clips) { done -> _ui.update { it.copy(working = Working(R.string.phoneZoom_working, fraction = done)) } }
        val speech = lane.clips.flatMap { clip ->
            val speed = clip.speed.takeIf { it > 0 } ?: 1.0
            found.speech[clip.id].orEmpty().map { (a, b) -> clip.start + a / speed to clip.start + b / speed }
        }
        val phrases = phrasesOf(speech)
        val curve = zoomCurve(phrases, style, 1.0 / view.fps.coerceAtLeast(1.0))
        if (phrases.size < 2 || curve.isEmpty()) return t(R.string.phoneZoom_none)
        val now = editor.ui.value.view ?: view
        val ease = if (style == ZoomStyle.Soft) GENTLE else EVEN
        val commands = mainPictures(now).flatMap { clip ->
            listOf(Commands.clearClipKeys(clip.id, "scale")) +
                keysOn(clip, curve).map { (at, times) -> Commands.setClipKey(clip.id, "scale", at, clip.scale * times, ease) }
        }
        if (commands.isEmpty()) return t(R.string.phoneEditor_selectClipFirst)
        editor.editNow(t(R.string.phoneZoom_title)) { api.apply(path, Commands.batch(commands)) }
        Log.i(TAG, "zoom: $style over ${phrases.size} phrases")
        return t(R.string.phoneZoom_done, phrases.size)
    }

    fun unzoom() = work(R.string.phoneZoom_title) {
        val view = editor.ui.value.view ?: return@work null
        val clips = mainPictures(view).filter { it.keys["scale"]?.isNotEmpty() == true }
        if (clips.isEmpty()) return@work t(R.string.phoneZoom_removed)
        editor.editNow(t(R.string.phoneZoom_off)) { api.apply(path, Commands.batch(clips.map { Commands.clearClipKeys(it.id, "scale") })) }
        t(R.string.phoneZoom_removed)
    }

    // -- the hook --

    fun listenHooks(model: String, language: String) = work(R.string.phoneHook_working) {
        val picks = hookPicks(sentencesOf(words(R.string.phoneHook_working, model, language)))
        _ui.update { it.copy(hooks = picks) }
        if (picks.isEmpty()) t(R.string.phoneHook_none) else null
    }

    /** [text] big at the very start for [seconds], coming in with a pop. */
    fun putHook(text: String, seconds: Double) = work(R.string.phoneHook_title) {
        val view = editor.ui.value.view ?: return@work null
        val tall = view.height >= view.width
        val style = Commands.textStyle(text.trim(), if (tall) 0.042 else 0.065, "#FFFFFF", fontWeight = 800.0)
            .put("background", "#000000D9").put("backgroundRadius", 0.02).put("shadow", false).put("maxWidth", 0.86)
        editor.editNow(t(R.string.phoneHook_title)) {
            val added = api.apply(path, Commands.addTextClip(0.0, style, duration = seconds, offsetY = if (tall) -0.27 else -0.3))
            val id = added.createdId ?: return@editNow added
            api.apply(path, Commands.updateClip(id, JSONObject().put("motion", JSONObject().put("in", JSONObject().put("kind", "pop").put("seconds", 0.4)))))
        }
        t(R.string.phoneHook_done)
    }

    // -- emojis --

    fun listenEmojis(model: String, language: String) = work(R.string.phoneEmoji_working) {
        val picks = emojiPicks(words(R.string.phoneEmoji_working, model, language))
        _ui.update { it.copy(emojis = picks) }
        if (picks.isEmpty()) t(R.string.phoneEmoji_none) else null
    }

    /** [picks] over the video, each big for [seconds] where its word is said, popping in: one undo step. */
    fun putEmojis(picks: List<Pair<HeardWord, String>>, seconds: Double, top: Boolean) = work(R.string.phoneEmoji_title) { putEmojisNow(picks, seconds, top) }

    private suspend fun putEmojisNow(picks: List<Pair<HeardWord, String>>, seconds: Double, top: Boolean): String? {
        val view = editor.ui.value.view ?: return null
        if (picks.isEmpty()) return null
        val tall = view.height >= view.width
        val pop = JSONObject().put("motion", JSONObject().put("in", JSONObject().put("kind", "pop").put("seconds", 0.25)))
        val before = view.clips.map { it.id }.toSet()
        editor.editNow(t(R.string.phoneEmoji_title)) {
            // All of them in one step, then their pop in another: a batch cannot name what it makes.
            val added = api.apply(path, Commands.batch(picks.map { (word, emoji) ->
                val style = Commands.textStyle(emoji, if (tall) 0.09 else 0.13, "#FFFFFF").put("shadow", false)
                Commands.addTextClip(word.start, style, duration = seconds, offsetY = if (top) -0.28 else 0.05)
            }))
            val made = added.clips.filter { it.id !in before && it.kind == ClipKind.Text }.map { it.id }
            if (made.isEmpty()) added else api.apply(path, Commands.batch(made.map { Commands.updateClip(it, pop) }))
        }
        Log.i(TAG, "emojis: ${picks.size}")
        return t(R.string.phoneEmoji_done, picks.size)
    }

    /** Emojis heard and put in one go, every one kept: what a recipe does. */
    suspend fun emojisNow(model: String, language: String, top: Boolean): String? {
        val picks = emojiPicks(words(R.string.phoneEmoji_working, model, language))
        if (picks.isEmpty()) return t(R.string.phoneEmoji_none)
        _ui.update { it.copy(emojis = picks) }
        return putEmojisNow(picks, 1.2, top)
    }

    // -- the progress bar --

    /** A bar the frame's width that comes in from the left over the whole video, at the bottom or the top. */
    fun putBar(colour: String, top: Boolean) = work(R.string.phoneBar_title) { putBarNow(colour, top) }

    /** [putBar], waited for. */
    suspend fun putBarNow(colour: String, top: Boolean): String? {
        val view = editor.ui.value.view ?: return null
        val name = t(R.string.phoneBar_title)
        val old = view.clips.filter { it.kind == ClipKind.Shape && it.name == name }.map { it.id }
        val length = view.clips.filter { it.id !in old }.maxOfOrNull { it.end } ?: 0.0
        if (length <= 0.0) return t(R.string.phoneEditor_selectClipFirst)
        val thick = 0.012
        val style = JSONObject().put("kind", "square").put("width", view.width.toDouble() / view.height.coerceAtLeast(1))
            .put("height", thick).put("cornerRadius", 0.0).put("fill", colour)
        editor.editNow(t(R.string.phoneBar_title)) {
            if (old.isNotEmpty()) api.apply(path, Commands.removeClips(old, ripple = false))
            val added = api.apply(path, Commands.addShapeClip(0.0, style, name, duration = length))
            val id = added.createdId ?: return@editNow added
            val y = (0.5 - thick / 2) * if (top) -1 else 1
            api.apply(
                path,
                Commands.batch(
                    listOf(
                        Commands.setClipTransform(id, 1.0, 0.0, y, 0.0),
                        Commands.setClipKey(id, "offsetX", 0.0, -1.0, EVEN),
                        Commands.setClipKey(id, "offsetX", 1.0, 0.0, EVEN),
                    ),
                ),
            )
        }
        return t(R.string.phoneBar_done)
    }

    fun removeBar() = work(R.string.phoneBar_title) {
        val view = editor.ui.value.view ?: return@work null
        val old = view.clips.filter { it.kind == ClipKind.Shape && it.name == t(R.string.phoneBar_title) }.map { it.id }
        if (old.isNotEmpty()) editor.editNow(t(R.string.phoneBar_title)) { api.apply(path, Commands.removeClips(old, ripple = false)) }
        t(R.string.phoneBar_removed)
    }

    // -- cuts on the beat --

    /** The song under the video: the longest sound that is not on the spoken lane. */
    private fun songOf(view: ProjectView): Clip? {
        val spokenLane = spoken(view).clips.firstOrNull()?.trackId
        return view.clips.filter { it.kind == ClipKind.Audio && !it.muted && it.trackId != spokenLane }.maxByOrNull { it.duration }
    }

    fun toBeat(every: Int) = work(R.string.phoneBeats_working) {
        val view = editor.ui.value.view ?: return@work null
        val song = songOf(view) ?: return@work t(R.string.phoneBeats_noMusic)
        val pictures = mainPictures(view).sortedBy { it.start }
        if (pictures.isEmpty()) return@work t(R.string.phoneBeats_noClips)
        val file = view.media.firstOrNull { it.id == song.mediaId }?.path ?: return@work t(R.string.phoneBeats_noMusic)
        val peaks = api.mediaPeaks(path, file, BEAT_RATE)
        val level = FloatArray(minOf(peaks.min.size, peaks.max.size)) { peaks.max[it] - peaks.min[it] }
        val (beats, bpm) = withContext(Dispatchers.Default) { beatsOf(level, peaks.perSecond.toDouble()) }
        val speed = song.speed.takeIf { it > 0 } ?: 1.0
        val onTimeline = beats.map { song.start + (it - song.sourceStart) / speed }.filter { it >= song.start - 1e-6 && it <= song.end + 1e-6 }
        if (onTimeline.size < 2) return@work t(R.string.phoneBeats_noBeat)
        val trims = beatTrims(pictures, onTimeline, every) { clip ->
            val whole = view.media.firstOrNull { it.id == clip.mediaId }?.duration
            val clipSpeed = clip.speed.takeIf { it > 0 } ?: 1.0
            if (whole == null) clip.duration else ((whole - clip.sourceStart) / clipSpeed).coerceAtLeast(clip.duration)
        }
        if (trims.isEmpty()) return@work t(R.string.phoneBeats_already)
        editor.editNow(t(R.string.phoneBeats_title)) { api.apply(path, Commands.batch(trims.map { (id, change) -> Commands.trimClip(id, "end", change, ripple = true) })) }
        Log.i(TAG, "beats: ${beats.size} at ${bpm.toInt()} bpm, ${trims.size} trims")
        t(R.string.phoneBeats_done, trims.size, bpm.toInt())
    }

    // -- words covered --

    fun censor(written: String, common: Boolean, beep: Boolean, model: String, language: String) = work(R.string.phoneCensor_working) {
        val asked = wordsAsked(written, common)
        if (asked.isEmpty()) return@work t(R.string.phoneCensor_nothing)
        val hit = coveredWords(words(R.string.phoneCensor_working, model, language), asked)
        if (hit.isEmpty()) return@work t(R.string.phoneCensor_none)
        val stretches = hit.map { (it.start - 0.03).coerceAtLeast(0.0) to it.end + 0.03 }
        val view = editor.ui.value.view ?: return@work null
        val commands = spoken(view).clips.flatMap { clip ->
            silenceKeys(clip, stretches, clip.volume).map { (at, volume) -> Commands.setClipKey(clip.id, "volume", at, volume, EVEN) }
        }
        if (commands.isEmpty()) return@work t(R.string.phoneCaptions_noSound)
        editor.editNow(t(R.string.phoneCensor_title)) { api.apply(path, Commands.batch(commands)) }
        if (beep) {
            val length = stretches.maxOf { it.second } + 0.1
            val file = File(app.mediaDir, "${t(R.string.phoneCensor_beepName)} ${System.currentTimeMillis()}.wav")
            withContext(Dispatchers.IO) { file.writeBytes(beepWav(stretches, length)) }
            editor.placeSound(file.absolutePath, 0.0, t(R.string.phoneCensor_title))
        }
        Log.i(TAG, "censor: ${hit.size} words")
        t(R.string.phoneCensor_done, hit.size)
    }

    // -- chapters --

    /** Chapters for the video as it is now, from what is said: none when it is too short. */
    fun chapters(model: String, language: String, then: (List<Chapter>) -> Unit) = work(R.string.phonePublish_chaptersWorking) {
        val heard = words(R.string.phonePublish_chaptersWorking, model, language)
        val length = editor.ui.value.view?.duration ?: 0.0
        val made = chaptersOf(heard, length) { t(R.string.phonePublish_part, it) }
        Log.i(TAG, "chapters: ${made.size} over ${length.toInt()} s")
        if (made.isEmpty()) return@work t(R.string.phonePublish_chaptersShort)
        then(made)
        t(R.string.phonePublish_chaptersDone, made.size)
    }

    private companion object {
        const val TAG = "concat-editor"
    }
}

/** The model that hears words well enough, if one is downloaded, and the language to hear in. */
@Composable
private fun wordModel(): Pair<String?, String> {
    val store = LocalContext.current.applicationContext.concat.models
    val models by store.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { store.refresh() }
    val model = FILLER_MODELS.firstOrNull { id -> models.info.transcribers.any { it.id == id && it.downloaded } }
    val language = if (LocalConfiguration.current.locales[0].language == "en") "en" else "es"
    return model to language
}

@Composable
private fun Said(ui: BoostUi) {
    ui.said?.let { Text(it, style = ConcatType.label, color = ConcatColors.fg) }
}

@Composable
fun ZoomPanel(boost: BoostViewModel, onClose: () -> Unit) {
    val ui by boost.ui.collectAsStateWithLifecycle()
    var style by remember { mutableStateOf(ZoomStyle.Soft) }
    val working = ui.working
    ToolPanel(
        stringResource(R.string.phoneZoom_title), onClose = onClose,
        actions = {
            if (working == null) {
                AccentButton(stringResource(R.string.phoneZoom_do), onClick = { boost.zoom(style) }, modifier = Modifier.padding(end = Spacing.sm), height = androidx.compose.ui.unit.Dp(34f))
            }
        },
    ) {
        if (working != null) return@ToolPanel WorkingRow(working, boost::cancel)
        Said(ui)
        PanelLabel(stringResource(R.string.phoneZoom_explain))
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            ChoiceChip(stringResource(R.string.phoneZoom_soft), style == ZoomStyle.Soft, onClick = { style = ZoomStyle.Soft })
            ChoiceChip(stringResource(R.string.phoneZoom_punch), style == ZoomStyle.Punch, onClick = { style = ZoomStyle.Punch })
        }
        PanelLabel(stringResource(if (style == ZoomStyle.Soft) R.string.phoneZoom_softNote else R.string.phoneZoom_punchNote))
        GhostButton(stringResource(R.string.phoneZoom_off), onClick = boost::unzoom, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
fun HookPanel(boost: BoostViewModel, onClose: () -> Unit) {
    val ui by boost.ui.collectAsStateWithLifecycle()
    val (model, language) = wordModel()
    var text by remember { mutableStateOf("") }
    var seconds by remember { mutableFloatStateOf(3f) }
    val working = ui.working
    LaunchedEffect(ui.hooks) { if (text.isBlank()) ui.hooks?.firstOrNull()?.let { text = it } }
    ToolPanel(
        stringResource(R.string.phoneHook_title), onClose = onClose,
        actions = {
            if (working == null) {
                AccentButton(
                    stringResource(R.string.phoneHook_put), onClick = { boost.putHook(text, seconds.toDouble()) },
                    modifier = Modifier.padding(end = Spacing.sm), enabled = text.isNotBlank(), height = androidx.compose.ui.unit.Dp(34f),
                )
            }
        },
    ) {
        if (working != null) return@ToolPanel WorkingRow(working, boost::cancel)
        Said(ui)
        PanelLabel(stringResource(R.string.phoneHook_explain))
        GhostButton(
            stringResource(R.string.phoneHook_listen), onClick = { if (model != null) boost.listenHooks(model, language) },
            modifier = Modifier.fillMaxWidth(), enabled = model != null,
        )
        if (model == null) PanelLabel(stringResource(R.string.phoneClean_needsModel))
        for (pick in ui.hooks.orEmpty()) {
            Text(
                pick, style = ConcatType.label, color = if (pick == text) ConcatColors.accent else ConcatColors.fg,
                modifier = Modifier.fillMaxWidth().clickable { text = pick }.padding(vertical = Spacing.xs),
            )
        }
        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.phoneHook_text)) }, maxLines = 3)
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            for (each in listOf(2f, 3f, 4f)) ChoiceChip(stringResource(R.string.phoneHook_seconds, each.toInt()), seconds == each, onClick = { seconds = each })
        }
    }
}

@Composable
fun EmojiPanel(boost: BoostViewModel, onClose: () -> Unit) {
    val ui by boost.ui.collectAsStateWithLifecycle()
    val (model, language) = wordModel()
    var off by remember { mutableStateOf(setOf<Double>()) }
    var top by remember { mutableStateOf(true) }
    val picks = ui.emojis.orEmpty()
    val chosen = picks.filter { it.first.start !in off }
    val working = ui.working
    ToolPanel(
        stringResource(R.string.phoneEmoji_title), onClose = onClose,
        actions = {
            if (working == null && chosen.isNotEmpty()) {
                AccentButton(
                    stringResource(R.string.phoneEmoji_put, chosen.size), onClick = { boost.putEmojis(chosen, 1.2, top) },
                    modifier = Modifier.padding(end = Spacing.sm), height = androidx.compose.ui.unit.Dp(34f),
                )
            }
        },
    ) {
        if (working != null) return@ToolPanel WorkingRow(working, boost::cancel)
        Said(ui)
        PanelLabel(stringResource(R.string.phoneEmoji_explain))
        GhostButton(
            stringResource(R.string.phoneEmoji_listen), onClick = { off = emptySet(); if (model != null) boost.listenEmojis(model, language) },
            modifier = Modifier.fillMaxWidth(), enabled = model != null,
        )
        if (model == null) PanelLabel(stringResource(R.string.phoneClean_needsModel))
        if (picks.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                ChoiceChip(stringResource(R.string.phoneEmoji_top), top, onClick = { top = true })
                ChoiceChip(stringResource(R.string.phoneEmoji_middle), !top, onClick = { top = false })
            }
            PanelLabel(stringResource(R.string.phoneEmoji_toggle))
        }
        for ((word, emoji) in picks) {
            val on = word.start !in off
            Row(
                Modifier.fillMaxWidth().clickable { off = if (on) off + word.start else off - word.start }.padding(vertical = Spacing.xs),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                Text(emoji, style = ConcatType.label, color = if (on) ConcatColors.fg else ConcatColors.fgDim)
                Text(
                    "%d:%02d · %s".format(word.start.toInt() / 60, word.start.toInt() % 60, word.text.trim()),
                    style = ConcatType.label, color = if (on) ConcatColors.fg else ConcatColors.fgDim,
                    textDecoration = if (on) null else androidx.compose.ui.text.style.TextDecoration.LineThrough,
                )
            }
        }
    }
}

@Composable
fun BarPanel(boost: BoostViewModel, onClose: () -> Unit) {
    val ui by boost.ui.collectAsStateWithLifecycle()
    var colour by remember { mutableStateOf(BAR_COLOURS[0]) }
    var top by remember { mutableStateOf(false) }
    val names = listOf(R.string.phoneBar_cyan, R.string.phoneBar_red, R.string.phoneBar_yellow, R.string.phoneBar_white)
    val working = ui.working
    ToolPanel(
        stringResource(R.string.phoneBar_title), onClose = onClose,
        actions = {
            if (working == null) {
                AccentButton(stringResource(R.string.phoneBar_put), onClick = { boost.putBar(colour, top) }, modifier = Modifier.padding(end = Spacing.sm), height = androidx.compose.ui.unit.Dp(34f))
            }
        },
    ) {
        if (working != null) return@ToolPanel WorkingRow(working)
        Said(ui)
        PanelLabel(stringResource(R.string.phoneBar_explain))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            BAR_COLOURS.forEachIndexed { index, each -> ChoiceChip(stringResource(names[index]), colour == each, onClick = { colour = each }) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            ChoiceChip(stringResource(R.string.phoneBar_bottom), !top, onClick = { top = false })
            ChoiceChip(stringResource(R.string.phoneBar_top), top, onClick = { top = true })
        }
        GhostButton(stringResource(R.string.phoneBar_remove), onClick = boost::removeBar, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
fun BeatsPanel(boost: BoostViewModel, onClose: () -> Unit) {
    val ui by boost.ui.collectAsStateWithLifecycle()
    var every by remember { mutableIntStateOf(2) }
    val working = ui.working
    ToolPanel(
        stringResource(R.string.phoneBeats_title), onClose = onClose,
        actions = {
            if (working == null) {
                AccentButton(stringResource(R.string.phoneBeats_do), onClick = { boost.toBeat(every) }, modifier = Modifier.padding(end = Spacing.sm), height = androidx.compose.ui.unit.Dp(34f))
            }
        },
    ) {
        if (working != null) return@ToolPanel WorkingRow(working, boost::cancel)
        Said(ui)
        PanelLabel(stringResource(R.string.phoneBeats_explain))
        PanelLabel(stringResource(R.string.phoneBeats_every))
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            for (each in listOf(1, 2, 4)) ChoiceChip(if (each == 1) stringResource(R.string.phoneBeats_one) else stringResource(R.string.phoneBeats_beats, each), every == each, onClick = { every = each })
        }
    }
}

@Composable
fun CensorPanel(boost: BoostViewModel, onClose: () -> Unit) {
    val ui by boost.ui.collectAsStateWithLifecycle()
    val (model, language) = wordModel()
    var written by remember { mutableStateOf("") }
    var common by remember { mutableStateOf(true) }
    var beep by remember { mutableStateOf(true) }
    val working = ui.working
    ToolPanel(
        stringResource(R.string.phoneCensor_title), onClose = onClose,
        actions = {
            if (working == null) {
                AccentButton(
                    stringResource(R.string.phoneCensor_do), onClick = { if (model != null) boost.censor(written, common, beep, model, language) },
                    modifier = Modifier.padding(end = Spacing.sm), enabled = model != null && (common || written.isNotBlank()), height = androidx.compose.ui.unit.Dp(34f),
                )
            }
        },
    ) {
        if (working != null) return@ToolPanel WorkingRow(working, boost::cancel)
        Said(ui)
        PanelLabel(stringResource(R.string.phoneCensor_explain))
        if (model == null) PanelLabel(stringResource(R.string.phoneClean_needsModel))
        OutlinedTextField(written, { written = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.phoneCensor_words)) }, maxLines = 2)
        SwitchRow(stringResource(R.string.phoneCensor_common), common, { common = it })
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            ChoiceChip(stringResource(R.string.phoneCensor_beep), beep, onClick = { beep = true })
            ChoiceChip(stringResource(R.string.phoneCensor_silence), !beep, onClick = { beep = false })
        }
    }
}
