// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui.projects

import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * A whole project in one file: its document, and every video, photo and
 * sound it uses, so it opens on another phone. A zip with `corte.txt` (what
 * it is), the project's own small files, and `media/` with the rest; where
 * the document named a file of this phone it names `corte:media/<n>-<name>`.
 */
object Backup {
    const val EXTENSION = ".corte"
    private const val FACTS = "corte.txt"
    private const val MEDIA = "media/"
    private const val SCHEME = "corte:"
    /** The document, the manifest, and what Corte keeps beside them. */
    private val OWN = listOf("project.concat", "concat.json", "apoyo.json", ".concat-thumb.png", ".concat-card.json")
    /** Those of [OWN] that name files. */
    private val NAMES = setOf("project.concat", "concat.json")
    private val PATH = Regex("\"(/(?:[^\"\\\\\\n]|\\\\.)+)\"")

    /** What a project came to: the files left out because they are not on this phone. */
    data class Packed(val missing: List<String>)

    /** The project in [folder] into [out], telling how far it is. The document must have been saved. */
    fun write(folder: File, out: OutputStream, progress: (Float) -> Unit): Packed {
        val texts = OWN.map { File(folder, it) }.filter { it.isFile }
        if (texts.none { it.name == "project.concat" }) throw IOException("there is no project in ${folder.name}")
        val named = texts.filter { it.name in NAMES }.flatMap { file -> PATH.findAll(file.readText()).map { it.groupValues[1] } }.distinct()
        val files = LinkedHashMap<String, File>()
        val missing = ArrayList<String>()
        for (path in named) {
            val file = File(plain(path))
            if (file.isFile) files[path] = file else if (file.extension.isNotEmpty() && !file.isDirectory) missing += file.name
        }
        val entries = files.entries.withIndex().associate { (index, entry) -> entry.key to "$MEDIA$index-${safe(entry.value.name)}" }
        val total = (files.values.sumOf { it.length() } * 2).coerceAtLeast(1)
        var done = 0L
        ZipOutputStream(out.buffered(1 shl 16)).use { zip ->
            zip.putNextEntry(ZipEntry(FACTS))
            zip.write("corte 1\n".toByteArray())
            zip.closeEntry()
            for (file in texts) {
                zip.putNextEntry(ZipEntry(file.name))
                if (file.name in NAMES) {
                    val text = PATH.replace(file.readText()) { match -> entries[match.groupValues[1]]?.let { "\"$SCHEME$it\"" } ?: match.value }
                    zip.write(text.toByteArray())
                } else {
                    file.inputStream().use { it.copyTo(zip) }
                }
                zip.closeEntry()
            }
            // Videos and photos are packed already: kept as they are. Not a
            // lower level for the same deflater: Android 11 wrote a file that
            // way that could not be opened. Kept, an entry says its size and
            // sum first, so each file is read twice.
            val buffer = ByteArray(1 shl 18)
            fun pass(file: File, take: (Int) -> Unit) = file.inputStream().use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    take(read)
                    done += read
                    progress((done.toDouble() / total).toFloat().coerceAtMost(1f))
                }
            }
            for ((path, file) in files) {
                val sum = CRC32()
                var size = 0L
                pass(file) { read -> sum.update(buffer, 0, read); size += read }
                zip.putNextEntry(ZipEntry(entries.getValue(path)).apply { method = ZipEntry.STORED; this.size = size; compressedSize = size; crc = sum.value })
                pass(file) { read -> zip.write(buffer, 0, read) }
                zip.closeEntry()
            }
        }
        return Packed(missing)
    }

    /**
     * What [input] holds: the project into [folder], new and empty, and its
     * files into [media]. Only what [write] makes is taken, each where it
     * belongs, whatever the names in the file say.
     */
    fun read(input: InputStream, folder: File, media: File, progress: (Long) -> Unit) {
        val placed = HashMap<String, File>()
        var known = false
        var done = 0L
        try {
            ZipInputStream(input.buffered(1 shl 16)).use { zip ->
                val body = object : FilterInputStream(zip) {
                    override fun close() = Unit
                }
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = entry.name
                    when {
                        name == FACTS -> known = body.readBytes().decodeToString().startsWith("corte ")
                        !known -> throw IOException("not a copy made by Corte")
                        name in OWN -> File(folder, name).outputStream().use { body.copyTo(it) }
                        name.startsWith(MEDIA) -> {
                            val target = File(media, "${System.currentTimeMillis()}-${placed.size}-${safe(name.removePrefix(MEDIA).substringAfter('-'))}")
                            placed[name] = target
                            target.outputStream().use { out ->
                                val buffer = ByteArray(1 shl 18)
                                while (true) {
                                    val read = body.read(buffer)
                                    if (read < 0) break
                                    out.write(buffer, 0, read)
                                    done += read
                                    progress(done)
                                }
                            }
                        }
                    }
                }
            }
            if (!known || !File(folder, "project.concat").isFile) throw IOException("not a copy made by Corte")
            val names = Regex("\"$SCHEME(media/[^\"\\\\]+)\"")
            for (file in OWN.filter { it in NAMES }.map { File(folder, it) }.filter { it.isFile }) {
                file.writeText(names.replace(file.readText()) { match -> "\"${placed[match.groupValues[1]]?.absolutePath ?: match.groupValues[1]}\"" })
            }
        } catch (error: Exception) {
            placed.values.forEach { it.delete() }
            throw error
        }
    }

    /** A name that is a name and nothing else: no folders, quotes or odd characters. */
    private fun safe(name: String): String =
        name.substringAfterLast('/').replace(Regex("[^\\p{L}\\p{N} ._()-]"), "_").trim('.', ' ').takeLast(90).ifEmpty { "archivo" }

    /** A path as it is written in JSON, read back. */
    private fun plain(text: String): String = Regex("\\\\(u[0-9a-fA-F]{4}|.)").replace(text) { match ->
        val code = match.groupValues[1]
        when {
            code.length == 5 -> code.drop(1).toInt(16).toChar().toString()
            code == "n" -> "\n"
            code == "t" -> "\t"
            else -> code
        }
    }
}
