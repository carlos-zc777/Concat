// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

package app.concat.editor.ui.editor

import android.app.Application
import androidx.annotation.StringRes
import app.concat.editor.R
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import android.util.Log
import android.view.Surface
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.concat.editor.api.AppliedEffect
import app.concat.editor.api.Clip
import app.concat.editor.api.ClipBounds
import app.concat.editor.api.ClipKind
import app.concat.editor.api.Commands
import app.concat.editor.api.JobTracker
import app.concat.editor.api.ProjectView
import app.concat.editor.api.ShapeCard
import app.concat.editor.api.errorMessage
import app.concat.editor.api.wasCancelled
import app.concat.editor.concat
import app.concat.editor.linux.Linux
import app.concat.editor.engine.PreviewBridge
import app.concat.editor.export.ExportChoice
import app.concat.editor.ui.projects.Copies
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class EditorUi(
    val view: ProjectView? = null,
    val selected: String? = null,
    val position: Double = 0.0,
    val playing: Boolean = false,
    /** The preview draws the slower way: the phone's graphics failed under it. */
    val previewSlower: Boolean = false,
    val busy: Boolean = false,
    val message: String? = null,
    /** The clip a reverse is being written for, and how far it is (0..1). */
    val reversing: Pair<String, Float>? = null,
    /** The backgrounds being taken away, while they are. */
    val cutting: Cutting? = null,
    /** Clips are being listened to or looked at, to set their volume or colour. */
    val measuring: Boolean = false,
    /** The pictures an agent asked for, still to be picked. */
    val wanted: List<Wanted> = emptyList(),
    /** The volumes that were measured: high ones do not break up. */
    val matched: Map<String, Double> = emptyMap(),
    /** Each title's and shape's block as the engine painted it, for the transform box. */
    val bounds: Map<String, ClipBounds> = emptyMap(),
    /** The Stickers page's cards, once the engine has said them. */
    val stickers: List<ShapeCard> = emptyList(),
    /** The cover the project names, painted; none while it names none (the timeline shows its first frame). */
    val cover: Bitmap? = null,
)

/**
 * One open project: its state as the API last replied, the playhead, the
 * selection and the preview. Every edit is `edit.apply` (or undo/redo),
 * then `preview.refresh()`, and the reply is the new state, so the screen
 * never guesses. Engine calls run on the IO dispatcher, one edit at a time.
 */
class EditorViewModel(application: Application, val path: String) : AndroidViewModel(application) {
    private val app = application.concat
    private val api = app.api
    private val _ui = MutableStateFlow(EditorUi())
    val ui: StateFlow<EditorUi> = _ui
    val exports get() = app.exports
    val models get() = app.models

    @Volatile private var preview: PreviewBridge? = null
    /** The surface waiting for the preview, when it came first. */
    private var pending: Triple<Surface, Int, Int>? = null
    private val edits = Mutex()
    private val seeks = Channel<Double>(Channel.CONFLATED)
    @Volatile private var scrubbedAt = 0L
    private var closed = false

    init {
        // An AI agent edited this project through the door in Settings: read
        // it again, so the timeline moves while the agent works.
        viewModelScope.launch {
            val here = runCatching { File(path).canonicalPath }.getOrDefault(path)
            api.rawEvents.collect { event ->
                if (event.optString("event") != "agent.call") return@collect
                if (event.optString("method") in AGENT_READS) return@collect
                val named = event.optString("path").takeIf { it.isNotEmpty() } ?: return@collect
                if (runCatching { File(named).canonicalPath }.getOrDefault(named) != here) return@collect
                change(t(R.string.phoneAgent_title)) { api.get(path) }
            }
        }
        viewModelScope.launch {
            try {
                // What it was before this visit, so a change that went wrong can be taken back.
                withContext(Dispatchers.IO) {
                    runCatching { Copies.keep(Copies.root(getApplication<Application>()), File(path)) }
                        .onSuccess { Log.i(TAG, if (it == null) "copy of $path: none, the same as the last" else "copy of $path: kept ${it.at}") }
                        .onFailure { Log.w(TAG, "no copy of $path", it) }
                }
                val view = api.open(path)
                _ui.update { it.copy(view = view) }
                val made = withContext(Dispatchers.IO) { api.engine.preview(path).also { it.refresh() } }
                preview = made
                pending?.let { (surface, width, height) -> made.attachSurface(surface, width, height, MODE) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.e(TAG, "could not open $path", error)
                say(error.message ?: t(R.string.phoneEditor_wouldNotOpen))
            }
        }
        // The painted blocks of the titles and shapes, again whenever the
        // project changes, so the transform box sits on what is drawn.
        viewModelScope.launch {
            ui.map { it.view }.distinctUntilChanged().collectLatest { view ->
                if (view == null) return@collectLatest
                try {
                    val bounds = api.bounds(path)
                    _ui.update { it.copy(bounds = bounds) }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.w(TAG, "clips.bounds failed", error)
                }
            }
        }
        // The cover, painted again when the document names another.
        viewModelScope.launch {
            ui.map { it.view?.cover?.toString() }.distinctUntilChanged().collectLatest { named ->
                if (named == null) {
                    _ui.update { it.copy(cover = null) }
                    return@collectLatest
                }
                try {
                    val file = File(getApplication<Application>().cacheDir, "cover-${path.hashCode()}.png")
                    api.projectCover(path, file.absolutePath, COVER_SIDE, COVER_SIDE)
                    val painted = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(file.absolutePath) }
                    _ui.update { it.copy(cover = painted) }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.w(TAG, "project.cover failed", error)
                }
            }
        }
        viewModelScope.launch {
            try {
                val cards = api.shapes()
                _ui.update { it.copy(stickers = cards) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "shapes.list failed", error)
            }
        }
        // Scrubs, the latest one only: a drag sends far more than a frame can show.
        viewModelScope.launch(Dispatchers.IO) {
            for (seconds in seeks) preview?.seek(seconds)
        }
        // The playhead, from the engine's clock while it plays.
        viewModelScope.launch {
            while (true) {
                val shown = preview
                if (shown != null && SystemClock.uptimeMillis() - scrubbedAt > 300) {
                    val (at, playing, slower) = withContext(Dispatchers.IO) {
                        Triple(shown.position(), shown.isPlaying(), shown.slower())
                    }
                    _ui.update { it.copy(position = at, playing = playing, previewSlower = slower) }
                }
                delay(if (_ui.value.playing) 33 else 250)
            }
        }
    }

    // -- the preview's surface, from the SurfaceHolder callbacks (main thread) --

    fun surfaceChanged(surface: Surface, width: Int, height: Int) {
        pending = Triple(surface, width, height)
        preview?.attachSurface(surface, width, height, MODE)
    }

    fun surfaceDestroyed() {
        pending = null
        // Must return only once nothing draws on it.
        preview?.detachSurface()
    }

    // -- transport --

    fun togglePlay() {
        val shown = preview ?: return
        viewModelScope.launch(Dispatchers.IO) {
            if (shown.isPlaying()) shown.pause() else shown.play()
            _ui.update { it.copy(playing = shown.isPlaying()) }
        }
    }

