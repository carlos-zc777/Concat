// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui

import app.concat.editor.ui.editor.CleanStep
import app.concat.editor.ui.editor.Recipe
import app.concat.editor.ui.editor.Recipes
import app.concat.editor.ui.editor.ZoomStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecipesTest {
    @Test
    fun aRecipeComesBackAsItWasSaved() {
        val shorts = Recipe("Mis shorts", setOf(CleanStep.Pauses, CleanStep.Fillers), ZoomStyle.Soft, emojis = true, bar = true)
        val plain = Recipe("Solo limpiar", setOf(CleanStep.Voice))
        assertEquals(listOf(shorts, plain), Recipes.read(Recipes.write(listOf(shorts, plain))))
    }

    @Test
    fun theSameNameReplacesTheRecipeInItsPlace() {
        val a = Recipe("A", setOf(CleanStep.Pauses))
        val b = Recipe("B", setOf(CleanStep.Voice))
        val again = Recipe("a", setOf(CleanStep.Colour), bar = true)
        assertEquals(listOf(again, b), Recipes.with(listOf(a, b), again))
        assertEquals(listOf(a, b, Recipe("C", emptySet())), Recipes.with(listOf(a, b), Recipe("C", emptySet())))
    }

    @Test
    fun whatDoesNotReadIsLeftOut() {
        assertTrue(Recipes.read(null).isEmpty())
        assertTrue(Recipes.read("no es json").isEmpty())
        val read = Recipes.read("""[{"name":"X","clean":["Pauses","Teleport"],"zoom":"Wobble"},{"name":"  "},{"clean":[]}]""")
        assertEquals(listOf(Recipe("X", setOf(CleanStep.Pauses))), read)
    }
}
