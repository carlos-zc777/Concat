// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

package app.concat.editor.ui.editor

import android.app.Application
import android.graphics.BitmapFactory
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.concat.editor.R
import app.concat.editor.api.CaptionSegment
import app.concat.editor.api.CaptionStyleCard
import app.concat.editor.api.Clip
import app.concat.editor.api.JobTracker
import app.concat.editor.api.errorMessage
import app.concat.editor.api.wasCancelled
import app.concat.editor.concat
import app.concat.editor.ui.Palette
import app.concat.editor.ui.components.PanelLabel
import app.concat.editor.ui.components.ToolPanel
import app.concat.editor.ui.theme.ConcatColors
import app.concat.editor.ui.timecode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** The languages offered; null is "find it by ear". */
val CAPTION_LANGUAGES: List<Pair<String?, Int>> = listOf(
    null to R.string.common_auto, "en" to R.string.phoneCaptions_english, "es" to R.string.speech_spanish, "fr" to R.string.speech_french,
    "de" to R.string.phoneCaptions_german, "pt" to R.string.speech_portuguese, "it" to R.string.speech_italian, "nl" to R.string.phoneCaptions_dutch,
    "ar" to R.string.phoneCaptions_arabic, "hi" to R.string.speech_hindi, "ur" to R.string.phoneCaptions_urdu, "tr" to R.string.phoneCaptions_turkish,
    "ru" to R.string.phoneCaptions_russian, "ja" to R.string.speech_japanese, "ko" to R.string.phoneCaptions_korean, "zh" to R.string.speech_chinese,
)

enum class CaptionsStep { Setup, Hearing, Review }

/** The built-in caption styles' names here, by the key the engine gives; a hub-made style brings its own. */
private val CAPTION_STYLE_NAMES: Map<String, Int> = mapOf(
    "captionStyle.classic" to R.string.captionStyle_classic, "captionStyle.highlight" to R.string.captionStyle_highlight,
    "captionStyle.box" to R.string.captionStyle_box, "captionStyle.pop" to R.string.captionStyle_pop,
    "captionStyle.subtle" to R.string.captionStyle_subtle, "captionStyle.karaoke" to R.string.captionStyle_karaoke,
    "captionStyle.flash" to R.string.captionStyle_flash,
)

/** [segment] with its strongest words marked as keywords ([keywordsOf]), where its words are timed. */
internal fun withKeywords(segment: CaptionSegment): CaptionSegment {
    val words = segment.words ?: return segment
    val list = (0 until words.length()).mapNotNull { words.optJSONObject(it) }
    val picked = keywordsOf(list.map { it.optString("text") })
    if (picked.isEmpty()) return segment
    val marked = JSONArray()
    list.forEachIndexed { index, word -> marked.put(JSONObject(word.toString()).apply { if (index in picked) put("keyword", true) }) }
    return segment.copy(words = marked)
}

/** Words on screen: the style's own layout, or one of three laid over it, as `captions.place`'s `layout`. */
val CAPTION_LAYOUTS: List<Pair<String, Int>> = listOf(
    "style" to R.string.captions_asTheStyle, "short" to R.string.captions_splitShort,
    "twoLines" to R.string.captions_splitTwoLines, "oneWord" to R.string.captions_splitOneWord,
)

/** The layout a words-on-screen choice lays over the style's; null keeps the style's. */
fun captionLayout(choice: String): JSONObject? = when (choice) {
    "short" -> JSONObject().put("charsPerLine", 32).put("linesPerScreen", 1).put("wordsPerLine", 0)
    "twoLines" -> JSONObject().put("charsPerLine", 42).put("linesPerScreen", 2).put("wordsPerLine", 0)
    "oneWord" -> JSONObject().put("charsPerLine", 32).put("linesPerScreen", 1).put("wordsPerLine", 1)
    else -> null
}