    fun pause() {
        val shown = preview ?: return
        viewModelScope.launch(Dispatchers.IO) {
            shown.pause()
            _ui.update { it.copy(playing = false) }
        }
    }

    /** Moves the playhead to [seconds] at once, the frame as soon as the engine can. */
    fun scrubTo(seconds: Double) {
        val duration = _ui.value.view?.duration ?: 0.0
        val at = seconds.coerceIn(0.0, duration)
        scrubbedAt = SystemClock.uptimeMillis()
        if (_ui.value.playing) pause()
        _ui.update { it.copy(position = at) }
        seeks.trySend(at)
    }

    fun select(clipId: String?) = _ui.update { it.copy(selected = clipId) }

    // -- edits --

    /**
     * Runs [body] in turn with every other edit and shows its reply. When it
     * made a step of its own, the step takes [name] in the history: what the
     * person asked for, not the commands that did it.
     */
    private fun change(label: String, name: String? = label, body: suspend () -> ProjectView?) {
        viewModelScope.launch {
            edits.withLock {
                _ui.update { it.copy(busy = true) }
                try {
                    val before = _ui.value.view
                    body()?.let { show(named(before, it, name)) }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.w(TAG, "$label failed", error)
                    say(error.message ?: t(R.string.phoneEditor_didNotWork, label))
                } finally {
                    _ui.update { it.copy(busy = false) }
                }
            }
        }
    }

    private suspend fun show(view: ProjectView) {
        withContext(Dispatchers.IO) { preview?.refresh() }
        _ui.update { ui ->
            ui.copy(
                view = view,
                selected = ui.selected?.takeIf { view.clip(it) != null },
                position = ui.position.coerceAtMost(view.duration),
            )
        }
    }

    /**
     * [after], its newest step named [name] when the edit since [before]
     * made one. A refusal to name leaves the step as the engine called it.
     */
    private suspend fun named(before: ProjectView?, after: ProjectView, name: String?): ProjectView {
        if (!madeStep(before, after) || name.isNullOrBlank()) return after
        // One action, one step: what it did in several is undone at once.
        val made = (after.stepsMade - (before?.stepsMade ?: after.stepsMade)).toInt()
        val named = (if (made > 1) runCatching { api.nameStep(path, name, made) }.getOrNull() else null)
            ?: runCatching { api.nameStep(path, name) }.getOrNull()
        return named?.copy(createdId = after.createdId) ?: after
    }

    /** [edit], waited for: the project after it. What goes wrong is thrown. */
    suspend fun editNow(name: String? = null, body: suspend () -> ProjectView?): ProjectView? = edits.withLock {
        _ui.update { it.copy(busy = true) }
        try {
            val before = _ui.value.view
            body()?.let { named(before, it, name) }?.also { show(it) }
        } finally {
            _ui.update { it.copy(busy = false) }
        }
    }

    /** The frame under the playhead drawn again: something it shows was found. */
    suspend fun refreshPreview() {
        withContext(Dispatchers.IO) { runCatching { preview?.refresh() } }
    }

    fun tell(message: String) = say(message)

    /** Volumes that were measured: high ones do not break up. */
    fun matched(volumes: Map<String, Double>) = _ui.update { it.copy(matched = it.matched + volumes) }

    private suspend fun apply(command: JSONObject) = api.apply(path, command)

    /**
     * An edit another screen's model makes (captions placed, a file read
     * aloud): run in turn with every other edit, its reply shown and the
     * preview refreshed, as [change] does.
     */
    fun edit(label: String, body: suspend () -> ProjectView?) = change(label, label, body)

    /**
     * A clip dragged to [start] on [target]: `moveClips`, or onto a new lane
     * `moveClipsToNewTrack`, which makes the lane and moves the clip in one
     * undo step.
     */
    fun move(clipId: String, start: Double, target: LaneTarget) {
        val at = start.coerceAtLeast(0.0)
        change(t(R.string.phoneEditor_move)) {
            when (target) {
                is LaneTarget.Existing -> apply(Commands.moveClips(listOf(Triple(clipId, at, target.trackId))))
                LaneTarget.NewTop, LaneTarget.NewBottom ->
                    apply(Commands.moveClipsToNewTrack(listOf(clipId to at), bottom = target == LaneTarget.NewBottom))
            }
        }
    }

    /** One end of a clip dragged by [delta] seconds: `trimClip`, the lane left as it is. */
    fun trim(clipId: String, edge: String, delta: Double) {
        change(t(R.string.phoneEditor_trim)) { apply(Commands.trimClip(clipId, edge, delta, ripple = false)) }
    }

    /** A sound file (read aloud, recorded) into the bin and onto the timeline at [at]. */
    fun placeSound(file: String, at: Double, label: String) {
        change(label) {
            val after = api.import(path, file)
            val id = after.createdId ?: after.media.firstOrNull { it.path == file || File(it.path).name == File(file).name }?.id
                ?: return@change after
            val view = apply(Commands.addClipsInSequence(listOf(id), at))
            view.createdId?.let { created -> _ui.update { it.copy(selected = created) } }
            view
        }
    }

    // -- effects, filters, transitions --

    /**
     * A package from the catalogue onto the selected clip: an effect or a
     * filter at the end of its picture chain (`updateClip` with the whole
     * `videoEffects`), a sound effect at the end of its sound chain
     * (`filters`). A transition is a clip of its own, centred on the cut
     * into the selected clip, or at the playhead with nothing selected.
     */
    fun applyPackage(kind: String, packageId: String, name: String) {
        if (kind == "transition") {
            val clip = selectedClip()
            if (clip?.kind == ClipKind.Transition) {
                // A transition clip selected: this one in its place, at its
                // defaults, one undo step. A transition's package is the clip.
                change(t(R.string.clipInspector_transition)) {
                    val view = apply(
                        Commands.batch(
                            listOf(
                                Commands.removeClips(listOf(clip.id), ripple = false),
                                Commands.addTransitionClip(packageId, name, clip.start, clip.duration, clip.trackId),
                            ),
                        ),
                    )
                    view.createdId?.let { id -> _ui.update { it.copy(selected = id) } }
                    view
                }
                return
            }
            val at = clip?.start ?: _ui.value.position
            val start = (at - 0.5).coerceAtLeast(0.0)
            change(t(R.string.clipInspector_transition)) {
                val view = apply(Commands.addTransitionClip(packageId, name, start, duration = 1.0))
                view.createdId?.let { id -> _ui.update { it.copy(selected = id) } }
                view
            }
            return
        }
        val clip = selectedClip() ?: return say(t(R.string.phoneEditor_selectClipFirst))
        val field = if (kind == "audio") "filters" else "videoEffects"
        val chain = (if (kind == "audio") clip.filters else clip.videoEffects).map { it.raw }
        change(name) { apply(Commands.setChain(clip.id, field, chain + AppliedEffect.fresh(packageId))) }
    }

    private val liveChains = Channel<Triple<String, String, List<JSONObject>>>(Channel.CONFLATED)

