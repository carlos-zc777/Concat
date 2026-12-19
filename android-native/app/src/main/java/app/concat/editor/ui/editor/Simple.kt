// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui.editor

import android.content.Context
import androidx.compose.runtime.mutableStateOf

/**
 * Simple mode: the editor's bar shows only what a first video needs
 * (cleaning, cutting, subtitles, text, sound, media, Short, publishing),
 * and one more button brings every tool back. It is kept on the phone.
 */
object SimpleMode {
    private const val PREFS = "app.corte.simple"
    private const val KEY = "on"
    /** Read once, then the screens follow it. */
    private val state = mutableStateOf<Boolean?>(null)

    fun isOn(context: Context): Boolean =
        state.value ?: context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false).also { state.value = it }

    fun set(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
        state.value = on
    }
}