data class CaptionsUi(
    val step: CaptionsStep = CaptionsStep.Setup,
    val clipId: String? = null,
    val model: String? = null,
    val language: String? = null,
    val layout: String = "style",
    val style: String = "concat.classic",
    val styles: List<CaptionStyleCard> = emptyList(),
    val stage: String = "",
    val fraction: Float = 0f,
    val segments: List<CaptionSegment> = emptyList(),
    val error: String? = null,
    /** The clip the segments' times run from, when it is not [clipId]: the first of a lane heard whole. */
    val heardIn: String? = null,
    /** Where [heardIn] starts on the timeline and how fast it plays, to show each line's time. */
    val origin: Double = 0.0,
    val speed: Double = 1.0,
    /** The strongest word of each line drawn in the style's keyword colour. */
    val keywords: Boolean = true,
    /** Names and terms of this video the model should lean to, separated by commas. */
    val words: String = "",
    /** Written in English instead of the language spoken. */
    val english: Boolean = false,
)

/**
 * Captions for one project: `captions.transcribe` as a job, its words
 * held for correcting, then `captions.place` through the editor, one undo
 * step. The job outlives the sheet: close it while hearing and open it
 * again to find it still going.
 */
class CaptionsViewModel(application: Application, private val path: String) : AndroidViewModel(application) {
    private val api = application.concat.api
    private val _ui = MutableStateFlow(CaptionsUi())
    val ui: StateFlow<CaptionsUi> = _ui
    private val tracker = JobTracker("captions", ::handle)

    /** A lane cut into pieces is heard whole, as Muletillas hears it. */
    private val hearing = Waiter(api, "fillers", viewModelScope)
    private var laneJob: kotlinx.coroutines.Job? = null

    /** Each project's own words, kept for the next time its captions are made. */
    private val wordsKept = application.getSharedPreferences("app.corte.words", android.content.Context.MODE_PRIVATE)

    init {
        _ui.update { it.copy(words = wordsKept.getString(path, "").orEmpty()) }
        viewModelScope.launch { api.rawEvents.collect { tracker.offer(it) } }
        viewModelScope.launch {
            val language = getApplication<Application>().resources.configuration.locales[0].toLanguageTag()
            val styles = runCatching { api.captionStyles(language) }.getOrDefault(emptyList())
            _ui.update { it.copy(styles = styles) }
        }
    }

    private fun handle(event: JSONObject) {
        when (event.optString("event")) {
            "captions.progress" -> _ui.update { it.copy(stage = event.optString("stage"), fraction = event.optDouble("fraction", 0.0).toFloat()) }
            "captions.done" -> {
                tracker.stop()
                val segments = CaptionSegment.list(event.optJSONArray("segments"))
                _ui.update {
                    it.copy(
                        step = if (segments.isEmpty()) CaptionsStep.Setup else CaptionsStep.Review,
                        segments = segments,
                        error = if (segments.isEmpty()) t(R.string.phoneCaptions_nothingSaid) else null,
                        heardIn = null, origin = clipStart(it.clipId), speed = clipSpeed(it.clipId),
                    )
                }
            }
            "captions.failed" -> {
                tracker.stop()
                _ui.update { it.copy(step = CaptionsStep.Setup, error = if (event.wasCancelled()) null else event.errorMessage(t(R.string.phoneJobs_didNotWork))) }
            }
        }
    }

    private fun t(@StringRes id: Int): String = getApplication<Application>().getString(id)

    fun chooseClip(id: String) = _ui.update { if (it.step == CaptionsStep.Setup) it.copy(clipId = id) else it }
    fun chooseModel(id: String) = _ui.update { it.copy(model = id) }
    fun chooseLanguage(code: String?) = _ui.update { it.copy(language = code) }
    fun chooseLayout(value: String) = _ui.update { it.copy(layout = value) }
    fun chooseStyle(value: String) = _ui.update { it.copy(style = value) }
    fun chooseEnglish(on: Boolean) = _ui.update { it.copy(english = on) }
    fun chooseKeywords(on: Boolean) = _ui.update { it.copy(keywords = on) }
    fun writeWords(value: String) {
        val kept = value.take(400)
        _ui.update { it.copy(words = kept) }
        wordsKept.edit().putString(path, kept).apply()
    }
    fun dismissError() = _ui.update { it.copy(error = null) }

    /** The clips of the project last seen, to find a clip's lane and where it is. */
    private var clips: List<app.concat.editor.api.Clip> = emptyList()
    private fun clipStart(id: String?) = clips.firstOrNull { it.id == id }?.start ?: 0.0
    private fun clipSpeed(id: String?) = clips.firstOrNull { it.id == id }?.speed ?: 1.0

