// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui.projects

import android.app.Application
import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.concat.editor.R
import app.concat.editor.api.CaptionSegment
import app.concat.editor.api.Commands
import app.concat.editor.api.OwnVoice
import app.concat.editor.concat
import app.concat.editor.ui.components.AccentButton
import app.concat.editor.ui.components.ChoiceChip
import app.concat.editor.ui.components.GhostButton
import app.concat.editor.ui.editor.OWN_VOICE_MODEL
import app.concat.editor.ui.editor.Waiter
import app.concat.editor.ui.editor.Wanted
import app.concat.editor.ui.editor.WantedList
import app.concat.editor.ui.theme.ConcatColors
import app.concat.editor.ui.theme.ConcatType
import app.concat.editor.ui.theme.Spacing
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** The phone's own voice: its model, and its number. */
private const val PHONE_MODEL = "system-voice"
private const val PHONE_VOICE = 3000

/** The breath between two lines, and between two paragraphs, in seconds. */
private const val BREATH = 0.2
private const val REST = 0.6

/** The longest line read at once: past it a reading loses its pace, and a picture stays too long. */
private const val LONGEST_LINE = 180
/** Lines a person could not mean to make by hand, and a phone would read for hours. */
private const val MOST_LINES = 400

/** A word and when it is said. */
data class TimedWord(val start: Double, val end: Double, val text: String)

/** One line of a script, and whether a paragraph ends with it. */
data class Line(val text: String, val ends: Boolean)

/**
 * A script in lines to read one by one: its sentences, the very short ones
 * with the next, the very long ones cut at a comma or, failing that, a space.
 */
fun linesOf(script: String): List<Line> {
    val out = ArrayList<Line>()
    for (paragraph in script.split(Regex("\\n\\s*\\n|\\n")).map { it.trim().replace(Regex("\\s+"), " ") }.filter { it.any(Char::isLetterOrDigit) }) {
        val pieces = ArrayList<String>()
        for (sentence in paragraph.split(Regex("(?<=[.!?…])\\s+(?=\\S)"))) {
            var rest = sentence
            while (rest.length > LONGEST_LINE) {
                val room = rest.take(LONGEST_LINE)
                val at = room.lastIndexOfAny(charArrayOf(',', ';', ':')).takeIf { it > LONGEST_LINE / 3 } ?: (room.lastIndexOf(' ') - 1).takeIf { it > 0 } ?: (LONGEST_LINE - 1)
                pieces += rest.take(at + 1).trim()
                rest = rest.drop(at + 1).trim()
            }
            if (rest.isNotEmpty()) pieces += rest
        }
        val joined = ArrayList<String>()
        for (piece in pieces) {
            val last = joined.lastOrNull()
            if (last != null && last.length < 24 && last.length + piece.length < LONGEST_LINE) joined[joined.lastIndex] = "$last $piece" else joined += piece
        }
        joined.forEachIndexed { index, text -> out += Line(text, index == joined.lastIndex) }
    }
    return out
}

/**
 * [text], read from [start] to [end], with each word's time by how long it
 * is to say: its letters, and the pause a comma or a full stop makes.
 */
fun wordsOf(text: String, start: Double, end: Double): List<TimedWord> {
    val words = text.split(' ').filter { it.isNotBlank() }
    val weights = words.map { word ->
        word.count(Char::isLetterOrDigit).coerceAtLeast(1) + 1.5 + if (word.last() in ",;:") 2.5 else if (word.last() in ".!?…") 4.0 else 0.0
    }
    val total = weights.sum()
    var at = start
    return words.mapIndexed { index, word ->
        val from = at
        at += (end - start) * weights[index] / total
        TimedWord(from, if (index == words.lastIndex) end else at, word)
    }
}

data class ScriptUi(
    val voices: List<OwnVoice> = emptyList(),
    /** The model that reads in one's own voice is here. */
    val ownReads: Boolean = false,
    /** Lines read, and how many there are, while it is being made. */
    val reading: Pair<Int, Int>? = null,
    val error: String? = null,
)

