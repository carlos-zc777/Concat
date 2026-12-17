// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

package app.concat.editor.ui.editor

import android.app.Application
import android.media.MediaPlayer
import java.util.Locale
import app.concat.editor.ui.components.AccentButton
import app.concat.editor.ui.components.GhostButton
import app.concat.editor.ui.components.ChoiceChip
import app.concat.editor.api.OwnVoice
import androidx.compose.foundation.horizontalScroll
import app.concat.editor.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.concat.editor.api.JobTracker
import app.concat.editor.api.errorMessage
import app.concat.editor.api.wasCancelled
import app.concat.editor.concat
import app.concat.editor.ui.Palette
import app.concat.editor.ui.components.ToolPanel
import app.concat.editor.ui.theme.ConcatColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject

data class SpeechUi(
    val text: String = "",
    val model: String? = null,
    val voice: Int? = null,
    /** A voice of the person's own, in place of [voice]. */
    val own: OwnVoice? = null,
    /** What the text is in, for a model of several languages; the app's when null. */
    val language: String? = null,
    val speed: Float = 1f,
    val running: Boolean = false,
    val stage: String = "",
    val fraction: Float = 0f,
    val error: String? = null,
    /** Reads of the text in the person's own voice, each a little different, for them to pick one. */
    val takes: List<String> = emptyList(),
    /** The take being listened to. */
    val playing: String? = null,
)

/**
 * Text read aloud: `speech.speak` as a job, then the file it wrote
 * imported and placed at the playhead as it was when Speak was pressed.
 */
class SpeechViewModel(application: Application, private val path: String) : AndroidViewModel(application) {
    private val api = application.concat.api
    private val _ui = MutableStateFlow(SpeechUi())
    val ui: StateFlow<SpeechUi> = _ui
    private val tracker = JobTracker("speech", ::handle)
    private var editor: EditorViewModel? = null
    private var at = 0.0
    private var finished: (() -> Unit)? = null
    /** The read under way is a take to listen to, not a clip for the timeline. */
    private var asTake = false
    private var player: MediaPlayer? = null

    init {
        viewModelScope.launch { api.rawEvents.collect { tracker.offer(it) } }
    }

    private fun handle(event: JSONObject) {
        when (event.optString("event")) {
            "speech.progress" -> _ui.update { it.copy(stage = event.optString("stage"), fraction = event.optDouble("fraction", 0.0).toFloat()) }
            "speech.done" -> {
                tracker.stop()
                if (asTake) {
                    val file = event.optString("file")
                    _ui.update { it.copy(running = false, takes = it.takes + file) }
                    play(file)
                    return
                }
                _ui.update { it.copy(running = false, text = "") }
                editor?.placeSound(event.optString("file"), at, getApplication<Application>().getString(R.string.phoneSpeech_readAloud))
                finished?.invoke()
                finished = null
            }
            "speech.failed" -> {
                tracker.stop()
                _ui.update { it.copy(running = false, error = if (event.wasCancelled()) null else event.errorMessage(getApplication<Application>().getString(R.string.phoneJobs_didNotWork))) }
            }
        }
    }

    // The takes are of one text in one voice: another drops them.
    fun setText(text: String) = _ui.update { if (it.text.trim() == text.trim()) it.copy(text = text) else dropTakes(it).copy(text = text) }
    fun chooseModel(id: String) = _ui.update { dropTakes(it, it.model != id).copy(model = id, own = it.own.takeIf { _ -> id == OWN_VOICE_MODEL }) }
    fun chooseVoice(id: Int) = _ui.update { dropTakes(it, it.voice != id || it.own != null).copy(voice = id, own = null) }
    fun chooseOwn(voice: OwnVoice?) = _ui.update { dropTakes(it, it.own != voice).let { ui -> if (voice == null) ui.copy(own = null) else ui.copy(own = voice, model = OWN_VOICE_MODEL) } }
    fun chooseLanguage(code: String) = _ui.update { dropTakes(it, it.language != code).copy(language = code) }

    private fun dropTakes(ui: SpeechUi, drop: Boolean = true): SpeechUi {
        if (!drop || ui.takes.isEmpty()) return ui
        release()
        return ui.copy(takes = emptyList(), playing = null)
    }

    /** The text read once more in the person's own voice, as a take to listen to beside the others. */
    fun read(editor: EditorViewModel) {
        if (_ui.value.takes.isEmpty()) at = editor.ui.value.position
        start(editor, take = true, done = null)
    }