    /**
     * Hears the chosen clip's lane. One piece: that clip, in any language,
     * as always. Several (a video cleaned of pauses or fillers): every piece
     * one after another as one sound, so the captions run from beginning to
     * end and each line is heard with the words around it.
     */
    fun transcribe(view: app.concat.editor.api.ProjectView?) {
        val now = _ui.value
        val clip = now.clipId ?: return
        val model = now.model ?: return
        val english = now.english && canTranslate(model)
        clips = view?.clips.orEmpty()
        val lane = laneOf(clips.firstOrNull { it.id == clip }, clips).let { found -> Lane(found.clips.filter { !it.muted }) }
        val phone = getApplication<Application>().resources.configuration.locales[0].language
        val language = (now.language ?: phone).takeIf { it == "es" || it == "en" }
        // The lane's way shows the model the words before every half minute; the other, only at the start.
        if (lane.clips.isNotEmpty() && (lane.clips.size > 1 || now.words.isNotBlank()) && language != null) return transcribeLane(lane, model, language, now.words, english)
        _ui.update { it.copy(step = CaptionsStep.Hearing, stage = "starting", fraction = 0f, error = null) }
        tracker.expect()
        viewModelScope.launch {
            try {
                tracker.start(api.captionsTranscribe(path, clip, model, now.language, now.words, english))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                tracker.stop()
                _ui.update { it.copy(step = CaptionsStep.Setup, error = error.message ?: t(R.string.phoneCaptions_didNotStart)) }
            }
        }
    }

    private fun transcribeLane(lane: Lane, model: String, language: String, words: String, english: Boolean) {
        val first = lane.clips.first()
        _ui.update { it.copy(step = CaptionsStep.Hearing, stage = "starting", fraction = 0f, error = null) }
        laneJob = viewModelScope.launch {
            try {
                val event = hearing.run({ event -> _ui.update { it.copy(stage = "transcribing", fraction = event.optDouble("fraction", 0.0).toFloat()) } }) {
                    api.fillersFind(path, first.id, model, language, lane.clips.drop(1).map { it.id }, words, english)
                }
                val (_, said) = heardOf(event)
                val heard = said.map { HeardWord(lane.timeline(it.start), lane.timeline(it.end), it.text, it.filler) }
                fun into(at: Double) = intoClip(at, first.start, first.speed)
                val segments = laneLines(heard).map { line ->
                    val words = org.json.JSONArray()
                    line.words.forEach { words.put(org.json.JSONObject().put("start", into(it.start)).put("end", into(it.end)).put("text", it.text.trim())) }
                    CaptionSegment(into(line.start), into(line.end), line.text, words)
                }
                Log.i("concat-editor", "captions: ${segments.size} lines over ${lane.clips.size} pieces")
                _ui.update {
                    it.copy(
                        step = if (segments.isEmpty()) CaptionsStep.Setup else CaptionsStep.Review,
                        segments = segments,
                        error = if (segments.isEmpty()) t(R.string.phoneCaptions_nothingSaid) else null,
                        heardIn = first.id, origin = first.start, speed = first.speed,
                    )
                }
            } catch (error: CancellationException) {
                _ui.update { it.copy(step = CaptionsStep.Setup) }
                throw error
            } catch (error: Exception) {
                _ui.update { it.copy(step = CaptionsStep.Setup, error = error.message ?: t(R.string.phoneJobs_didNotWork)) }
            }
        }
    }

    fun cancel() {
        hearing.job?.let { job ->
            laneJob?.cancel()
            viewModelScope.launch { runCatching { api.captionsCancel(job) } }
            _ui.update { it.copy(step = CaptionsStep.Setup) }
            return
        }
        if (laneJob?.isActive == true) {
            laneJob?.cancel()
            return
        }
        val job = tracker.job
        if (job == null) {
            tracker.stop()
            _ui.update { it.copy(step = CaptionsStep.Setup) }
            return
        }
        viewModelScope.launch {
            try {
                api.captionsCancel(job)
            } catch (error: Exception) {
                tracker.stop()
                _ui.update { it.copy(step = CaptionsStep.Setup) }
            }
        }
    }

