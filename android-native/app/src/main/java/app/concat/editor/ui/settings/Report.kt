// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui.settings

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import app.concat.editor.R
import java.io.File

/**
 * A problem report: what the person says happened, what phone and build it
 * was, and the end of this run's log, with every file name, folder, link
 * and address taken out, so nothing of theirs goes with it. It goes through
 * the phone's share sheet, to whoever the person picks; Corte sends nothing
 * by itself.
 */
object Report {
    /** How much of the log goes: its end, where the problem is. */
    const val LOG_LINES = 400

    private val PATH = Regex("""(?:/(?:storage|sdcard|data|mnt|tmp|root|home|system/fonts)(?:/[^\s"',;:)\]}>]+)+)""")
    private val URI = Regex("""\b(?:content|file|https?)://[^\s"'<>)\]}]+""")
    private val EMAIL = Regex("""[\w.+-]+@[\w-]+(?:\.[\w-]+)+""")
    /** A path in quotes may have spaces in it: all of it goes. */
    private val QUOTED = Regex("""(["'])/[^"'\n]+\1""")
    /** What is left of a name with spaces: the last word and its kind. */
    private val FILE = Regex("""[^\s"'/<>]+\.(mp4|mov|mkv|webm|avi|3gp|png|jpe?g|webp|gif|heic|wav|mp3|m4a|aac|ogg|opus|flac|concat|corte|srt|vtt)\b""", RegexOption.IGNORE_CASE)
    private val EXTENSION = Regex("""\.([A-Za-z0-9]{1,5})$""")

    /** [text] with paths, links and e-mail addresses put out of sight; a file keeps only its kind. */
    fun scrub(text: String): String = text
        .replace(URI) { "<enlace>" }
        .replace(QUOTED) { match -> match.groupValues[1] + hidden(match.value.drop(1).dropLast(1)) + match.groupValues[1] }
        .replace(PATH) { match -> hidden(match.value) }
        .replace(FILE) { match -> "<archivo .${match.groupValues[1].lowercase()}>" }
        .replace(EMAIL) { "<correo>" }

    private fun hidden(path: String): String =
        EXTENSION.find(path)?.let { "<archivo .${it.groupValues[1].lowercase()}>" } ?: "<carpeta>"

    /** The whole report as text. */
    fun body(said: String, details: List<String>, log: List<String>): String = buildString {
        appendLine("Corte · reporte de un problema")
        appendLine()
        appendLine("Qué pasó:")
        appendLine(scrub(said.trim()).ifEmpty { "(sin descripción)" })
        appendLine()
        appendLine("Teléfono y versión:")
        for (line in details) appendLine(line)
        appendLine()
        if (log.isEmpty()) {
            appendLine("Sin registro.")
        } else {
            appendLine("Final del registro (${log.size} líneas, sin nombres de archivo):")
            for (line in log) appendLine(scrub(line))
        }
    }

    /** The newest log's last [LOG_LINES] lines, or none. */
    fun latestLog(context: Context): List<String> {
        val folder = File(context.filesDir, "app.concat.editor/logs")
        val newest = folder.listFiles { file -> file.isFile && file.name.endsWith(".log") }?.maxByOrNull { it.lastModified() } ?: return emptyList()
        return runCatching { newest.readLines().takeLast(LOG_LINES) }.getOrDefault(emptyList())
    }

    /** Writes the report and opens the share sheet with it. */
    fun share(context: Context, said: String, details: List<String>) {
        val folder = File(context.cacheDir, "reports").apply { mkdirs() }
        val file = File(folder, "reporte-corte.txt")
        val text = body(said, details, latestLog(context))
        file.writeText(text)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.phoneReport_subject))
            .putExtra(Intent.EXTRA_TEXT, scrub(said.trim()))
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(file.name, uri)
        context.startActivity(Intent.createChooser(send, context.getString(R.string.phoneReport_title)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
