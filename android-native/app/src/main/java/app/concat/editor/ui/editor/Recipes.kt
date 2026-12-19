// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui.editor

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * A recipe: what someone does to every video, saved under a name so one
 * tap does it all: the cleaning steps, then a zoom, emojis and a progress
 * bar if it asks for them.
 */
data class Recipe(
    val name: String,
    val clean: Set<CleanStep>,
    val zoom: ZoomStyle? = null,
    val emojis: Boolean = false,
    val bar: Boolean = false,
) {
    fun json(): JSONObject = JSONObject()
        .put("name", name)
        .put("clean", JSONArray(clean.map { it.name }))
        .put("zoom", zoom?.name ?: JSONObject.NULL)
        .put("emojis", emojis)
        .put("bar", bar)

    companion object {
        /** A recipe as it was saved; a step this build does not know is left out. */
        fun from(json: JSONObject): Recipe? {
            val name = json.optString("name").trim().ifEmpty { return null }
            val steps = json.optJSONArray("clean") ?: JSONArray()
            val clean = (0 until steps.length()).mapNotNull { i -> CleanStep.entries.firstOrNull { it.name == steps.optString(i) } }.toSet()
            val zoom = json.optString("zoom").let { saved -> ZoomStyle.entries.firstOrNull { it.name == saved } }
            return Recipe(name, clean, zoom, json.optBoolean("emojis"), json.optBoolean("bar"))
        }
    }
}

/** The recipes, kept on this phone; a name saved again replaces the one before. */
object Recipes {
    private const val FILE = "app.corte.recipes"
    private const val KEY = "list"

    /** Recipes from what was saved, a broken entry skipped. */
    fun read(text: String?): List<Recipe> {
        if (text.isNullOrBlank()) return emptyList()
        val list = runCatching { JSONArray(text) }.getOrNull() ?: return emptyList()
        return (0 until list.length()).mapNotNull { i -> list.optJSONObject(i)?.let(Recipe::from) }
    }

    /** [recipes] with [recipe] in: last, or in the place of the one with its name. */
    fun with(recipes: List<Recipe>, recipe: Recipe): List<Recipe> {
        val at = recipes.indexOfFirst { it.name.equals(recipe.name, ignoreCase = true) }
        return if (at < 0) recipes + recipe else recipes.toMutableList().also { it[at] = recipe }
    }

    fun write(recipes: List<Recipe>): String = JSONArray(recipes.map { it.json() }).toString()

    fun load(context: Context): List<Recipe> =
        read(context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY, null))

    fun save(context: Context, recipes: List<Recipe>) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY, write(recipes)).apply()
    }
}