/** A video begun from its words: read aloud, with captions, and the pictures it wants written down. */
class ScriptViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application.concat
    private val api = app.api
    private val _ui = MutableStateFlow(ScriptUi())
    val ui: StateFlow<ScriptUi> = _ui
    private val readings = Waiter(api, "speech", viewModelScope)
    private var making: Job? = null

    private fun t(@StringRes id: Int, vararg args: Any): String = getApplication<Application>().getString(id, *args)

    fun load() {
        viewModelScope.launch {
            runCatching {
                val voices = api.ownVoices()
                val ready = api.models().speech.any { it.id == OWN_VOICE_MODEL && it.downloaded }
                _ui.update { it.copy(voices = voices, ownReads = ready) }
            }
        }
    }

    fun make(name: String, script: String, aspect: Aspect, voice: OwnVoice?, onOpen: (String) -> Unit) {
        val lines = linesOf(script)
        if (_ui.value.reading != null) return
        if (lines.isEmpty() || lines.size > MOST_LINES) return _ui.update { it.copy(error = t(R.string.phoneScript_tooLong, MOST_LINES)) }
        _ui.update { it.copy(reading = 0 to lines.size, error = null) }
        making = viewModelScope.launch {
            var path: String? = null
            try {
                val made = api.createProject(app.projectsDir.absolutePath, name, aspect.width, aspect.height, 30)
                path = made
                write(made, lines, voice)
                api.save(made)
                _ui.update { it.copy(reading = null) }
                onOpen(made)
            } catch (error: Exception) {
                // Nothing half made is left in the list.
                withContext(NonCancellable) {
                    readings.job?.let { job -> runCatching { api.speechCancel(job) } }
                    path?.let { folder ->
                        runCatching { api.close(folder, save = false) }
                        withContext(Dispatchers.IO) { File(folder).deleteRecursively() }
                    }
                }
                if (error is CancellationException) throw error
                Log.w(TAG, "script failed", error)
                _ui.update { it.copy(error = error.message?.ifBlank { null } ?: t(R.string.phoneJobs_didNotWork)) }
            } finally {
                _ui.update { it.copy(reading = null) }
            }
        }
    }

    private suspend fun write(path: String, lines: List<Line>, voice: OwnVoice?) {
        val lane = api.get(path).tracks.firstOrNull()?.id ?: api.apply(path, Commands.addTrack(bottom = true)).createdId ?: error("no lane")
        var at = 0.0
        var first: String? = null
        val segments = ArrayList<CaptionSegment>()
        val pictures = ArrayList<Wanted>()
        for ((index, line) in lines.withIndex()) {
            val event = readings.run {
                if (voice != null) api.speechSpeak(path, line.text, OWN_VOICE_MODEL, 0, 1.0, saved = voice.id)
                else api.speechSpeak(path, line.text, PHONE_MODEL, PHONE_VOICE, 1.0)
            }
            val after = api.import(path, event.getString("file"))
            val media = after.createdId ?: error("the reading did not import")
            val added = api.apply(path, Commands.addClip(media, lane, at, ripple = false))
            val clip = added.clip(added.createdId) ?: error("the reading was not placed")
            if (first == null) first = clip.id
            segments += CaptionSegment(
                clip.start, clip.end, line.text,
                JSONArray().apply { wordsOf(line.text, clip.start, clip.end).forEach { put(JSONObject().put("start", it.start).put("end", it.end).put("text", it.text)) } },
            )
            pictures += Wanted(clip.start, (clip.duration + BREATH).coerceIn(0.5, 30.0), line.text.take(160))
            at = clip.end + if (line.ends) REST else BREATH
            _ui.update { it.copy(reading = index + 1 to lines.size) }
        }
        // Every caption at once, so they share a lane and a look.
        first?.let { api.captionsPlace(path, it, segments, "bottom", "medium", "concat.highlight", null) }
        withContext(Dispatchers.IO) { WantedList(path).write(pictures.take(40)) }
        Log.i(TAG, "script: ${lines.size} lines, ${"%.1f".format(at)} s")
    }

    fun cancel() {
        val job = readings.job
        making?.cancel()
        if (job != null) viewModelScope.launch { runCatching { api.speechCancel(job) } }
    }

    private companion object {
        const val TAG = "concat-editor"
    }
}

/** The words, the voice and the shape: a video to finish with pictures comes out. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScriptSheet(defaultName: String, onDismiss: () -> Unit, onOpen: (String) -> Unit, model: ScriptViewModel = viewModel()) {
    val ui by model.ui.collectAsStateWithLifecycle()
    var script by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf(defaultName) }
    var aspect by rememberSaveable { mutableStateOf(Aspect.Portrait) }
    var own by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { model.load() }
    val voice = ui.voices.firstOrNull { it.id == own && ui.ownReads }
    val reading = ui.reading
    ModalBottomSheet(
        // What is being read is not lost to a stray tap.
        onDismissRequest = { if (reading == null) onDismiss() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = ConcatColors.launchPanel,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = Spacing.lg).imePadding().navigationBarsPadding().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            Text(stringResource(R.string.phoneScript_title), style = ConcatType.title, color = ConcatColors.fg)
            ui.error?.let { Text(it, style = ConcatType.label, color = ConcatColors.warn) }
            if (reading != null) {
                val (done, all) = reading
                Text(stringResource(R.string.phoneScript_reading, (done + 1).coerceAtMost(all), all), style = ConcatType.body, color = ConcatColors.fg)
                LinearProgressIndicator({ done.toFloat() / all }, Modifier.fillMaxWidth(), color = ConcatColors.accent, trackColor = ConcatColors.raised)
                GhostButton(stringResource(R.string.common_cancel), model::cancel, Modifier.fillMaxWidth().padding(bottom = Spacing.lg))
                return@Column
            }
            Text(stringResource(R.string.phoneScript_explain), style = ConcatType.label, color = ConcatColors.fgMuted)
            OutlinedTextField(
                script, { script = it }, Modifier.fillMaxWidth(), minLines = 5, maxLines = 12,
                placeholder = { Text(stringResource(R.string.phoneScript_hint)) },
            )
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.common_name)) })
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                for (option in Aspect.entries) ChoiceChip(option.label, selected = aspect == option, onClick = { aspect = option })
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                ChoiceChip(stringResource(R.string.phoneSpeech_phoneDefault), selected = voice == null, onClick = { own = null })
                for (one in ui.voices) ChoiceChip(one.name, selected = voice == one, onClick = { own = one.id }, enabled = ui.ownReads)
            }
            if (ui.voices.isEmpty() || !ui.ownReads) Text(stringResource(R.string.phoneScript_ownVoice), style = ConcatType.caption, color = ConcatColors.fgMuted)
            AccentButton(
                stringResource(R.string.start_create), { model.make(name.trim().ifEmpty { defaultName }, script, aspect, voice, onOpen) },
                Modifier.fillMaxWidth().padding(bottom = Spacing.lg), enabled = script.any(Char::isLetterOrDigit), height = 48.dp,
            )
        }
    }
}
