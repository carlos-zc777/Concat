// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.storage

import android.content.Context
import android.util.Log
import app.concat.editor.concat
import app.concat.editor.linux.Linux
import app.concat.editor.ui.editor.SoundEffect
import java.io.File
import java.nio.file.Files

/**
 * What Corte keeps on the phone, part by part, and what of it can go:
 * copies of picked files no project uses any more, exports already in the
 * gallery, what the agents made for projects since deleted, and what the
 * Linux's installers left behind. Nothing a project uses, nothing that
 * cannot be made or downloaded again, and nothing from the last day (a
 * project not yet saved may be using it).
 */
object Space {
    private const val TAG = "corte-space"
    private const val DAY = 24L * 60 * 60 * 1000

    /** One part: how much it takes, and how much of that cleaning frees. */
    data class Part(val key: String, val bytes: Long, val spare: Long)

    /** The parts, in the order the screen lists them. */
    data class Report(val parts: List<Part>) {
        val total: Long get() = parts.sumOf { it.bytes }
        val spare: Long get() = parts.sumOf { it.spare }
    }

    const val PROJECTS = "projects"
    const val PREVIEWS = "previews"
    const val IMPORTED = "imported"
    const val EXPORTS = "exports"
    const val LINUX = "linux"
    const val AGENTS_WORK = "agentsWork"
    const val MODELS = "models"
    const val TEMPORARY = "temporary"

    /** Every part measured. Off the main thread: the Linux alone is thousands of files. */
    fun measure(context: Context): Report {
        val app = context.concat
        val projects = projectFolders(context)
        val previews = projects.map { File(it, "cache") }
        val unused = unusedMedia(context)
        val exports = exportsDir(context)
        val linux = app.linux
        val leftovers = linuxLeftovers(linux)
        val orphans = orphanWork(context)
        val temporary = temporaryFiles(context)
        return Report(
            listOf(
                Part(PROJECTS, projects.sumOf { size(it) } - previews.sumOf { size(it) }, 0),
                Part(PREVIEWS, previews.sumOf { size(it) }, 0),
                Part(IMPORTED, size(app.mediaDir), unused.sumOf { it.length() }),
                Part(EXPORTS, size(exports), oldExports(context).sumOf { it.length() }),
                Part(LINUX, size(linux.rootFolder), leftovers.sumOf { size(it) }),
                Part(AGENTS_WORK, size(linux.workFolder), orphans.sumOf { size(it) }),
                Part(MODELS, size(File(context.filesDir, "app.concat.editor")), 0),
                Part(TEMPORARY, temporary.sumOf { size(it) }, temporary.sumOf { size(it) }),
            ),
        )
    }

    /** Takes away what [measure] counted as spare; how many bytes went. */
    fun clean(context: Context): Long {
        val linux = context.concat.linux
        // A terminal or a chat open may be using the Linux's temporary files.
        val quiet = linux.state.value.sessions.values.none { it.running.value } && !linux.busy
        val going = unusedMedia(context) + oldExports(context) + orphanWork(context) + temporaryFiles(context) +
            (if (quiet) linuxLeftovers(linux) else emptyList())
        var freed = 0L
        for (file in going) {
            val bytes = size(file)
            if (delete(file)) freed += bytes
        }
        Log.i(TAG, "clean: ${going.size} things, ${freed / 1_000_000} MB")
        return freed
    }

    /**
     * After [project] is deleted: the copies of picked files it used that
     * no other project uses, however new. [used] is what it named, read
     * from it before it went ([mediaNamedIn]).
     */
    fun afterDelete(context: Context, used: Set<String>) {
        if (used.isEmpty()) return
        val others = projectFolders(context).map(::text)
        val gone = context.concat.mediaDir.listFiles().orEmpty()
            .filter { it.isFile && it.name in used && others.none { project -> project.contains(it.name) } }
        gone.forEach { it.delete() }
        if (gone.isNotEmpty()) Log.i(TAG, "after delete: ${gone.size} copies, ${gone.sumOf { it.length() } / 1_000_000} MB")
    }

    /** The names of the picked-file copies [project] names. Read before it is deleted. */
    fun mediaNamedIn(context: Context, project: File): Set<String> {
        val words = text(project)
        return context.concat.mediaDir.listFiles().orEmpty().filter { it.isFile && words.contains(it.name) }.map { it.name }.toSet()
    }