    init {
        viewModelScope.launch {
            for ((clipId, field, chain) in liveChains) {
                edits.withLock {
                    try {
                        val view = apply(Commands.setChain(clipId, field, chain))
                        withContext(Dispatchers.IO) { preview?.refresh() }
                        _ui.update { it.copy(view = view) }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        Log.w(TAG, "live parameter failed", error)
                    }
                }
            }
        }
    }

    /**
     * One link of a chain changed as a slider moves: the newest whole chain
     * wins, so a drag sends only what the engine can keep up with.
     */
    fun setLink(clipId: String, field: String, index: Int, link: JSONObject) {
        val clip = _ui.value.view?.clip(clipId) ?: return
        // A transition's package and knobs are the clip itself, not a chain an edit replaces.
        if (clip.kind == ClipKind.Transition) return
        val chain = (if (field == "filters") clip.filters else clip.videoEffects).map { it.raw }.toMutableList()
        if (index !in chain.indices) return
        chain[index] = link
        liveChains.trySend(Triple(clipId, field, chain))
    }

    fun removeLink(clipId: String, field: String, index: Int) {
        val clip = _ui.value.view?.clip(clipId) ?: return
        val chain = (if (field == "filters") clip.filters else clip.videoEffects).map { it.raw }.toMutableList()
        if (index !in chain.indices) return
        chain.removeAt(index)
        change(t(R.string.common_remove)) { apply(Commands.setChain(clipId, field, chain)) }
    }

    /** Several links off one clip at once, (field, index) each: one undo step. */
    fun removeLinks(clipId: String, links: List<Pair<String, Int>>) {
        val clip = _ui.value.view?.clip(clipId) ?: return
        if (links.isEmpty()) return
        val commands = listOf("videoEffects", "filters").mapNotNull { field ->
            val gone = links.filter { it.first == field }.map { it.second }.toSet()
            if (gone.isEmpty()) return@mapNotNull null
            val chain = (if (field == "filters") clip.filters else clip.videoEffects).map { it.raw }
            Commands.setChain(clipId, field, chain.filterIndexed { i, _ -> i !in gone })
        }
        change(t(R.string.common_remove)) { apply(if (commands.size == 1) commands[0] else Commands.batch(commands)) }
    }

    fun undo() = change(t(R.string.studio_undo), name = null) { api.undo(path) }
    fun redo() = change(t(R.string.studio_redo), name = null) { api.redo(path) }

    /** The project as it was before the [count] latest steps: one undo each, shown once. */
    fun undoSteps(count: Int) = change(t(R.string.studio_undo), name = null) {
        var last: ProjectView? = null
        repeat(count.coerceAtLeast(0)) { last = api.undo(path) }
        last
    }

    /** How many steps a held "before" took back, to make again on release; 0 when none is held. */
    private var held = 0

    /**
     * The project as it was [count] steps ago, while a finger holds the
     * compare button: undone now and made again by [releaseBefore]. Only
     * with nothing to redo, so letting go is exactly where it was.
     */
    fun holdBefore(count: Int) {
        val view = _ui.value.view ?: return
        if (count <= 0 || held > 0 || view.canRedo) return
        held = count
        val steps = held
        change(t(R.string.phoneCompare_before), name = null) {
            var last: ProjectView? = null
            repeat(steps) { last = api.undo(path) }
            last
        }
    }

    /** Back to now after [holdBefore]. */
    fun releaseBefore() {
        val steps = held
        if (steps <= 0) return
        held = 0
        change(t(R.string.phoneCompare_before), name = null) {
            var last: ProjectView? = null
            repeat(steps) { last = api.redo(path) }
            last
        }
    }

    /** The [count] next undone steps made again. */
    fun redoSteps(count: Int) = change(t(R.string.studio_redo), name = null) {
        var last: ProjectView? = null
        repeat(count.coerceAtLeast(0)) { last = api.redo(path) }
        last
    }

    fun split() {
        val clip = selectedClip() ?: return
        change(t(R.string.phoneEditor_split)) { apply(Commands.splitClips(listOf(clip.id), _ui.value.position)) }
    }

    fun delete() {
        val clip = selectedClip() ?: return
        _ui.update { it.copy(selected = null) }
        change(t(R.string.common_delete)) { apply(Commands.removeClips(listOf(clip.id), ripple = true)) }
    }

    /**
     * A copy of the whole clip right after it, on its lane, in one undo
     * step: the edit model's own `duplicateClips`.
     */
    fun duplicate() {
        val clip = selectedClip() ?: return
        change(t(R.string.studio_duplicate)) {
            val view = apply(Commands.duplicateClips(listOf(clip.id)))
            view.createdId?.let { id -> _ui.update { it.copy(selected = id) } }
            view
        }
    }

    /**
     * The picture under the playhead held for a second: `clips.freeze`, the
     * hold left selected. The playhead has to be inside the clip.
     */
    fun freeze() {
        val clip = selectedClip() ?: return
        val at = _ui.value.position
        val edge = 1.0 / (_ui.value.view?.fps ?: 30.0)
        if (at <= clip.start + edge || at >= clip.end - edge) return say(t(R.string.phoneEditor_moveInsideToFreeze))
        change(t(R.string.timelinePane_freeze)) {
            val view = api.clipsFreeze(path, clip.id, at)
            view.clips.firstOrNull { it.trackId == clip.trackId && kotlin.math.abs(it.start - at) < 1e-6 }
                ?.let { hold -> _ui.update { it.copy(selected = hold.id) } }
            view
        }
    }

    /** A picked file in place of the selected clip's, its place, length and look kept. */
    fun replace(uri: Uri?) {
        val clip = selectedClip() ?: return
        if (uri == null) return
        change(t(R.string.export_replace)) {
            val file = withContext(Dispatchers.IO) { copyIn(uri) }
            api.clipsReplace(path, clip.id, file.absolutePath)
        }
    }

    private val reverses = JobTracker("reverse", ::onReverse)

    init {
        viewModelScope.launch { api.rawEvents.collect { reverses.offer(it) } }
    }

    /**
     * The selected clip's span written backwards (`clips.reverse`, a job),
     * then shown from the copy (`clips.useReversed`) as one undo step.
     */
    fun reverse() {
        val clip = selectedClip() ?: return
        if (_ui.value.reversing != null) return say(t(R.string.phoneEditor_reverseRunning))
        _ui.update { it.copy(reversing = clip.id to 0f) }
        reverses.expect()
        viewModelScope.launch {
            try {
                reverses.start(api.clipsReverse(path, clip.id))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                reverses.stop()
                _ui.update { it.copy(reversing = null) }
                say(error.message ?: t(R.string.phoneEditor_reverseNotStarted))
            }
        }
    }

    fun cancelReverse() {
        val job = reverses.job ?: return
        viewModelScope.launch {
            try {
                api.reverseCancel(job)
            } catch (error: Exception) {
                Log.w(TAG, "reverse cancel failed", error)
            }
        }
    }

