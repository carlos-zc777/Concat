// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui.editor

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.os.SystemClock
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.concat.editor.R
import app.concat.editor.api.Clip
import app.concat.editor.api.OwnVoice
import app.concat.editor.concat
import app.concat.editor.ui.components.AccentButton
import app.concat.editor.ui.components.GhostButton
import app.concat.editor.ui.components.IconAction
import app.concat.editor.ui.components.PanelLabel
import app.concat.editor.ui.components.ToolPanel
import app.concat.editor.ui.icons.ConcatIcons
import app.concat.editor.ui.theme.ConcatColors
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The model that reads in a person's own voice. */
const val OWN_VOICE_MODEL = "pocket-tts"

/** The least a voice is taken from, and where a recording ends by itself: seconds. */
private const val ENOUGH = 10.0
private const val LONGEST = 40.0

/** What a voice is to be made from: a file, and where in it somebody speaks (found by the engine when not said). */
data class Sample(val file: String, val start: Double?, val recorded: Boolean)

data class MyVoicesUi(
    val voices: List<OwnVoice> = emptyList(),
    /** Seconds recorded, while recording. */
    val recording: Double? = null,
    val sample: Sample? = null,
    val playing: Boolean = false,
    val saving: Boolean = false,
    val error: String? = null,
)

/** The voices a person made, and making another: recorded here or taken from a clip, named and kept on the phone. */
class MyVoicesViewModel(application: Application) : AndroidViewModel(application) {
    private val api = application.concat.api
    private val _ui = MutableStateFlow(MyVoicesUi())
    val ui: StateFlow<MyVoicesUi> = _ui
    private val recorder = SoundRecorder(application)
    private var player: MediaPlayer? = null

    private fun t(@StringRes id: Int): String = getApplication<Application>().getString(id)

    fun refresh() = attempt { _ui.update { it.copy(voices = api.ownVoices()) } }

    private fun attempt(body: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                body()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w("corte-editor", "voices failed", error)
                _ui.update { it.copy(error = error.message?.ifBlank { null } ?: t(R.string.phoneJobs_didNotWork)) }
            }
        }
    }

    fun record() {
        if (_ui.value.recording != null) return
        quiet()
        drop()
        val target = File(getApplication<Application>().cacheDir, "voice-${System.currentTimeMillis()}.m4a")
        if (!recorder.start(target)) return _ui.update { it.copy(error = t(R.string.phoneVoiceover_micFailed)) }
        _ui.update { it.copy(recording = 0.0, error = null) }
        viewModelScope.launch {
            val began = SystemClock.elapsedRealtime()
            while (_ui.value.recording != null) {
                val seconds = (SystemClock.elapsedRealtime() - began) / 1000.0
                if (seconds >= LONGEST) return@launch stop()
                _ui.update { if (it.recording == null) it else it.copy(recording = seconds) }
                delay(100)
            }
        }
    }

    fun stop() {
        val seconds = _ui.value.recording ?: return
        val take = recorder.stop()
        val enough = seconds >= ENOUGH
        if (!enough) take?.delete()
        _ui.update {
            it.copy(
                recording = null,
                sample = if (enough && take != null) Sample(take.absolutePath, null, recorded = true) else null,
                error = if (enough) null else t(R.string.phoneVoices_short),
            )
        }
    }

    /** Somebody speaking in [clip] of the timeline. */
    fun take(clip: Clip, file: String) {
        quiet()
        drop()
        _ui.update { it.copy(sample = Sample(file, clip.sourceStart, recorded = false), error = null) }
    }

    /** The recording, heard before it is kept. */
    fun listen() {
        if (_ui.value.playing) return quiet()
        val sample = _ui.value.sample ?: return
        runCatching {
            player = MediaPlayer().apply {
                setDataSource(sample.file)
                prepare()
                sample.start?.let { seekTo((it * 1000).toInt()) }
                setOnCompletionListener { quiet() }
                start()
            }
            _ui.update { it.copy(playing = true) }
        }.onFailure { quiet() }
    }

    private fun quiet() {
        player?.release()
        player = null
        _ui.update { it.copy(playing = false) }
    }

    /** Forgets what a voice was to be made from; what was recorded for it goes. */
    fun drop() {
        _ui.value.sample?.takeIf { it.recorded }?.let { File(it.file).delete() }
        _ui.update { it.copy(sample = null) }
    }

    fun save(name: String, done: (OwnVoice) -> Unit) {
        val sample = _ui.value.sample ?: return
        if (_ui.value.saving || name.isBlank()) return
        quiet()
        _ui.update { it.copy(saving = true, error = null) }
        viewModelScope.launch {
            try {
                val voices = api.ownVoiceAdd(name.trim(), sample.file, sample.start)
                Log.i("corte-editor", "voice: saved, ${voices.size} in all")
                drop()
                _ui.update { it.copy(voices = voices) }
                voices.firstOrNull()?.let(done)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w("corte-editor", "voice not saved", error)
                val quiet = error.message.orEmpty().contains("too quiet") || error.message.orEmpty().contains("too little sound")
                _ui.update { it.copy(error = if (quiet) t(R.string.phoneVoices_quiet) else error.message ?: t(R.string.phoneJobs_didNotWork)) }
            } finally {
                _ui.update { it.copy(saving = false) }
            }
        }
    }

    fun remove(voice: OwnVoice) = attempt {
        api.ownVoiceRemove(voice.id)
        _ui.update { it.copy(voices = api.ownVoices()) }
    }

    /** The panel closed: the microphone off, nothing playing. */
    fun rest() {
        quiet()
        if (_ui.value.recording != null) recorder.stop()?.delete()
        _ui.update { it.copy(recording = null, error = null) }
    }

    override fun onCleared() {
        rest()
        drop()
    }
}

