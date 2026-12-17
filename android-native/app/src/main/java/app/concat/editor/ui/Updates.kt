// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui

import android.content.Context
import androidx.core.content.edit
import app.concat.editor.BuildConfig
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** A version newer than this one: its number, what is new in it, and the page to download it from. */
data class NewVersion(val version: String, val notes: String, val page: String)

/**
 * Whether there is a newer Corte, asked of its page on GitHub once a day at
 * most. Nothing is sent but the question, and nothing is installed by
 * itself: the person is taken to the page.
 */
object Updates {
    private const val LATEST = "https://api.github.com/repos/carlos-zc777/Concat/releases/latest"
    /** Only a page of this project is ever opened, whatever the answer says. */
    private const val PAGES = "https://github.com/carlos-zc777/Concat/releases/"
    private const val DAY = 24 * 60 * 60 * 1000L

    private fun prefs(context: Context) = context.getSharedPreferences("app.corte.updates", Context.MODE_PRIVATE)

    fun wanted(context: Context) = prefs(context).getBoolean("wanted", true)
    fun setWanted(context: Context, on: Boolean) = prefs(context).edit { putBoolean("wanted", on) }

    /** This version is known of: not told of again. */
    fun leave(context: Context, version: String) = prefs(context).edit { putString("left", version) }

    /** The newer version, if it is time to ask and there is one the person has not left. */
    suspend fun daily(context: Context): NewVersion? {
        val kept = prefs(context)
        if (!wanted(context) || System.currentTimeMillis() - kept.getLong("asked", 0) < DAY) return null
        val found = runCatching { ask() }.getOrNull()
        kept.edit { putLong("asked", System.currentTimeMillis()) }
        return found?.takeIf { it.version != kept.getString("left", null) }
    }

    /** The newer version now; null when this is the newest. No network is an exception. */
    suspend fun ask(): NewVersion? = withContext(Dispatchers.IO) {
        val connection = URL(LATEST).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("User-Agent", "Corte")
            // No version published yet.
            if (connection.responseCode == 404) return@withContext null
            check(connection.responseCode == 200) { "GitHub: ${connection.responseCode}" }
            read(connection.inputStream.bufferedReader().use { it.readText() }, BuildConfig.VERSION_NAME)
        } finally {
            connection.disconnect()
        }
    }

    internal fun read(answer: String, current: String): NewVersion? {
        val release = JSONObject(answer)
        val version = release.optString("tag_name").removePrefix("corte-").removePrefix("v").trim()
        if (!newer(version, current)) return null
        val page = release.optString("html_url").takeIf { it.startsWith(PAGES) } ?: (PAGES + "latest")
        return NewVersion(version, release.optString("body").trim().take(1200), page)
    }

    /** "1.10" is newer than "1.9.2", and "1.9.1" than "1.9". */
    internal fun newer(version: String, than: String): Boolean {
        fun parts(text: String): List<Int>? = text.split('.').map { it.toIntOrNull() }.takeIf { null !in it }?.filterNotNull()
        val (a, b) = (parts(version) ?: return false) to (parts(than) ?: return false)
        for (index in 0 until maxOf(a.size, b.size)) {
            val (x, y) = (a.getOrNull(index) ?: 0) to (b.getOrNull(index) ?: 0)
            if (x != y) return x > y
        }
        return false
    }
}
