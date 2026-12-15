// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui.editor

import app.concat.editor.api.Clip
import app.concat.editor.api.ConcatApi
import app.concat.editor.api.JobTracker
import app.concat.editor.api.errorMessage
import app.concat.editor.api.objects
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Where somebody speaks in each clip, by clip id, in seconds into the clip's own sound. */
data class Voices(
    val speech: Map<String, List<Pair<Double, Double>>> = emptyMap(),
    /** Music or noise may have covered words in one of them. */
    val unsure: Boolean = false,
)

/** `pauses.find` over several clips, one after another: the engine hears one at a time. Used from the main thread. */
class VoiceFinder(private val api: ConcatApi, private val path: String, scope: CoroutineScope) {
    private var answer: CompletableDeferred<JSONObject>? = null
    private val tracker = JobTracker("pauses") { event ->
        if (event.optString("event") == "pauses.done" || event.optString("event") == "pauses.failed") answer?.complete(event)
    }

    init {
        scope.launch { api.rawEvents.collect { tracker.offer(it) } }
    }

    /** One clip that cannot be heard (a video with no sound) has no voice; only when none can is it an error. */
    suspend fun hear(clips: List<Clip>, onHeard: (Float) -> Unit = {}): Voices {
        val speech = LinkedHashMap<String, List<Pair<Double, Double>>>()
        var unsure = false
        var trouble: Exception? = null
        clips.forEachIndexed { index, clip ->
            onHeard(index.toFloat() / clips.size)
            try {
                val waiting = CompletableDeferred<JSONObject>()
                answer = waiting
                tracker.expect()
                tracker.start(api.pausesFind(path, clip.id))
                val event = waiting.await()
                if (event.optString("event") == "pauses.failed") throw IllegalStateException(event.errorMessage(""))
                speech[clip.id] = event.optJSONArray("speech")?.objects()?.map { it.optDouble("start") to it.optDouble("end") }.orEmpty()
                unsure = unsure || event.optBoolean("unsure")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                trouble = error
            } finally {
                tracker.stop()
            }
        }
        if (speech.isEmpty()) trouble?.let { throw it }
        return Voices(speech, unsure)
    }
}
