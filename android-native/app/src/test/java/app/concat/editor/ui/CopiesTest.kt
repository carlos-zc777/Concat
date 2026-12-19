// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui

import app.concat.editor.ui.projects.Copies
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CopiesTest {
    private val home = Files.createTempDirectory("copies").toFile()
    private val root = File(home, "copias")
    private val project = File(home, "Mi video").apply {
        mkdirs()
        File(this, "project.concat").writeText("uno")
        File(this, "concat.json").writeText("{}")
        File(this, "big.mp4").writeBytes(ByteArray(1000))
    }

    @Test
    fun a_copy_keeps_the_document_and_not_the_videos() {
        val copy = assertNotNullAnd(Copies.keep(root, project, now = 10))
        assertEquals("uno", File(copy.folder, "project.concat").readText())
        assertTrue(File(copy.folder, "concat.json").isFile)
        assertFalse(File(copy.folder, "big.mp4").exists())
    }

    @Test
    fun nothing_changed_makes_no_new_copy() {
        Copies.keep(root, project, now = 10)
        assertNull(Copies.keep(root, project, now = 20))
        File(project, "project.concat").writeText("dos")
        assertNotNull(Copies.keep(root, project, now = 30))
        assertEquals(listOf(30L, 10L), Copies.of(root, project).map { it.at })
    }

    @Test
    fun only_the_newest_are_kept() {
        for (n in 1..(Copies.KEPT + 3)) {
            File(project, "project.concat").writeText("v$n")
            Copies.keep(root, project, now = n * 100L)
        }
        val left = Copies.of(root, project)
        assertEquals(Copies.KEPT, left.size)
        assertEquals((Copies.KEPT + 3) * 100L, left.first().at)
    }

    @Test
    fun going_back_keeps_what_it_was_so_that_too_can_be_undone() {
        Copies.keep(root, project, now = 10)
        File(project, "project.concat").writeText("roto")
        val old = Copies.of(root, project).single()
        Copies.restore(root, project, old, now = 50)
        assertEquals("uno", File(project, "project.concat").readText())
        val copies = Copies.of(root, project)
        assertEquals("roto", File(copies.first().folder, "project.concat").readText())
        assertTrue(File(project, "big.mp4").isFile)
    }

    @Test
    fun a_folder_with_no_project_is_not_copied_and_forget_drops_all() {
        val empty = File(home, "vacio").apply { mkdirs() }
        assertNull(Copies.keep(root, empty))
        Copies.keep(root, project, now = 10)
        Copies.forget(root, project)
        assertTrue(Copies.of(root, project).isEmpty())
    }

    private fun assertNotNullAnd(copy: Copies.Copy?): Copies.Copy {
        assertNotNull(copy)
        return copy!!
    }
}
