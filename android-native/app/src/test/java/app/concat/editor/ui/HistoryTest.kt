// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui

import app.concat.editor.R
import app.concat.editor.api.ProjectView
import app.concat.editor.ui.editor.madeStep
import app.concat.editor.ui.editor.stepNameRes
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryTest {
    private fun view(made: Long, undo: List<String> = emptyList(), redo: List<String> = emptyList()) = ProjectView.from(
        JSONObject()
            .put("canUndo", undo.isNotEmpty())
            .put("canRedo", redo.isNotEmpty())
            .put("stepsMade", made)
            .put("undoSteps", org.json.JSONArray(undo))
            .put("redoSteps", org.json.JSONArray(redo)),
    )

    @Test
    fun theViewReadsTheStepsTheEngineLists() {
        val read = view(3, listOf("Silencios", "Add title"), listOf("Split clip"))
        assertEquals(3L, read.stepsMade)
        assertEquals(listOf("Silencios", "Add title"), read.undoSteps)
        assertEquals(listOf("Split clip"), read.redoSteps)
    }

    @Test
    fun anOlderEngineWithoutTheListsReadsAsNone() {
        val read = ProjectView.from(JSONObject().put("canUndo", true))
        assertEquals(0L, read.stepsMade)
        assertTrue(read.undoSteps.isEmpty())
        assertTrue(read.redoSteps.isEmpty())
    }

    @Test
    fun onlyAChangeThatMadeAStepIsNamed() {
        assertTrue(madeStep(view(2), view(3)))
        assertTrue(madeStep(null, view(1)))
        assertFalse("an undo makes none", madeStep(view(3), view(3)))
        assertFalse("nothing changed", madeStep(view(0), view(0)))
    }

    @Test
    fun theEnginesNamesReadInTheAppsWordsAndAnUnknownOneAsItCame() {
        assertEquals(R.string.phoneStep_split, stepNameRes("Split clip"))
        assertEquals(R.string.phoneStep_edit, stepNameRes("Edit"))
        assertNull(stepNameRes("Silencios"))
    }
}