    /** A take listened to, or stopped. */
    fun play(file: String) {
        val was = _ui.value.playing
        quiet()
        if (was == file) return
        runCatching {
            player = MediaPlayer().apply {
                setDataSource(file)
                setOnCompletionListener { quiet() }
                prepare()
                start()
            }
            _ui.update { it.copy(playing = file) }
        }.onFailure { quiet() }
    }

    private fun quiet() {
        release()
        _ui.update { it.copy(playing = null) }
    }

    private fun release() {
        player?.runCatching { stop() }
        player?.release()
        player = null
    }

    /** The take chosen, on the timeline where the playhead was at the first read. */
    fun use(file: String, editor: EditorViewModel, done: () -> Unit) {
        quiet()
        editor.placeSound(file, at, getApplication<Application>().getString(R.string.phoneSpeech_readAloud))
        _ui.update { it.copy(takes = emptyList(), text = "") }
        done()
    }

    override fun onCleared() {
        quiet()
    }
    fun setSpeed(speed: Float) = _ui.update { it.copy(speed = speed) }

    fun speak(editor: EditorViewModel, done: () -> Unit) {
        at = editor.ui.value.position
        start(editor, take = false, done = done)
    }

    private fun start(editor: EditorViewModel, take: Boolean, done: (() -> Unit)?) {
        val now = _ui.value
        val model = now.model ?: return
        val voice = now.voice ?: 0
        if (now.text.isBlank() || now.running) return
        this.editor = editor
        asTake = take
        quiet()
        finished = done
        _ui.update { it.copy(running = true, stage = "starting", fraction = 0f, error = null) }
        tracker.expect()
        viewModelScope.launch {
            try {
                tracker.start(api.speechSpeak(
                    path, now.text.trim(), model, voice, now.speed.toDouble(),
                    saved = now.own?.id?.takeIf { model == OWN_VOICE_MODEL }, language = now.language,
                ))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                tracker.stop()
                _ui.update { it.copy(running = false, error = error.message ?: getApplication<Application>().getString(R.string.phoneSpeech_didNotStart)) }
            }
        }
    }

    fun cancel() {
        val job = tracker.job ?: return
        finished = null
        viewModelScope.launch {
            try {
                api.speechCancel(job)
            } catch (error: Exception) {
                tracker.stop()
                _ui.update { it.copy(running = false) }
            }
        }
    }

