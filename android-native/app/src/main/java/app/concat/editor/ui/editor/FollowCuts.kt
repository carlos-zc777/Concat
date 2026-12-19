// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui.editor

import app.concat.editor.api.Clip
import app.concat.editor.api.Commands
import app.concat.editor.api.ProjectView
import org.json.JSONObject

/** One change to a clip on another lane so it keeps to the footage under it once stretches are cut away. */
sealed interface Follow {
    val id: String

    data class Remove(override val id: String) : Follow
    /** Shorter at its end by [by] seconds. */
    data class TrimEnd(override val id: String, val by: Double) : Follow
    /** Its first [by] seconds gone, its start where they began. */
    data class TrimStart(override val id: String, val by: Double) : Follow
    /** To start at [start] on its own lane. */
    data class Move(override val id: String, val start: Double, val trackId: String) : Follow
}

/** Shorter than this, what is left of a clip goes with the cut. */
private const val LEAST = 0.05

/**
 * What becomes of [others] - the clips of every lane but the one cut -
 * when the stretches [cut] of the timeline (seconds, as they are before
 * any cut) go: what was over a stretch goes with it, what ran across one is
 * that much shorter (a picture over the whole video still ends with it,
 * music too), and what came after moves up. The last stretch first, so the
 * earlier ones' times hold; one change of each kind a clip, moves last.
 */
internal fun followCuts(cut: List<Pair<Double, Double>>, others: List<Clip>): List<Follow> {
    val stretches = cut.filter { it.second > it.first }.sortedByDescending { it.first }
    if (stretches.isEmpty()) return emptyList()
    val at = others.associate { it.id to (it.start to it.end) }.toMutableMap()
    val gone = HashSet<String>()
    val trims = ArrayList<Follow>()
    // Trimmed at the head: the engine leaves it where its kept part began, so it is always moved after.
    val headless = HashSet<String>()
    for ((a, b) in stretches) {
        val length = b - a
        for (clip in others) {
            if (clip.id in gone) continue
            val (s, e) = at.getValue(clip.id)
            when {
                e <= a + 1e-6 -> Unit
                s >= b - 1e-6 -> at[clip.id] = (s - length) to (e - length)
                s >= a - 1e-6 && e <= b + 1e-6 -> gone += clip.id
                s < a && e > b -> {
                    trims += Follow.TrimEnd(clip.id, length)
                    at[clip.id] = s to (e - length)
                }
                s < a -> {
                    if (a - s < LEAST) gone += clip.id else {
                        trims += Follow.TrimEnd(clip.id, e - a)
                        at[clip.id] = s to a
                    }
                }
                else -> {
                    if (e - b < LEAST) gone += clip.id else {
                        trims += Follow.TrimStart(clip.id, b - s)
                        headless += clip.id
                        at[clip.id] = a to (e - length)
                    }
                }
            }
        }
    }
    val out = ArrayList<Follow>()
    gone.sorted().forEach { out += Follow.Remove(it) }
    out += trims.filter { it.id !in gone }
    for (clip in others) {
        if (clip.id in gone) continue
        val start = at.getValue(clip.id).first
        if (clip.id in headless || kotlin.math.abs(start - clip.start) > 1e-6) out += Follow.Move(clip.id, start, clip.trackId)
    }
    return out
}

/** [follows] as editor commands. */
internal fun followCommands(follows: List<Follow>): List<JSONObject> {
    val out = ArrayList<JSONObject>()
    val removed = follows.filterIsInstance<Follow.Remove>().map { it.id }
    if (removed.isNotEmpty()) out += Commands.removeClips(removed, ripple = false)
    for (follow in follows) when (follow) {
        is Follow.TrimEnd -> out += Commands.trimClip(follow.id, "end", -follow.by, ripple = false)
        is Follow.TrimStart -> out += Commands.trimClip(follow.id, "start", follow.by, ripple = false)
        else -> Unit
    }
    // Earliest first: each moves up into room already made.
    val moves = follows.filterIsInstance<Follow.Move>().sortedBy { it.start }
    if (moves.isNotEmpty()) out += Commands.moveClips(moves.map { Triple(it.id, it.start, it.trackId) })
    return out
}

/**
 * [lane]'s own cuts, [ownCommands], with every other lane of [view] kept
 * to the footage: the lanes' linkage is off while they are made, so the
 * engine moves nothing by itself, and back on after. One undo step.
 */
internal fun withFollowers(view: ProjectView?, lane: List<Clip>, cut: List<Pair<Double, Double>>, ownCommands: List<JSONObject>): JSONObject {
    // The cut lane's own clips, sounding or not, the lane closes up itself.
    val lanes = lane.map { it.trackId }.toSet()
    val others = view?.clips?.filter { it.trackId !in lanes }.orEmpty()
    val timeline = view?.timelineId.orEmpty()
    if (others.isEmpty() || timeline.isEmpty()) return Commands.batch(ownCommands)
    return Commands.batch(
        listOf(Commands.setTimelineLinkage(timeline, false)) + ownCommands + followCommands(followCuts(cut, others)) +
            Commands.setTimelineLinkage(timeline, true),
    )
}