    private fun onReverse(event: JSONObject) {
        when (event.optString("event")) {
            "reverse.progress" -> _ui.update { ui ->
                ui.copy(reversing = ui.reversing?.copy(second = event.optDouble("fraction", 0.0).toFloat()))
            }
            "reverse.done" -> {
                reverses.stop()
                _ui.update { it.copy(reversing = null) }
                change(t(R.string.common_reverse)) { api.clipsUseReversed(path, event) }
            }
            "reverse.failed" -> {
                reverses.stop()
                _ui.update { it.copy(reversing = null) }
                if (!event.wasCancelled()) say(event.errorMessage(t(R.string.phoneJobs_didNotWork)))
            }
        }
    }

    // -- backgrounds taken away --

    private val cutouts = JobTracker("cutout", ::onCutout)
    private val here by lazy { runCatching { File(path).canonicalPath }.getOrDefault(path) }
    /** The edit changed while a search ran: another follows it. */
    private var searchAgain = false

    init {
        viewModelScope.launch {
            api.rawEvents.collect { event ->
                cutouts.offer(event)
                // Whoever searched, an agent too: the preview has them now.
                if (event.optString("event") == "cutout.done" && runCatching { File(event.optString("path")).canonicalPath }.getOrNull() == here) {
                    withContext(Dispatchers.IO) { runCatching { preview?.refresh() } }
                }
            }
        }
        // Found by itself whenever a cutout shows something new: asked for here
        // or by an agent, trimmed, or come back by an undo.
        viewModelScope.launch {
            ui.map { it.view?.let(::cutoutsOf).orEmpty() }.distinctUntilChanged().collectLatest { wanted ->
                delay(400)
                if (wanted.isNotEmpty()) findCutouts() else if (_ui.value.cutting != null) cancelCutout()
            }
        }
    }

    /** The selected clip's background taken away but for [subject], or with null brought back. */
    fun setCutout(subject: String?) {
        val clip = selectedClip() ?: return
        change(t(R.string.clipInspector_removeBackground)) { apply(Commands.setClipCutout(clip.id, subject)) }
    }

    fun findCutouts() {
        if (_ui.value.cutting != null) {
            searchAgain = true
            return
        }
        searchAgain = false
        _ui.update { it.copy(cutting = Cutting()) }
        cutouts.expect()
        viewModelScope.launch {
            try {
                cutouts.start(api.cutoutFind(path))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                cutouts.stop()
                _ui.update { it.copy(cutting = null) }
                say(error.message ?: t(R.string.phoneJobs_didNotWork))
            }
        }
    }

