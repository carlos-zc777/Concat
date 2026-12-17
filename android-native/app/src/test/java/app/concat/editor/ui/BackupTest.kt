// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui

import app.concat.editor.ui.projects.Backup
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupTest {
    private val root = createTempDirectory("corte").toFile()
    private fun folder(name: String) = File(root, name).apply { mkdirs() }

    @Test
    fun aProjectComesBackWithItsFiles() {
        val media = folder("media")
        val video = File(media, "12-mi \"video\" ñ.mp4").apply { writeBytes(ByteArray(300_000) { (it % 251).toByte() }) }
        val quoted = video.absolutePath.replace("\"", "\\\"")
        val from = folder("from")
        val text = """{"media":{"m1":{"path":"$quoted"},"m2":{"path":"/nowhere/gone.jpg"}},"said":"\/no soy ruta"}"""
        File(from, "project.concat").writeText(text)
        File(from, "apoyo.json").writeText("[]")
        val out = ByteArrayOutputStream()
        val packed = Backup.write(from, out) {}
        assertEquals(listOf("gone.jpg"), packed.missing)

        val (to, place) = folder("to") to folder("place")
        Backup.read(ByteArrayInputStream(out.toByteArray()), to, place) {}
        val back = place.listFiles()!!.single()
        assertArrayEquals(video.readBytes(), back.readBytes())
        val read = File(to, "project.concat").readText()
        assertTrue(read, "\"path\":\"${back.absolutePath}\"" in read)
        assertFalse(read, "corte:" in read)
        assertTrue(File(to, "apoyo.json").isFile)
    }

    @Test
    fun whatIsNoCopyIsRefusedAndWritesNowhereElse() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, text) in listOf("corte.txt" to "corte 1\n", "../fuera.txt" to "x", "media/0-../../fuera.mp4" to "y")) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }
        val place = folder("inner/place")
        assertThrows(IOException::class.java) { Backup.read(ByteArrayInputStream(out.toByteArray()), folder("inner/to"), place) {} }
        assertEquals(emptyList<String>(), place.list()!!.toList())
        assertFalse(root.walk().any { it.name.startsWith("fuera") })
        assertThrows(IOException::class.java) { Backup.read(ByteArrayInputStream("hola".toByteArray()), folder("other"), place) {} }
    }
}
