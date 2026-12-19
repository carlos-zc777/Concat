// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui.projects

import android.content.Context
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The automatic copies of a project: each time it is opened, what it was
 * before, so a change that went wrong can be taken back. Only the project's
 * own small files are kept (the document, its manifest, its card), never the
 * videos it uses, so a copy weighs a few kilobytes. The newest [KEPT] stay.
 *
 * They live in `<root>/<project folder>-<hash of its path>/<millis>/`.
 */
object Copies {
    /** How many copies of one project are kept. */
    const val KEPT = 5

    /** What is copied: the files of a project that say what it is. */
    private val OWN = listOf("project.concat", "concat.json", "apoyo.json", ".concat-card.json")

    /** Where this phone keeps them: in the app's own files, gone with the app. */
    fun root(context: Context) = File(context.filesDir, "copias")

    /** One copy: when it was made and where it is. */
    data class Copy(val at: Long, val folder: File)

    /** Where the copies of [project] are kept under [root]. */
    fun shelf(root: File, project: File): File {
        val path = runCatching { project.canonicalPath }.getOrDefault(project.absolutePath)
        val hash = MessageDigest.getInstance("SHA-1").digest(path.toByteArray()).take(4).joinToString("") { "%02x".format(it) }
        val name = project.name.replace(Regex("[^\\p{L}\\p{N} ._-]"), "_").take(40)
        return File(root, "$name-$hash")
    }

    /** The copies of [project], newest first. */
    fun of(root: File, project: File): List<Copy> =
        shelf(root, project).listFiles { file -> file.isDirectory }
            ?.mapNotNull { folder -> folder.name.toLongOrNull()?.let { Copy(it, folder) } }
            ?.sortedByDescending { it.at }
            .orEmpty()

    /**
     * Keeps a copy of [project] as it is now, at [now], unless the newest copy
     * is the same; drops the oldest past [KEPT]. The copy made, or null.
     */
    fun keep(root: File, project: File, now: Long = System.currentTimeMillis()): Copy? {
        val files = OWN.map { File(project, it) }.filter { it.isFile }
        if (files.none { it.name == "project.concat" }) return null
        val sum = sumOf(files)
        val copies = of(root, project)
        if (copies.firstOrNull()?.let { sumOf(OWN.map { name -> File(it.folder, name) }.filter { file -> file.isFile }) } == sum) return null
        // Never two copies at the same instant: the newest is always the last made.
        val at = maxOf(now, (copies.firstOrNull()?.at ?: 0L) + 1)
        val folder = File(shelf(root, project), at.toString())
        val writing = File(folder.parentFile, "$at.part")
        writing.deleteRecursively()
        writing.mkdirs()
        for (file in files) file.copyTo(File(writing, file.name), overwrite = true)
        if (!writing.renameTo(folder)) {
            writing.deleteRecursively()
            return null
        }
        for (old in of(root, project).drop(KEPT)) old.folder.deleteRecursively()
        return Copy(at, folder)
    }

    /**
     * Puts [copy] back in place of [project]'s files, after keeping a copy of
     * what it is now, so going back can itself be undone. The project must
     * not be open.
     */
    fun restore(root: File, project: File, copy: Copy, now: Long = System.currentTimeMillis()) {
        keep(root, project, now)
        for (name in OWN) {
            val saved = File(copy.folder, name)
            val target = File(project, name)
            if (saved.isFile) saved.copyTo(target, overwrite = true) else if (name != "project.concat") target.delete()
        }
    }

    /** Every copy of [project] goes, as the project does. */
    fun forget(root: File, project: File) {
        shelf(root, project).deleteRecursively()
    }

    /** The day and time of [copy], as the phone writes them. */
    fun label(copy: Copy, locale: Locale = Locale.getDefault()): String =
        SimpleDateFormat("d MMM yyyy, HH:mm", locale).format(Date(copy.at))

    private fun sumOf(files: List<File>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        for (file in files.sortedBy { it.name }) {
            digest.update(file.name.toByteArray())
            digest.update(file.readBytes())
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