    fun cancelCutout() {
        searchAgain = false
        val job = cutouts.job ?: return
        viewModelScope.launch {
            try {
                api.cutoutCancel(job)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "cutout cancel failed", error)
            }
        }
    }

    private fun onCutout(event: JSONObject) {
        when (event.optString("event")) {
            "cutout.progress" -> _ui.update {
                it.copy(cutting = Cutting(event.optBoolean("fetching"), event.optDouble("fraction", 0.0).toFloat()))
            }
            "cutout.done", "cutout.failed" -> {
                cutouts.stop()
                _ui.update { it.copy(cutting = null) }
                val failed = event.optString("event") == "cutout.failed"
                Log.i(TAG, "cutout: ${if (failed) event.errorMessage("failed") else "${event.optInt("found")} masks"}")
                if (failed && !event.wasCancelled()) say(event.errorMessage(t(R.string.phoneJobs_didNotWork)))
                if (searchAgain) findCutouts()
            }
        }
    }

    /**
     * A picked photo or video behind the selected clip for as long as it
     * lasts, on a lane under all the others: silent, covering the frame, and
     * again from its start when it is the shorter one.
     */
    fun setBackdrop(uri: Uri?) {
        val clip = selectedClip() ?: return
        if (uri == null) return
        change(t(R.string.phoneCutout_backdrop)) {
            val file = withContext(Dispatchers.IO) { copyIn(uri) }
            val after = api.import(path, file.absolutePath)
            val media = after.media.firstOrNull { it.id == after.createdId } ?: after.media.firstOrNull { File(it.path).name == file.name }
                ?: return@change after
            val lane = apply(Commands.addTrack(bottom = true))
            val trackId = lane.createdId ?: lane.tracks.first().id
            var view = lane
            var at = clip.start
            // A very short one is not repeated for ever.
            for (turn in 0 until 60) {
                if (clip.end - at < 1.0 / view.fps) break
                view = apply(Commands.addClip(media.id, trackId, at, ripple = false))
                val put = view.clip(view.createdId) ?: break
                val commands = mutableListOf(Commands.fillFrame(put.id))
                if (put.kind == ClipKind.Video) commands += Commands.updateClip(put.id, JSONObject().put("muted", true))
                if (put.kind != ClipKind.Video || put.end > clip.end) commands += Commands.trimClip(put.id, "end", clip.end - put.end, ripple = false)
                view = apply(Commands.batch(commands))
                at = view.clip(put.id)?.end ?: break
            }
            view
        }
    }

    // -- the pictures an agent asks for --

    private val wantedList = WantedList(path)

    fun readWanted() {
        viewModelScope.launch {
            val list = withContext(Dispatchers.IO) { wantedList.read() }
            _ui.update { it.copy(wanted = list) }
        }
    }

    fun leaveWanted(one: Wanted) {
        viewModelScope.launch {
            // Read again: the agent may have written meanwhile.
            val list = withContext(Dispatchers.IO) { (wantedList.read() - one).also(wantedList::write) }
            _ui.update { it.copy(wanted = list) }
        }
    }

    /**
     * A picked photo or video where [one] was asked for: covering the frame,
     * silent, over the pictures and under the titles.
     */
    fun placeWanted(one: Wanted, uri: Uri?) {
        if (uri == null) return
        placeWantedFrom(one) { withContext(Dispatchers.IO) { copyIn(uri) } }
    }

    /** A photo from the internet ([Pexels]), already saved where picked files go, where [one] was asked for. */
    fun placeWantedFile(one: Wanted, file: File) = placeWantedFrom(one) { file }

    private fun placeWantedFrom(one: Wanted, fetch: suspend () -> File) {
        change(t(R.string.phoneSupport_title)) {
            val file = fetch()
            val after = api.import(path, file.absolutePath)
            val media = after.createdId ?: after.media.firstOrNull { File(it.path).name == file.name }?.id ?: return@change after
            val end = one.start + one.duration
            fun picture(clip: Clip) = clip.kind == ClipKind.Video || clip.kind == ClipKind.Image
            val main = mainTrackIndex(after)
            // A lane of pictures alone with room there, or a new one over the highest that has any.
            val room = after.tracks.withIndex().firstOrNull { (index, track) ->
                val on = after.clips.filter { it.trackId == track.id }
                index > main && on.isNotEmpty() && on.all(::picture) && on.none { it.start < end && it.end > one.start }
            }?.value
            val highest = after.tracks.lastOrNull { track -> after.clips.any { it.trackId == track.id && picture(it) } }
            val trackId = room?.id ?: run {
                val lane = apply(if (highest != null) Commands.addTrackAbove(highest.id) else Commands.addTrack(bottom = false))
                lane.createdId ?: return@change lane
            }
            val added = apply(Commands.addClip(media, trackId, one.start, ripple = false))
            val put = added.clip(added.createdId) ?: return@change added
            val commands = mutableListOf(Commands.fillFrame(put.id))
            if (put.kind == ClipKind.Video) commands += Commands.updateClip(put.id, JSONObject().put("muted", true))
            if (put.kind != ClipKind.Video || put.end > end) commands += Commands.trimClip(put.id, "end", end - put.end, ripple = false)
            val view = apply(Commands.batch(commands))
            leaveWanted(one)
            view
        }
    }

    // -- sound effects --

    /** One of Corte's own sounds, its loudest moment at the playhead, or as near as the start lets it. */
    fun placeEffect(effect: SoundEffect) {
        val at = (_ui.value.position - effect.peak).coerceAtLeast(0.0)
        viewModelScope.launch {
            val file = withContext(Dispatchers.IO) { effect.unpack(getApplication(), File(app.mediaDir, SoundEffect.FOLDER)) }
            change(t(effect.label)) {
                val view = _ui.value.view ?: return@change null
                val known = view.media.firstOrNull { it.path == file.absolutePath }?.id
                val media = known ?: api.import(path, file.absolutePath).let { after ->
                    after.createdId ?: after.media.firstOrNull { it.path == file.absolutePath }?.id ?: return@change after
                }
                // Sounds share a lane of sounds while they fit on it.
                val length = api.get(path).media.firstOrNull { it.id == media }?.duration ?: 1.0
                val lane = view.tracks.firstOrNull { track ->
                    val on = view.clips.filter { it.trackId == track.id }
                    on.isNotEmpty() && on.all { clip -> view.mediaOf(clip)?.path.orEmpty().contains("/${SoundEffect.FOLDER}/") } &&
                        on.none { it.start < at + length && it.end > at }
                }?.id ?: apply(Commands.addTrack(bottom = true)).createdId ?: return@change null
                apply(Commands.addClip(media, lane, at, ripple = false)).also { say(getApplication<Application>().getString(R.string.phoneSounds_placed, t(effect.label))) }
            }
        }
    }

    // -- volume and colour, measured --

    private val measurer = Measurer(api, path, viewModelScope)

    private fun measured(label: Int, body: suspend () -> Unit) {
        if (_ui.value.measuring) return
        _ui.update { it.copy(measuring = true) }
        viewModelScope.launch {
            try {
                body()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "${t(label)} failed", error)
                say(error.message?.ifBlank { null } ?: t(R.string.phoneJobs_didNotWork))
            } finally {
                _ui.update { it.copy(measuring = false) }
            }
        }
    }

    /** The [voices] brought level with one another and the [music] under them, as they really sound. */
    fun matchVolumes(voices: List<Clip>, music: List<Clip>) = measured(R.string.phoneLevels_title) {
        val volumes = measurer.measure(voices = voices.map { it.id }, music = music.map { it.id }).volumes
        Log.i(TAG, "levels: $volumes")
        if (volumes.isEmpty()) return@measured say(t(R.string.phoneCaptions_noSound))
        _ui.update { it.copy(matched = it.matched + volumes) }
        change(t(R.string.phoneLevels_title)) {
            apply(Commands.batch(volumes.map { (id, volume) -> Commands.updateClip(id, JSONObject().put("volume", volume)) }))
        }
        say(getApplication<Application>().getString(R.string.phoneLevels_done, volumes.size))
    }

    /** The colour of the selected clip mended, or with none selected of every video and photo filmed. */
    fun autoColour() {
        val view = _ui.value.view ?: return
        val clips = selectedClip()?.let(::listOf) ?: filmed(view)
        if (clips.none { it.kind == ClipKind.Video || it.kind == ClipKind.Image }) return say(t(R.string.phoneEditor_selectClipFirst))
        say(t(R.string.phoneColour_looking))
        measured(R.string.phoneColour_title) {
            val looks = measurer.measure(colour = clips.map { it.id }).looks.filterValues { it.isNotEmpty() }
            Log.i(TAG, "colour: $looks")
            if (looks.isEmpty()) return@measured say(t(R.string.phoneColour_fine))
            change(t(R.string.phoneColour_title)) {
                val now = _ui.value.view ?: return@change null
                apply(Commands.batch(colourCommands(now, looks)))
            }
            say(getApplication<Application>().getString(R.string.phoneColour_done, looks.size))
        }
    }

    fun setSpeed(speed: Double) {
        val clip = selectedClip() ?: return
        change(t(R.string.common_speed)) { apply(Commands.setClipSpeed(clip.id, speed)) }
    }

    fun setVolume(volume: Double) {
        val clip = selectedClip() ?: return
        change(t(R.string.phoneCommon_volume)) { apply(Commands.updateClip(clip.id, JSONObject().put("volume", volume))) }
    }

    fun setOpacity(opacity: Double) {
        val clip = selectedClip() ?: return
        change(t(R.string.common_opacity)) { apply(Commands.updateClip(clip.id, JSONObject().put("opacity", opacity.coerceIn(0.0, 1.0)))) }
    }

    fun setFades(fadeIn: Double, fadeOut: Double) {
        val clip = selectedClip() ?: return
        change(t(R.string.motion_fade)) { apply(Commands.updateClip(clip.id, JSONObject().put("fadeIn", fadeIn).put("fadeOut", fadeOut))) }
    }

    /** A crop, mask or animation patch ([ClipLook.kt]) onto the selected clip: one undo step. */
    fun setLook(@StringRes label: Int, patch: JSONObject) {
        val clip = selectedClip() ?: return
        change(t(label)) { apply(Commands.updateClip(clip.id, patch)) }
    }

    fun toggleMute() {
        val clip = selectedClip() ?: return
        change(t(if (clip.muted) R.string.phoneEditor_unmute else R.string.studio_mute)) { apply(Commands.updateClip(clip.id, JSONObject().put("muted", !clip.muted))) }
    }

    /** The main track's own sound off or on, every clip on it in one undo step. */
    fun setTrackSoundMuted(trackId: String, muted: Boolean) {
        val clips = _ui.value.view?.clips?.filter { it.trackId == trackId && it.kind == ClipKind.Video }.orEmpty()
        if (clips.isEmpty()) return
        change(t(if (muted) R.string.studio_mute else R.string.phoneEditor_unmute)) {
            apply(Commands.batch(clips.map { Commands.updateClip(it.id, JSONObject().put("muted", muted)) }))
        }
    }

    /** The selected clip's file made a template's slot, or back: the file a person's own replaces when the template is used. */
    fun toggleSlot() {
        val clip = selectedClip() ?: return
        val media = _ui.value.view?.media?.firstOrNull { it.id == clip.mediaId } ?: return
        change(t(R.string.phoneTemplates_slot)) { apply(Commands.setMediaPlaceholder(media.id, !media.placeholder)) }
    }

    fun flip() {
        val clip = selectedClip() ?: return
        change(t(R.string.motion_flip)) { apply(Commands.updateClip(clip.id, JSONObject().put("flipH", !clip.flipH))) }
    }

    /**
     * A picture placed on the preview: `setClipTransform`, one undo step
     * at the end of the gesture. Scale over the fitted size, offsets as
     * fractions of the frame, clockwise degrees.
     */
    fun setTransform(clipId: String, scale: Double, offsetX: Double, offsetY: Double, rotation: Double) {
        change(t(R.string.phoneEditor_move)) { apply(Commands.setClipTransform(clipId, scale, offsetX, offsetY, rotation)) }
    }

    fun resetTransform() {
        val clip = selectedClip() ?: return
        setTransform(clip.id, 1.0, 0.0, 0.0, 0.0)
    }

    /**
     * The keyframe diamond: the selected clip's placement and opacity keyed
     * where the playhead is, or those keys taken off when it already sits
     * on one.
     */
    fun toggleKeyframe() {
        val clip = selectedClip() ?: return
        if (clip.duration <= 0) return
        val at = ((_ui.value.position - clip.start) / clip.duration).coerceIn(0.0, 1.0)
        val tolerance = 0.5 / ((_ui.value.view?.fps ?: 30.0) * clip.duration)
        val properties = listOf(
            "scale" to clip.scale, "offsetX" to clip.offsetX, "offsetY" to clip.offsetY,
            "rotation" to clip.rotation, "opacity" to clip.opacity,
        )
        if (clip.keyedAt(at, tolerance)) {
            val commands = clip.keys.flatMap { (property, ats) ->
                ats.filter { kotlin.math.abs(it - at) <= tolerance }.map { Commands.clearClipKey(clip.id, property, it) }
            }
            change(t(R.string.phoneEditor_keyframe)) { apply(Commands.batch(commands)) }
        } else {
            change(t(R.string.phoneEditor_keyframe)) { apply(Commands.batch(properties.map { (name, value) -> Commands.setClipKey(clip.id, name, at, value) })) }
        }
    }

    /** The frame's shape: `project.setVideo`, the rate kept. */
    fun setAspect(width: Int, height: Int) {
        val view = _ui.value.view ?: return
        if (view.width == width && view.height == height) return
        change(t(R.string.phoneEditor_aspect)) { api.setVideo(path, width, height, view.rateNum, view.rateDen) }
    }

    fun setBackground(background: JSONObject) {
        val view = _ui.value.view ?: return
        change(t(R.string.clipInspector_background)) { apply(Commands.setTimelineBackground(view.timelineId, background)) }
    }

    fun rename(name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        change(t(R.string.phoneCommon_rename)) {
            api.rename(path, clean)
            api.get(path)
        }
    }

    /** The clip under the playhead on [trackId], selected: the Edit tool. */
    /**
     * Cuts the one sound at the playhead out of the clip under it - the
     * selected one, or else the one on [trackId] - in one undo step: a
     * filler the search let through. The playhead stays where it was cut.
     */
    fun cutSoundHere(trackId: String?) {
        val view = _ui.value.view ?: return
        val at = _ui.value.position
        val clip = view.clip(_ui.value.selected)?.takeIf { it.kind.hasSound && at >= it.start && at <= it.end }
            ?: view.clips.firstOrNull { it.kind.hasSound && (trackId == null || it.trackId == trackId) && at >= it.start && at < it.end }
        if (clip == null || clip.speed <= 0.0) {
            say(t(R.string.phoneFillers_hereNothing))
            return
        }
        change(t(R.string.phoneFillers_here)) {
            val sound = api.soundAround(path, clip.id, (at - clip.start) * clip.speed)
            val cuts = sound?.let { soundCuts(listOf(it.start to it.end), clip, view.fps) }.orEmpty()
            if (sound == null || cuts.isEmpty()) {
                say(t(R.string.phoneFillers_hereNothing))
                return@change null
            }
            val done = apply(withFollowers(view, laneOf(clip, view.clips).clips, cuts.map { it.start to it.end }, pauseCommands(clip, cuts)))
            if (!sound.clean) say(t(R.string.phoneFillers_hereJoined))
            val there = cuts.first().start
            _ui.update { it.copy(position = there) }
            seeks.trySend(there)
            done
        }
    }

    fun selectAtPlayhead(trackId: String?) {
        val view = _ui.value.view ?: return
        val at = _ui.value.position
        val clip = view.clips.firstOrNull { (trackId == null || it.trackId == trackId) && at >= it.start && at < it.end }
            ?: view.clips.filter { trackId == null || it.trackId == trackId }.minByOrNull { kotlin.math.abs(it.start - at) }
        select(clip?.id)
    }

    /** A new title at the playhead, or the selected one restyled when [clipId] names it. */
    fun saveText(clipId: String?, content: String, fontSize: Double, color: String, fontWeight: Double? = null) {
        if (content.isBlank()) return
        val existing = _ui.value.view?.clip(clipId)
        val lane = existing?.let { clip -> _ui.value.view?.tracks?.firstOrNull { it.id == clip.trackId } }
        val captions = lane?.captions
        change(t(R.string.common_text)) {
            if (existing != null && lane != null && captions != null) {
                // A caption: its words are its own, its look is the lane's,
                // and the lane's look restyles every caption on it - one edit.
                val words = Commands.updateClip(existing.id, JSONObject().put("text", Commands.textStyle(content, fontSize, color, existing.text, fontWeight)))
                val style = Commands.textStyle("", fontSize, color, captions.optJSONObject("style"), fontWeight)
                val look = JSONObject(captions.toString()).put("style", style)
                apply(Commands.batch(listOf(words, Commands.setCaptionLook(lane.id, look))))
            } else if (existing != null) {
                apply(Commands.updateClip(existing.id, JSONObject().put("text", Commands.textStyle(content, fontSize, color, existing.text, fontWeight))))
            } else {
                val view = apply(Commands.addTextClip(_ui.value.position, Commands.textStyle(content, fontSize, color, fontWeight = fontWeight)))
                view.createdId?.let { id -> _ui.update { it.copy(selected = id) } }
                view
            }
        }
    }

    /** One of the person's own looks on [clipId]: a caption's whole lane takes it, a title its place and size too. */
    fun useStyle(clipId: String, mine: MyStyle) {
        val view = _ui.value.view ?: return
        val clip = view.clip(clipId) ?: return
        val lane = view.tracks.firstOrNull { it.id == clip.trackId }
        change(t(R.string.phoneStyles_title)) {
            if (lane?.captions != null) {
                val style = JSONObject(mine.style.toString()).put("content", "")
                apply(Commands.setCaptionLook(lane.id, JSONObject(lane.captions.toString()).put("style", style).put("offsetY", mine.offsetY)))
            } else {
                val style = JSONObject(mine.style.toString()).put("content", clip.text?.optString("content") ?: clip.name)
                apply(
                    Commands.batch(
                        listOf(
                            Commands.updateClip(clip.id, JSONObject().put("text", style)),
                            Commands.setClipTransform(clip.id, mine.scale, mine.offsetX, mine.offsetY, clip.rotation),
                        ),
                    ),
                )
            }
        }
    }

    /** The project's captions written to [uri] as a SubRip file. */
    fun saveSubtitles(uri: Uri) {
        val words = _ui.value.view?.let(::subtitlesOf) ?: return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    getApplication<Application>().contentResolver.openOutputStream(uri, "wt")?.use { it.write(words.toByteArray()) }
                        ?: throw IOException("no file")
                }
                say(t(R.string.phoneCaptions_srtSaved))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "could not write the subtitles", error)
                say(t(R.string.phoneJobs_didNotWork))
            }
        }
    }

    // -- cover --

    /** The frame under the playhead as the cover. */
    fun setCoverFrame() {
        val at = _ui.value.position
        change(t(R.string.phoneCover_title)) { apply(Commands.setCover(time = at)) }
    }

    /** The frame at [time] as the cover, the playhead there to see it. */
    fun setCoverAt(time: Double) {
        scrubTo(time)
        change(t(R.string.phoneCover_title)) { apply(Commands.setCover(time = time)) }
    }

    /** A picture from the phone as the cover, copied in so the project keeps it. */
    fun setCoverPicture(uri: Uri?) {
        if (uri == null) return
        change(t(R.string.phoneCover_title)) {
            val file = withContext(Dispatchers.IO) { copyIn(uri) }
            apply(Commands.setCover(picture = file.absolutePath))
        }
    }

    /** Back to a frame early in the edit. */
    fun resetCover() {
        if (_ui.value.view?.cover == null) return
        change(t(R.string.phoneCover_title)) { apply(Commands.setCover()) }
    }

    /** A sticker from the Stickers page at the playhead, over the picture, and selected. */
    fun addSticker(card: ShapeCard, name: String) {
        change(t(R.string.phoneEditor_sticker)) {
            val view = apply(Commands.addShapeClip(_ui.value.position, card.style, name))
            view.createdId?.let { id -> _ui.update { it.copy(selected = id) } }
            view
        }
    }

    /**
     * Picked files copied into the app's storage (the engine reads paths),
     * imported one by one in the order picked, then laid down as one run:
     * pictures after the last picture, sound at the playhead.
     */
    fun import(uris: List<Uri>, audio: Boolean) {
        if (uris.isEmpty()) return
        change(t(R.string.mediaPane_import)) {
            var view: ProjectView? = null
            val ids = mutableListOf<String>()
            for (uri in uris) {
                val file = withContext(Dispatchers.IO) { copyIn(uri) }
                val after = api.import(path, file.absolutePath)
                view = after
                val id = after.createdId ?: after.media.firstOrNull { it.path == file.absolutePath || File(it.path).name == file.name }?.id
                if (id != null) ids += id
            }
            if (ids.isEmpty()) return@change view
            val start = if (audio) _ui.value.position else view?.pictureEnd ?: 0.0
            apply(Commands.addClipsInSequence(ids, start))
        }
    }

    /**
     * Picked pictures over the main track: each onto a new lane on top, at
     * the playhead.
     */
    fun importOverlay(uris: List<Uri>) {
        if (uris.isEmpty()) return
        change(t(R.string.phoneEditor_overlay)) {
            var view: ProjectView? = null
            for (uri in uris) {
                val file = withContext(Dispatchers.IO) { copyIn(uri) }
                val after = api.import(path, file.absolutePath)
                val id = after.createdId ?: after.media.firstOrNull { it.path == file.absolutePath || File(it.path).name == file.name }?.id
                    ?: continue
                val lane = apply(Commands.addTrack(bottom = false))
                val trackId = lane.createdId ?: lane.tracks.last().id
                view = apply(Commands.addClip(id, trackId, _ui.value.position, ripple = false))
                view.createdId?.let { created -> _ui.update { it.copy(selected = created) } }
            }
            view
        }
    }

    /**
     * [layout] made of the main lane and a picked video or photo, one undo
     * step. It starts with the selected picture, or the one at the playhead
     * on the main lane, and takes every piece of that lane for as long as the
     * picked one lasts: a talk cleaned of its pauses is many. A photo is made
     * to last as long as the lane; a video is not left running past it.
     */
    fun applyLayout(layout: Layout, uri: Uri) {
        val before = _ui.value.view ?: return
        fun picture(clip: Clip) = clip.kind == ClipKind.Video || clip.kind == ClipKind.Image
        val main = before.clip(_ui.value.selected)?.takeIf(::picture)
            ?: before.tracks.getOrNull(mainTrackIndex(before))?.let { lane ->
                val at = _ui.value.position
                before.clips.filter { it.trackId == lane.id && picture(it) }
                    .minByOrNull { if (at >= it.start && at < it.end) -1.0 else kotlin.math.abs(it.start - at) }
            } ?: return
        change(t(layout.title)) {
            val file = withContext(Dispatchers.IO) { copyIn(uri) }
            val imported = api.import(path, file.absolutePath)
            val mediaId = imported.createdId ?: imported.media.firstOrNull { File(it.path).name == file.name }?.id ?: return@change imported
            val lane = apply(Commands.addTrack(bottom = false))
            var view = apply(Commands.addClip(mediaId, lane.createdId ?: lane.tracks.last().id, main.start, ripple = false))
            val second = view.createdId ?: return@change view
            val laneEnd = view.clips.filter { it.trackId == main.trackId && picture(it) }.maxOf { it.end }
            val other = view.clip(second) ?: return@change view
            val over = laneEnd - other.end
            if (over < -0.05 || (over > 0.05 && other.kind == ClipKind.Image)) view = apply(Commands.trimClip(second, "end", over, ripple = false))
            val until = view.clip(second)?.end ?: laneEnd
            // The piece it ends in the middle of goes back to the whole frame there.
            view.clips.firstOrNull { it.trackId == main.trackId && picture(it) && it.start < until - 0.1 && it.end > until + 0.1 }
                ?.let { view = apply(Commands.splitClips(listOf(it.id), until)) }
            val pieces = view.clips.filter { it.trackId == main.trackId && picture(it) && it.start >= main.start - 0.01 && it.start < until - 0.05 }
            fun size(clip: Clip) = view.media.firstOrNull { it.id == clip.mediaId }?.let { it.width to it.height } ?: (0 to 0)
            fun place(id: String, at: PanePlace) = listOf(
                Commands.updateClip(id, JSONObject().put("crop", at.crop())),
                Commands.setClipTransform(id, at.scale, at.offsetX, at.offsetY, 0.0),
            )
            val commands = ArrayList<JSONObject>()
            when (layout) {
                Layout.Reaction -> {
                    pieces.forEach { commands += Commands.fillFrame(it.id) }
                    commands += place(second, reactionPlacement(view.width, view.height, size(other)))
                    commands += Commands.updateClip(second, JSONObject().put("masks", org.json.JSONArray().put(reactionMask())))
                }
                Layout.Split, Layout.BeforeAfter -> {
                    for (piece in pieces) commands += place(piece.id, splitPlacements(view.width, view.height, size(piece), size(other)).first)
                    commands += place(second, splitPlacements(view.width, view.height, size(main), size(other)).second)
                }
            }
            view = apply(Commands.batch(commands))
            if (layout == Layout.BeforeAfter) {
                val across = splitsAcross(view.width, view.height)
                for ((word, sign) in listOf(R.string.phoneLayouts_before to -1.0, R.string.phoneLayouts_after to 1.0)) {
                    val style = Commands.textStyle(t(word), if (across) 0.034 else 0.05, "#FFFFFF", fontWeight = 800.0)
                        .put("background", "#000000B3").put("backgroundRadius", 0.02).put("shadow", false)
                    val id = apply(Commands.addTextClip(main.start, style, duration = until - main.start)).createdId ?: continue
                    view = if (across) apply(Commands.setClipTransform(id, 1.0, 0.0, if (sign < 0) -0.44 else 0.06, 0.0))
                    else apply(Commands.setClipTransform(id, 1.0, 0.25 * sign, -0.42, 0.0))
                }
            }
            Log.i(TAG, "layout ${layout.name}: ${pieces.size} pieces until $until")
            view
        }
    }

    /** A picked SubRip file's subtitles as captions where it times them, one undo step (#918). */
    /** A SubRip file as captions, low on the frame at the middle size. */
    fun importSubtitles(uri: Uri) {
        change(t(R.string.captions_captions)) {
            val file = withContext(Dispatchers.IO) { copyIn(uri) }
            try {
                api.captionsImport(path, file.absolutePath, "bottom", "medium")
            } finally {
                file.delete()
            }
        }
    }

    private fun copyIn(uri: Uri): File {
        val resolver = getApplication<Application>().contentResolver
        var name = "picked-${System.currentTimeMillis()}"
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) name = it.getString(0) ?: name
        }
        // Each pick its own file: two picks of one name are two files.
        val target = File(app.mediaDir, "${System.currentTimeMillis()}-${name.replace('/', '_')}")
        val input = resolver.openInputStream(uri) ?: throw IOException("The provider would not open $uri")
        input.use { stream -> target.outputStream().use { stream.copyTo(it, 1 shl 20) } }
        return target
    }

    // -- export --

    fun export(choice: ExportChoice) {
        val view = _ui.value.view ?: return
        pause()
        viewModelScope.launch {
            // The document on disk first: what renders is what was saved.
            try {
                api.save(path)
            } catch (error: Exception) {
                Log.w(TAG, "save before export failed", error)
            }
            exports.start(path, view.name.ifBlank { "Corte" }, view.width, view.height, choice)
                .onFailure { say(it.message ?: t(R.string.phoneEditor_exportNotStarted)) }
        }
    }

    // -- lifecycle --

    fun save() {
        if (closed) return
        app.scope.launch {
            try {
                api.save(path)
            } catch (error: Exception) {
                Log.w(TAG, "save failed", error)
            }
        }
    }

    /** Back: save, close the project, let the preview go, then [done]. */
    fun close(done: () -> Unit) {
        if (closed) return done()
        closed = true
        val shown = preview
        preview = null
        viewModelScope.launch {
            withContext(NonCancellable + Dispatchers.IO) {
                try {
                    shown?.pause()
                    shown?.release()
                    writeCard()
                    api.close(path, save = true)
                } catch (error: Exception) {
                    Log.w(TAG, "close failed", error)
                }
            }
            done()
        }
    }

    /**
     * The projects screen's card for this project: a frame from the edit
     * (`preview.frame` to a PNG in the folder) and its length, written as
     * the editor closes.
     */
    private suspend fun writeCard() {
        _ui.value.view?.let { writeCard(path, it) }
    }

    /** The same for any open project: a Short just made is not opened here. */
    suspend fun writeCard(path: String, view: ProjectView) {
        val folder = File(path)
        try {
            File(folder, CARD).writeText(
                JSONObject().put("duration", view.duration).put("clips", view.clips.size)
                    .put("savedAt", System.currentTimeMillis()).toString(),
            )
        } catch (error: Exception) {
            Log.w(TAG, "no card for $path", error)
        }
        if (view.clips.isEmpty()) {
            File(folder, THUMBNAIL).delete()
            return
        }
        val tall = view.height >= view.width
        val width = if (tall) 270 else 480
        val height = (width * view.height.toDouble() / view.width.coerceAtLeast(1)).toInt()
        try {
            api.projectCover(path, File(folder, THUMBNAIL).absolutePath, width, height)
        } catch (error: Exception) {
            Log.w(TAG, "no thumbnail for $path: ${error.message}")
        }
    }

    override fun onCleared() {
        val shown = preview
        preview = null
        if (shown != null) app.scope.launch(Dispatchers.IO) { shown.release() }
    }

    fun dismissMessage() = _ui.update { it.copy(message = null) }
    private fun t(@StringRes id: Int, vararg args: Any): String = getApplication<Application>().getString(id, *args)
    private fun say(message: String) = _ui.update { it.copy(message = message) }
    private fun selectedClip() = _ui.value.view?.clip(_ui.value.selected)

    companion object {
        private const val TAG = "concat-editor"
        /** Vulkan, falling back to OpenGL ES inside the engine. */
        private const val MODE = "vulkan"
        /** The projects screen's card for a project: its frame and its facts, in its folder. */
        const val THUMBNAIL = ".concat-thumb.png"
        const val CARD = ".concat-card.json"
        /** The timeline's cover square, painted at this many pixels a side. */
        private const val COVER_SIDE = 160
    }
}

