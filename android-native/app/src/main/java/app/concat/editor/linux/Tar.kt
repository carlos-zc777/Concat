// SPDX-License-Identifier: Apache-2.0
// From Kai (https://github.com/SimonSchubert/Kai), Copyright Simon Schubert,
// Apache License 2.0; changed for Corte. See THIRD_PARTY_NOTICES.md.

package app.concat.editor.linux

import java.io.BufferedInputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Paths
import org.tukaani.xz.XZInputStream

/** Unpacks a Linux system's `.tar.xz` into a folder of the app's. */
internal object Tar {
    private const val BLOCK = 512

    fun extract(archive: File, target: File, stopped: () -> Boolean) {
        target.mkdirs()
        XZInputStream(BufferedInputStream(FileInputStream(archive), 1 shl 16)).use { unpack(it, target, stopped) }
        // A folder the image ships read-only could not be written by apt.
        target.walkTopDown().onEnter { !Files.isSymbolicLink(it.toPath()) }.forEach {
            if (it.isDirectory && !it.canWrite()) it.setWritable(true, true)
        }
    }

    private fun unpack(input: InputStream, target: File, stopped: () -> Boolean) {
        val header = ByteArray(BLOCK)
        val buffer = ByteArray(1 shl 16)
        val root = target.canonicalPath
        // A name too long for the header comes in an entry of its own before it.
        var longName: String? = null
        var longLink: String? = null
        while (true) {
            if (stopped()) return
            if (!fill(input, header)) return
            val short = text(header, 0, 100)
            if (short.isEmpty() && header.all { it == 0.toByte() }) return
            val size = number(header, 124, 12)
            val mode = number(header, 100, 8).toInt()
            val type = header[156].toInt().toChar()
            if (type == 'L' || type == 'K' || type == 'x' || type == 'g') {
                val body = ByteArray(size.toInt())
                var at = 0
                while (at < body.size) {
                    val read = input.read(body, at, body.size - at)
                    if (read < 0) throw EOFException("the archive is cut short")
                    at += read
                }
                skip(input, padding(size))
                when (type) {
                    'L' -> longName = String(body, Charsets.UTF_8).trimEnd('\u0000')
                    'K' -> longLink = String(body, Charsets.UTF_8).trimEnd('\u0000')
                    'x' -> for ((key, value) in pax(body)) {
                        if (key == "path") longName = value
                        if (key == "linkpath") longLink = value
                    }
                }
                continue
            }
            val prefix = text(header, 345, 155)
            val magic = text(header, 257, 6)
            val name = longName ?: if (prefix.isNotEmpty() && magic.startsWith("ustar")) "$prefix/$short" else short
            val link = longLink ?: text(header, 157, 100)
            longName = null
            longLink = null
            val out = File(target, name)
            // Nothing lands outside the folder, whatever the archive says.
            val parent = out.parentFile ?: target
            val inside = runCatching { parent.canonicalPath }.getOrDefault("").let { it == root || it.startsWith("$root/") }
            if (!inside || name.split('/').any { it == ".." }) {
                skip(input, size + padding(size))
                continue
            }
            when (type) {
                '0', '\u0000', '7' -> {
                    parent.mkdirs()
                    Files.deleteIfExists(out.toPath())
                    FileOutputStream(out).use { file ->
                        var left = size
                        while (left > 0) {
                            val read = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                            if (read < 0) throw EOFException("the archive is cut short")
                            file.write(buffer, 0, read)
                            left -= read
                        }
                    }
                    if (mode and 0b001_001_001 != 0) out.setExecutable(true, false)
                    skip(input, padding(size))
                }
                '5' -> {
                    out.mkdirs()
                    skip(input, size + padding(size))
                }
                '2' -> {
                    parent.mkdirs()
                    if (!Files.isDirectory(out.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                        Files.deleteIfExists(out.toPath())
                        Files.createSymbolicLink(out.toPath(), Paths.get(link))
                    }
                }
                '1' -> {
                    // Android lets no app make hard links: a copy.
                    val source = File(target, link)
                    parent.mkdirs()
                    if (Files.isSymbolicLink(source.toPath())) {
                        Files.deleteIfExists(out.toPath())
                        Files.createSymbolicLink(out.toPath(), Files.readSymbolicLink(source.toPath()))
                    } else if (source.isFile) {
                        source.copyTo(out, overwrite = true)
                        if (source.canExecute()) out.setExecutable(true, false)
                    }
                }
                else -> skip(input, size + padding(size))
            }
        }
    }

    private fun pax(body: ByteArray): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        var at = 0
        while (at < body.size) {
            val space = (at until body.size).firstOrNull { body[it] == ' '.code.toByte() } ?: break
            val length = String(body, at, space - at, Charsets.US_ASCII).trim().toIntOrNull() ?: break
            if (length <= 0 || at + length > body.size) break
            val record = String(body, space + 1, at + length - space - 2, Charsets.UTF_8)
            record.indexOf('=').takeIf { it > 0 }?.let { out += record.substring(0, it) to record.substring(it + 1) }
            at += length
        }
        return out
    }

    private fun text(header: ByteArray, from: Int, length: Int): String {
        val end = (from until from + length).firstOrNull { header[it] == 0.toByte() } ?: (from + length)
        return String(header, from, end - from, Charsets.UTF_8)
    }

    private fun number(header: ByteArray, from: Int, length: Int): Long =
        text(header, from, length).trim().ifEmpty { "0" }.toLongOrNull(8) ?: 0L

    private fun padding(size: Long): Long = (BLOCK - size % BLOCK) % BLOCK

    private fun fill(input: InputStream, into: ByteArray): Boolean {
        var at = 0
        while (at < into.size) {
            val read = input.read(into, at, into.size - at)
            if (read < 0) return false
            at += read
        }
        return true
    }

    private fun skip(input: InputStream, count: Long) {
        var left = count
        val sink = ByteArray(1 shl 13)
        while (left > 0) {
            val read = input.read(sink, 0, minOf(left, sink.size.toLong()).toInt())
            if (read < 0) return
            left -= read
        }
    }
}
