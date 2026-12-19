// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui

import app.concat.editor.ui.settings.Report
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportTest {
    @Test
    fun paths_keep_only_the_kind_of_file() {
        assertEquals("opened <archivo .mp4> fine", Report.scrub("opened /storage/emulated/0/DCIM/boda_ana.mp4 fine"))
        assertEquals("in <carpeta>", Report.scrub("in /data/user/0/app.corte/files/projects/Mi_proyecto"))
    }

    @Test
    fun a_quoted_path_with_spaces_goes_whole() {
        val said = Report.scrub("could not open \"/storage/emulated/0/Movies/Viaje con Ana/final.mov\": gone")
        assertEquals("could not open \"<archivo .mov>\": gone", said)
    }

    @Test
    fun links_addresses_and_loose_file_names_go_too() {
        val said = Report.scrub("send to ana.perez@mail.com from content://media/external/42 the clip cumple ana.MP4")
        assertFalse(said.contains("ana.perez"))
        assertFalse(said.contains("content://"))
        assertFalse(said.contains("ana.MP4"))
        assertTrue(said.contains("<archivo .mp4>"))
    }

    @Test
    fun the_report_says_what_happened_then_the_phone_then_the_log() {
        val body = Report.body("Se cerró al exportar", listOf("Corte 2.6", "Pixel 7, Android 15"), listOf("E export failed at /sdcard/x.mp4"))
        val what = body.indexOf("Se cerró al exportar")
        val phone = body.indexOf("Pixel 7")
        val log = body.indexOf("export failed at <archivo .mp4>")
        assertTrue(what in 0 until phone)
        assertTrue(phone < log)
    }

    @Test
    fun an_empty_report_still_says_so() {
        val body = Report.body("  ", emptyList(), emptyList())
        assertTrue(body.contains("(sin descripción)"))
        assertTrue(body.contains("Sin registro."))
    }
}