    fun editSegment(index: Int, text: String) = _ui.update { ui ->
        ui.copy(segments = ui.segments.mapIndexed { i, segment -> if (i == index) segment.copy(text = text) else segment })
    }

    fun discard() = _ui.update { it.copy(step = CaptionsStep.Setup, segments = emptyList(), heardIn = null) }

    /** The words, as corrected, over their clip as titles. */
    fun place(editor: EditorViewModel, done: () -> Unit) {
        val now = _ui.value
        val clip = now.heardIn ?: now.clipId ?: return
        val segments = now.segments.filter { it.text.isNotBlank() }.map { if (now.keywords) withKeywords(it) else it }
        if (segments.isEmpty()) return
        editor.edit(t(R.string.captions_captions)) { api.captionsPlace(path, clip, segments, "bottom", "medium", now.style, captionLayout(now.layout)) }
        _ui.update { it.copy(step = CaptionsStep.Setup, segments = emptyList(), heardIn = null) }
        done()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CaptionsSheet(captions: CaptionsViewModel, editor: EditorViewModel, preferClip: String?, onDismiss: () -> Unit) {
    val ui by captions.ui.collectAsStateWithLifecycle()
    val editorUi by editor.ui.collectAsStateWithLifecycle()
    val store = editor.models
    val models by store.state.collectAsStateWithLifecycle()
    val view = editorUi.view
    val allSound: List<Clip> = view?.clips?.filter { it.kind.hasSound } ?: emptyList()
    // One choice a lane: the first piece stands for the lane, which is heard whole.
    val sound: List<Clip> = allSound.groupBy { it.trackId }.values.map { lane -> lane.minBy { it.start } }.sortedBy { it.start }
    val pieces: Map<String?, Int> = allSound.groupingBy { it.trackId }.eachCount()

    // A SubRip file, placed low on the frame at the middle size.
    val pickSubtitles = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            editor.importSubtitles(uri)
            onDismiss()
        }
    }
    val saveSubtitles = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-subrip")) { uri ->
        if (uri != null) editor.saveSubtitles(uri)
    }
    LaunchedEffect(Unit) { store.refresh() }
    LaunchedEffect(preferClip, sound.size) {
        // A piece picked in the timeline stands for its lane.
        fun lead(id: String?) = allSound.firstOrNull { it.id == id }?.let { picked -> sound.firstOrNull { it.trackId == picked.trackId } }?.id
        val wanted = lead(preferClip) ?: lead(ui.clipId)
        (wanted ?: sound.firstOrNull()?.id)?.let(captions::chooseClip)
    }
    val phoneLanguage = androidx.compose.ui.platform.LocalConfiguration.current.locales[0].language
    LaunchedEffect(models.info.transcribers) {
        if (ui.model == null || models.info.transcribers.none { it.id == ui.model && it.downloaded }) {
            bestTranscriber(models.info.transcribers, ui.language ?: phoneLanguage)?.let { captions.chooseModel(it.id) }
        }
    }

    ToolPanel(stringResource(R.string.mediaPane_autoCaptions), onClose = onDismiss, scroll = false, padding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).imePadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ui.error?.let { Text(it, color = ConcatColors.warn, fontSize = 12.sp) }
            when (ui.step) {
                CaptionsStep.Setup -> Column(
                    Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (sound.isEmpty()) {
                        SectionLabel(stringResource(R.string.phoneCaptions_noSound))
                    } else {
                        SectionLabel(stringResource(R.string.phoneCaptions_clip))
                        ChoiceChips(sound.map { it.id }, ui.clipId ?: "", { id ->
                            val clip = sound.first { it.id == id }
                            val name = stringResource(R.string.phoneCaptions_clipAt, clip.name.ifBlank { clip.kind.name }.take(18), timecode(clip.start, view?.fps ?: 30.0))
                            val count = pieces[clip.trackId] ?: 1
                            if (count > 1) stringResource(R.string.phoneCaptions_pieces, name, count) else name
                        }, captions::chooseClip)
                        if (sound.any { (pieces[it.trackId] ?: 1) > 1 }) PanelLabel(stringResource(R.string.phoneCaptions_wholeLane))
                    }
                    SectionLabel(stringResource(R.string.phoneCaptions_speechModel))
                    ModelPicker(models.info.transcribers, ui.model, models.downloads, { captions.chooseModel(it.id) }, store::download)
                    val englishOnly = models.info.transcribers.firstOrNull { it.id == ui.model }?.englishOnly == true
                    if (!englishOnly) {
                        SectionLabel(stringResource(R.string.common_language))
                        ChoiceChips(CAPTION_LANGUAGES, CAPTION_LANGUAGES.first { it.first == ui.language }, { stringResource(it.second) }) {
                            captions.chooseLanguage(it.first)
                        }
                    }
                    if (!englishOnly && ui.language != "en") {
                        val able = ui.model?.let(::canTranslate) == true
                        SwitchRow(
                            stringResource(R.string.phoneCaptions_inEnglish), ui.english && able, captions::chooseEnglish, enabled = able,
                            note = stringResource(if (able) R.string.phoneCaptions_inEnglishNote else R.string.phoneCaptions_inEnglishNot),
                        )
                    }
                    OutlinedTextField(
                        value = ui.words,
                        onValueChange = captions::writeWords,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.phoneCaptions_words)) },
                        placeholder = { Text(stringResource(R.string.phoneCaptions_wordsHint)) },
                        supportingText = { Text(stringResource(R.string.phoneCaptions_wordsNote)) },
                        maxLines = 3,
                    )
                    SectionLabel(stringResource(R.string.textPanel_style))
                    CaptionStyleCards(ui.styles, ui.style, captions::chooseStyle)
                    SwitchRow(stringResource(R.string.phoneCaptions_keywords), ui.keywords, captions::chooseKeywords, note = stringResource(R.string.phoneCaptions_keywordsNote))
                    SectionLabel(stringResource(R.string.captions_wordsOnScreen))
                    ChoiceChips(CAPTION_LAYOUTS, CAPTION_LAYOUTS.first { it.first == ui.layout }, { stringResource(it.second) }) { captions.chooseLayout(it.first) }
                    Button(
                        onClick = { captions.transcribe(view) },
                        enabled = ui.clipId != null && models.info.transcribers.any { it.id == ui.model && it.downloaded },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.phoneCaptions_transcribe)) }
                    OutlinedButton(
                        onClick = { pickSubtitles.launch(arrayOf("application/x-subrip", "text/*", "application/octet-stream")) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.captions_importSrt)) }
                    if (view != null && view.tracks.any { it.captions != null }) {
                        OutlinedButton(
                            onClick = { saveSubtitles.launch(view.name.ifBlank { "Corte" }.replace(Regex("[/\\\\:*?\"<>|]"), "-") + ".srt") },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(stringResource(R.string.phoneCaptions_saveSrt)) }
                    }
                }
                CaptionsStep.Hearing -> {
                    JobProgress(ui.stage, ui.fraction)
                    SectionLabel(stringResource(R.string.phoneCaptions_carriesOn))
                    OutlinedButton(onClick = captions::cancel, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.common_cancel)) }
                }
                CaptionsStep.Review -> {
                    SectionLabel(if (ui.segments.size == 1) stringResource(R.string.phoneCaptions_oneLineHeard) else stringResource(R.string.phoneCaptions_linesHeard, ui.segments.size))
                    // Weighted: the list takes the room the panel has left, so Place
                    // and Discard below it are always on screen (#949).
                    LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 380.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        itemsIndexed(ui.segments) { index, segment ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    timecode(ui.origin + segment.start / ui.speed.coerceAtLeast(1e-6), view?.fps ?: 30.0),
                                    color = Palette.muted,
                                    fontSize = 11.sp,
                                    modifier = Modifier.padding(end = 8.dp),
                                )
                                OutlinedTextField(
                                    value = segment.text,
                                    onValueChange = { captions.editSegment(index, it) },
                                    modifier = Modifier.weight(1f),
                                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                                    maxLines = 3,
                                )
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = captions::discard, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.phoneCaptions_discard)) }
                        Button(
                            onClick = { captions.place(editor, onDismiss) },
                            enabled = ui.segments.any { it.text.isNotBlank() },
                            modifier = Modifier.weight(1f),
                        ) { Text(stringResource(R.string.phoneCaptions_place)) }
                    }
                }
            }
            Spacer(Modifier.navigationBarsPadding().padding(bottom = 8.dp))
        }
    }
}