/** The colour panel, as the engine calls its package. */
private const val ADJUST = "concat.adjust"

/** The videos and photos that were filmed: what an agent drew is as it should be. */
internal fun filmed(view: ProjectView): List<Clip> = view.clips.filter { clip ->
    val drawn = view.mediaOf(clip)?.path.orEmpty().let { "/IA/" in it && "/${Linux.MATERIAL}/" !in it }
    (clip.kind == ClipKind.Video || clip.kind == ClipKind.Image) && !drawn
}

/** The colour panel of each clip in [looks] set to what was measured, its other knobs and effects as they were. */
internal fun colourCommands(view: ProjectView, looks: Map<String, Map<String, Double>>): List<JSONObject> = looks.mapNotNull { (id, params) ->
    val clip = view.clip(id) ?: return@mapNotNull null
    val chain = clip.videoEffects.map { JSONObject(it.raw.toString()) }.toMutableList()
    val panel = chain.firstOrNull { it.optString("id") == ADJUST } ?: AppliedEffect.fresh(ADJUST).also { chain.add(0, it) }
    val knobs = panel.optJSONObject("params") ?: JSONObject().also { panel.put("params", it) }
    params.forEach { (key, value) -> knobs.put(key, value) }
    Commands.setChain(id, "videoEffects", chain)
}

/** What an agent may call that changes nothing on screen. */

private val AGENT_READS = setOf(
    "version", "project.list", "project.get", "project.document", "project.cover", "media.probe", "media.peaks",
    "media.filmstrip", "preview.frame", "export.status", "models.list", "captions.list", "captions.styles",
    "shapes.list", "clips.bounds", "catalogue.list", "template.list", "project.save",
    "fillers.find", "pauses.find", "sound.around", "cutout.find", "cutout.cancel", "clips.measure", "voice.clean", "picture.follow", "cover.find", "task.cancel", "voices.list", "speech.speak",
)

/** Whether the edit from [before] to [after] made a step of its own (a join or an undo makes none). */
internal fun madeStep(before: ProjectView?, after: ProjectView): Boolean = after.stepsMade > (before?.stepsMade ?: 0L)