/** The voices a person made, how it is done, and making one. */
@Composable
fun MyVoicesPanel(model: MyVoicesViewModel, editor: EditorViewModel, clip: Clip?, file: String?, onUse: (OwnVoice) -> Unit, onClose: () -> Unit) {
    val ui by model.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var name by remember { mutableStateOf("") }
    var agreed by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { model.refresh() }
    DisposableEffect(Unit) { onDispose { model.rest() } }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) model.record() }
    fun record() {
        editor.pause()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) model.record()
        else ask.launch(Manifest.permission.RECORD_AUDIO)
    }
    fun save() = model.save(name) { saved ->
        name = ""
        agreed = false
        onUse(saved)
    }
    ToolPanel(
        stringResource(R.string.phoneVoices_title), onClose = onClose, scroll = false, padding = PaddingValues(0.dp),
        // What comes next is always in sight, however little room there is for the rest.
        actions = {
            val place = Modifier.padding(end = 8.dp)
            when {
                ui.saving -> CircularProgressIndicator(place.size(22.dp), color = ConcatColors.accent, strokeWidth = 2.dp)
                ui.recording != null -> AccentButton(stringResource(R.string.phoneVoices_stop), onClick = model::stop, modifier = place, height = 34.dp)
                ui.sample != null -> AccentButton(stringResource(R.string.phoneVoices_save), onClick = ::save, modifier = place, enabled = agreed && name.isNotBlank(), height = 34.dp)
                else -> AccentButton(stringResource(R.string.phoneVoices_record), onClick = ::record, modifier = place, icon = ConcatIcons.Mic, height = 34.dp)
            }
        },
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).imePadding().heightIn(max = 620.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            for (voice in ui.voices) {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(ConcatColors.raised).padding(start = 14.dp, top = 4.dp, bottom = 4.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(voice.name, color = ConcatColors.fg, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, modifier = Modifier.weight(1f))
                    if (leaving == voice.id) {
                        GhostButton(stringResource(R.string.phoneVoices_sure), onClick = {
                            leaving = null
                            model.remove(voice)
                        }, height = 36.dp)
                    } else {
                        AccentButton(stringResource(R.string.phoneVoices_use), onClick = { onUse(voice) }, height = 34.dp)
                        IconAction(ConcatIcons.Trash, stringResource(R.string.phoneVoices_delete, voice.name), onClick = { leaving = voice.id }, size = 18.dp, box = 40.dp)
                    }
                }
            }
            ui.error?.let { Text(it, color = ConcatColors.warn, fontSize = 13.sp) }
            val recording = ui.recording
            val sample = ui.sample
            when {
                recording != null -> {
                    ReadThis()
                    val enough = recording >= ENOUGH
                    Text(
                        stringResource(if (enough) R.string.phoneVoices_enough else R.string.phoneVoices_goOn, recording.toInt()),
                        color = if (enough) ConcatColors.accent else ConcatColors.fg, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                    )
                    LinearProgressIndicator({ (recording / ENOUGH).toFloat().coerceAtMost(1f) }, Modifier.fillMaxWidth(), color = ConcatColors.accent, trackColor = ConcatColors.raised)
                }
                sample != null -> {
                    GhostButton(
                        stringResource(if (ui.playing) R.string.phoneVoices_silence else R.string.phoneVoices_listen), onClick = model::listen,
                        modifier = Modifier.fillMaxWidth(), icon = if (ui.playing) ConcatIcons.Stop else ConcatIcons.Play,
                    )
                    OutlinedTextField(
                        name, { name = it.take(40) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.phoneVoices_name)) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                    )
                    Row(Modifier.fillMaxWidth().clickable { agreed = !agreed }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            agreed, { agreed = it },
                            colors = CheckboxDefaults.colors(checkedColor = ConcatColors.accent, checkmarkColor = ConcatColors.onAccent, uncheckedColor = ConcatColors.fgDim),
                        )
                        Text(stringResource(R.string.phoneVoices_mine), color = ConcatColors.fg, fontSize = 14.sp, modifier = Modifier.weight(1f))
                    }
                    if (!ui.saving) GhostButton(stringResource(R.string.phoneVoices_again), onClick = model::drop, modifier = Modifier.fillMaxWidth())
                }
                else -> {
                    if (clip != null && file != null && clip.kind.hasSound) {
                        GhostButton(stringResource(R.string.phoneVoices_fromClip), onClick = { model.take(clip, file) }, modifier = Modifier.fillMaxWidth())
                    }
                    Text(stringResource(R.string.phoneVoices_how), color = ConcatColors.fg, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    for ((number, step) in listOf(R.string.phoneVoices_step1, R.string.phoneVoices_step2, R.string.phoneVoices_step3, R.string.phoneVoices_step4).withIndex()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("${number + 1}", color = ConcatColors.accent, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                            Text(stringResource(step), color = ConcatColors.fgMuted, fontSize = 14.sp, lineHeight = 19.sp, modifier = Modifier.weight(1f))
                        }
                    }
                    if (clip == null) PanelLabel(stringResource(R.string.phoneVoices_clipHint))
                    PanelLabel(stringResource(R.string.phoneVoices_private))
                }
            }
            Spacer(Modifier.navigationBarsPadding().padding(bottom = 8.dp))
        }
    }
}

/** Words to read while recording: a question and some calm ones, so more of the voice is in it. */
@Composable
private fun ReadThis() {
    Text(
        stringResource(R.string.phoneVoices_text), color = ConcatColors.fg, fontSize = 18.sp, lineHeight = 26.sp,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(ConcatColors.raised).padding(14.dp),
    )
}