/**
 * The caption styles as cards: each the engine's own picture of the style,
 * so what is picked here is what the video shows.
 */
@Composable
private fun CaptionStyleCards(styles: List<CaptionStyleCard>, picked: String, onPick: (String) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (style in styles) {
            val chosen = style.id == picked
            Column(
                Modifier.width(128.dp).clip(RoundedCornerShape(10.dp)).clickable { onPick(style.id) },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val frame = Modifier.width(128.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp))
                    .border(if (chosen) 2.dp else 1.dp, if (chosen) ConcatColors.accent else ConcatColors.line, RoundedCornerShape(10.dp))
                CaptionCardPicture(style, playing = chosen, modifier = frame)
                Text(
                    style.nameKey?.let(CAPTION_STYLE_NAMES::get)?.let { stringResource(it) } ?: style.name,
                    color = if (chosen) ConcatColors.fg else ConcatColors.fgMuted,
                    fontSize = 12.sp,
                    maxLines = 1,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

/**
 * A caption style's card: the engine's still of it, and while [playing] its
 * line said word by word, each word coming in as the style brings it - the
 * same curves the engine moves a caption's words by, so the card moves as
 * the captions will.
 */
@Composable
private fun CaptionCardPicture(style: CaptionStyleCard, playing: Boolean, modifier: Modifier) {
    val still = remember(style.preview) { style.preview?.let { BitmapFactory.decodeFile(it)?.asImageBitmap() } }
    val frames = remember(style.frames) {
        style.frames.map { frame ->
            Triple(
                BitmapFactory.decodeFile(frame.base)?.asImageBitmap(),
                frame.word?.let { BitmapFactory.decodeFile(it)?.asImageBitmap() },
                frame.focus,
            )
        }
    }
    var step by remember { mutableIntStateOf(0) }
    val progress = remember { Animatable(1f) }
    LaunchedEffect(playing, frames) {
        step = 0
        if (!playing || frames.isEmpty()) return@LaunchedEffect
        while (true) {
            progress.snapTo(0f)
            launch {
                progress.animateTo(1f, tween((maxOf(style.motionSeconds, 0.22) * 1000).toInt(), easing = LinearEasing))
            }
            delay(520)
            step = (step + 1) % frames.size
        }
    }
    val now = frames.getOrNull(step)?.takeIf { playing }
    val base = now?.first ?: still
    Box(modifier.background(ConcatColors.launchRaised)) {
        if (base != null) {
            Image(base, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
        }
        val word = now?.second
        val focus = now?.third
        if (word != null && focus != null && focus.size == 4) {
            val p = progress.value
            val motion = style.motion
            fun easeOut(x: Float) = 1 - (1 - x) * (1 - x)
            fun easeIn(x: Float) = x * x
            fun ease(x: Float) = x * x * (3 - 2 * x)
            val grow = if (motion != "pop") 1f
                else if (p < 0.6f) 0.7f + 0.38f * easeOut(p / 0.6f)
                else 1.08f - 0.08f * ease((p - 0.6f) / 0.4f)
            val drop = when (motion) {
                "bounce" -> when {
                    p < 0.5f -> -0.45f * (1 - easeIn(p / 0.5f))
                    p < 0.75f -> -0.135f * easeOut((p - 0.5f) / 0.25f)
                    else -> -0.135f * (1 - easeIn((p - 0.75f) / 0.25f))
                }
                "rise" -> 0.35f * (1 - easeOut(p))
                else -> 0f
            }
            val shown = if (motion == "rise" || motion == "fade") easeOut(p) else 1f
            Image(
                word,
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    scaleX = grow
                    scaleY = grow
                    transformOrigin = TransformOrigin(focus[0] + focus[2] / 2, focus[1] + focus[3] / 2)
                    translationY = drop * focus[3] * size.height
                    alpha = shown
                },
            )
        }
    }
}