    /** The sheet closed: what finishes still lands, the sheet just is not there to close. */
    fun detach() {
        finished = null
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpeechSheet(speech: SpeechViewModel, editor: EditorViewModel, own: List<OwnVoice>, onVoices: () -> Unit, onDismiss: () -> Unit) {
    val ui by speech.ui.collectAsStateWithLifecycle()
    val store = editor.models
    val models by store.state.collectAsStateWithLifecycle()
    val model = models.info.speech.firstOrNull { it.id == ui.model }
    val several = ui.model == OWN_VOICE_MODEL
    val languages = models.info.voices.filter { it.family == model?.family }.mapNotNull { it.language }.distinct()
    val language = ui.language ?: Locale.getDefault().language.takeIf { it in languages } ?: languages.firstOrNull()
    // The one read in a recording is the person's own, shown by its name.
    val voices = models.info.voices.filter { (model == null || it.family == model.family) && (!several || it.language == language && it.name != "pocket_clone") }

    LaunchedEffect(Unit) { store.refresh() }
    LaunchedEffect(models.info.speech) {
        if (ui.own == null && (ui.model == null || models.info.speech.none { it.id == ui.model && it.downloaded })) {
            models.info.speech.firstOrNull { it.downloaded }?.let { speech.chooseModel(it.id) }
        }
    }
    LaunchedEffect(ui.model, voices) {
        if (ui.own == null && voices.none { it.id == ui.voice }) voices.firstOrNull()?.let { speech.chooseVoice(it.id) }
    }
    // Deleted meanwhile.
    LaunchedEffect(own) { if (ui.own != null && own.isNotEmpty() && ui.own !in own) speech.chooseOwn(null) }
    LaunchedEffect(several, language) {
        if (several && language != null) speech.chooseLanguage(language)
    }
    val close = {
        speech.detach()
        onDismiss()
    }

    ToolPanel(
        stringResource(R.string.speech_textToSpeech), onClose = close, scroll = false, padding = androidx.compose.foundation.layout.PaddingValues(0.dp),
        actions = {
            val place = Modifier.padding(end = 8.dp)
            if (ui.running) GhostButton(stringResource(R.string.common_cancel), onClick = speech::cancel, modifier = place, height = 34.dp)
            else if (several) AccentButton(
                stringResource(if (ui.takes.isEmpty()) R.string.phoneVoices_read else R.string.phoneVoices_another), onClick = { speech.read(editor) }, modifier = place,
                enabled = ui.text.isNotBlank() && model?.downloaded == true, height = 34.dp,
            )
            else AccentButton(
                stringResource(R.string.phoneSounds_place), onClick = { speech.speak(editor, onDismiss) }, modifier = place,
                enabled = ui.text.isNotBlank() && model?.downloaded == true, height = 34.dp,
            )
        },
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).imePadding().heightIn(max = 620.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ui.error?.let { Text(it, color = ConcatColors.warn, fontSize = 12.sp) }
            if (ui.running) {
                JobProgress(
                    when (ui.stage) {
                        "fetching" -> stringResource(R.string.phoneVoices_fetching)
                        "reading" -> stringResource(R.string.phoneVoices_reading)
                        else -> stringResource(R.string.phoneVoices_loading)
                    },
                    ui.fraction,
                )
            }
            if (several && ui.takes.isNotEmpty()) {
                SectionLabel(stringResource(R.string.phoneVoices_takesNote))
                ui.takes.forEachIndexed { index, take ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.phoneVoices_take, index + 1), color = Palette.text, fontSize = 14.sp)
                        Spacer(Modifier.weight(1f))
                        GhostButton(
                            stringResource(if (ui.playing == take) R.string.phoneVoices_silence else R.string.phoneVoices_listen),
                            onClick = { speech.play(take) }, height = 34.dp,
                        )
                        AccentButton(stringResource(R.string.phoneVoices_use), onClick = { speech.use(take, editor, onDismiss) }, enabled = !ui.running, height = 34.dp)
                    }
                }
            }
            OutlinedTextField(
                value = ui.text,
                onValueChange = speech::setText,
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text(stringResource(R.string.phoneSpeech_hint)) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                minLines = 3,
                maxLines = 8,
                enabled = !ui.running,
            )
            SectionLabel(stringResource(R.string.phoneVoices_title))
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                for (voice in own) ChoiceChip(voice.name, selected = ui.own == voice && several, onClick = { speech.chooseOwn(voice) })
                ChoiceChip("+ " + stringResource(R.string.phoneVoices_make), selected = false, onClick = onVoices)
            }
            SectionLabel(stringResource(R.string.common_model))
            ModelPicker(models.info.speech, ui.model, models.downloads, { speech.chooseModel(it.id) }, store::download)
            if (several && languages.size > 1) {
                SectionLabel(stringResource(R.string.phoneVoices_language))
                ChoiceChips(languages, language.orEmpty(), { code -> Locale.forLanguageTag(code).let { it.getDisplayLanguage(it) }.replaceFirstChar { first -> first.uppercase() } }, speech::chooseLanguage)
                if (language != null && language != Locale.getDefault().language) SectionLabel(stringResource(R.string.phoneVoices_languageNote))
            }
            if (voices.isNotEmpty()) {
                SectionLabel(stringResource(R.string.speech_voice))
                ChoiceChips(voices.map { it.id }, if (ui.own != null && several) -1 else ui.voice ?: -1, { id -> voiceName(voices.first { it.id == id }.name) }, speech::chooseVoice)
            }
            // Only the phone's reads faster or slower; another's clip can be sped up.
            if (!several) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionLabel(stringResource(R.string.common_speed))
                    Spacer(Modifier.weight(1f))
                    Text("%.2fx".format(ui.speed), color = Palette.accent, fontSize = 12.sp)
                }
                Slider(value = ui.speed, onValueChange = speech::setSpeed, valueRange = 0.5f..2f, steps = 5)
            }
            Spacer(Modifier.navigationBarsPadding().padding(bottom = 8.dp))
        }
    }
}

/**
 * A voice's name as a person says it: "bf_ruth" is Ruth (the prefix is
 * its accent and gender), the phone's voice is the phone's.
 */
@Composable
internal fun voiceName(name: String): String = when (name) {
    "system_default" -> stringResource(R.string.phoneSpeech_phoneDefault)
    "chatterbox_clone" -> stringResource(R.string.speech_theSelectedClipsVoice)
    else -> name.substringAfter('_').replaceFirstChar { it.uppercase() }
}