    /** Once an export is in the gallery, the ones before it go: the gallery has them. */
    fun afterExport(context: Context, kept: File) {
        exportsDir(context).listFiles().orEmpty().filter { it.isFile && it != kept && it.lastModified() <= kept.lastModified() }.forEach { it.delete() }
    }

    // -- what can go --

    private fun projectFolders(context: Context): List<File> =
        context.concat.projectsDir.listFiles().orEmpty().filter { it.isDirectory }

    private fun exportsDir(context: Context) = File(context.cacheDir, "exports")

    /** Every export but the newest: the newest is still shared from the export's sheet. */
    private fun oldExports(context: Context): List<File> =
        exportsDir(context).listFiles().orEmpty().filter { it.isFile }.sortedByDescending { it.lastModified() }.drop(1)

    /** Copies of picked files more than a day old that no project names. */
    private fun unusedMedia(context: Context): List<File> {
        val projects = projectFolders(context).map(::text)
        val now = System.currentTimeMillis()
        return context.concat.mediaDir.listFiles().orEmpty()
            // A name the project file would have escaped is never taken for unused.
            .filter { it.isFile && now - it.lastModified() > DAY && '"' !in it.name && '\\' !in it.name }
            .filter { file -> projects.none { it.contains(file.name) } }
    }

    /** [project]'s own files (not its previews) as one text, to look for the names of the files it uses. */
    private fun text(project: File): String = buildString {
        project.walkTopDown().onEnter { it == project || it.name != "cache" }.filter { it.isFile && it.length() < 16L shl 20 }
            .forEach { file -> runCatching { append(file.readText()).append('\n') } }
    }

    /** The agents' folders of projects that are no more. */
    private fun orphanWork(context: Context): List<File> {
        val linux = context.concat.linux
        val alive = projectFolders(context).map { Linux.folderName(it.absolutePath) }.toSet() + Linux.folderName(null)
        val now = System.currentTimeMillis()
        return linux.workFolder.listFiles().orEmpty().filter {
            it.isDirectory && it.name != SoundEffect.FOLDER && Regex(".+-[0-9a-f]{4}").matches(it.name) &&
                it.name !in alive && now - it.lastModified() > DAY
        }
    }

    /**
     * What installing left in the Linux: npm's and apt's downloads, old
     * versions of Claude Code beside the one in use, animations' leftovers.
     * Each is downloaded again if it is ever needed.
     */
    private fun linuxLeftovers(linux: Linux): List<File> {
        val system = linux.systemFolder
        if (!system.isDirectory) return emptyList()
        val out = ArrayList<File>()
        fun inside(path: String) = File(system, path).listFiles().orEmpty().toList()
        out += listOf(File(system, "root/.npm/_cacache"), File(system, "root/.npm/_logs")).filter { it.exists() }
        out += inside("var/cache/apt/archives").filter { it.isFile && it.name.endsWith(".deb") }
        out += inside("var/cache/apk").filter { it.isFile }
        out += inside("root/animaciones/out").filter { it.isFile && it.name != "props.json" }
        // Claude Code keeps each version it updates to; the one its link names is the one in use.
        val versions = File(system, "root/.local/share/claude/versions")
        val link = File(system, "root/.local/bin/claude").toPath()
        val current = runCatching { Files.readSymbolicLink(link).fileName.toString() }.getOrNull()
        if (current != null) out += versions.listFiles().orEmpty().filter { it.name != current }
        out += linux.tmpFolder.listFiles().orEmpty().filter { !it.name.endsWith(".pid") }
        return out
    }

    /** The app's own temporary files a day old: covers picked, voices recorded, logs. */
    private fun temporaryFiles(context: Context): List<File> {
        val now = System.currentTimeMillis()
        return context.cacheDir.listFiles().orEmpty().filter { it.name != "exports" && now - it.lastModified() > DAY }
    }

    // -- files --

    /** Bytes under [file], links not followed. */
    fun size(file: File): Long {
        if (Files.isSymbolicLink(file.toPath())) return 0
        if (file.isFile) return file.length()
        return file.listFiles().orEmpty().sumOf { size(it) }
    }

    /** Deletes [file] or folder, never following a link out of it. */
    private fun delete(file: File): Boolean {
        if (!Files.isSymbolicLink(file.toPath()) && file.isDirectory) file.listFiles()?.forEach { delete(it) }
        return file.delete()
    }
}
