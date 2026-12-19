// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui.editor

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.concat.editor.R
import app.concat.editor.concat
import app.concat.editor.ui.components.AccentButton
import app.concat.editor.ui.components.GhostButton
import app.concat.editor.ui.components.PanelLabel
import app.concat.editor.ui.theme.ConcatColors
import app.concat.editor.ui.theme.ConcatType
import app.concat.editor.ui.theme.Spacing
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** A photo of a free bank: a small picture to choose by, the big one to use, and who took it. */
data class StockPhoto(val id: Long, val thumb: String, val full: String, val by: String, val page: String)

/**
 * Pexels (pexels.com), whose photos are free to use in a video, credit
 * welcome but not required. Each person asks for their own free key, once,
 * and it stays on their phone: Corte carries none.
 */
object Pexels {
    private const val PREFS = "app.corte.stock"
    private const val KEY = "pexels"
    const val SIGN_UP = "https://www.pexels.com/api/"

    fun key(context: Context): String? = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)?.takeIf { it.isNotBlank() }

    fun setKey(context: Context, key: String?) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, key?.trim()).apply()

    /** The words of [what] worth searching by: the first few, without the small ones. */
    internal fun queryOf(what: String): String =
        what.split(Regex("[\\s,.;:]+")).filter { it.length > 2 }.take(5).joinToString(" ")

    /** Up to six photos for [query], tall or wide as the video is. Off the main thread. */
    fun search(key: String, query: String, tall: Boolean, language: String): List<StockPhoto> {
        val address = "https://api.pexels.com/v1/search?per_page=6&query=" + URLEncoder.encode(query, "UTF-8") +
            "&orientation=" + (if (tall) "portrait" else "landscape") + "&locale=" + (if (language == "en") "en-US" else "es-ES")
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 20_000
        connection.setRequestProperty("Authorization", key)
        try {
            when (connection.responseCode) {
                200 -> Unit
                401, 403 -> throw IllegalStateException("key")
                else -> throw IllegalStateException("HTTP ${connection.responseCode}")
            }
            val reply = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
            val photos = reply.optJSONArray("photos") ?: return emptyList()
            return (0 until photos.length()).mapNotNull { photos.optJSONObject(it) }.mapNotNull { photo ->
                val src = photo.optJSONObject("src") ?: return@mapNotNull null
                StockPhoto(
                    photo.optLong("id"), src.optString("medium"),
                    src.optString(if (tall) "portrait" else "landscape").ifBlank { src.optString("large2x") },
                    photo.optString("photographer"), photo.optString("url"),
                )
            }
        } finally {
            connection.disconnect()
        }
    }

    fun bytes(address: String): ByteArray {
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        try {
            if (connection.responseCode != 200) throw IllegalStateException("HTTP ${connection.responseCode}")
            return connection.inputStream.use { it.readBytes() }
        } finally {
            connection.disconnect()
        }
    }

    /** [photo] saved where picked files go, named after who took it. */
    fun save(context: Context, photo: StockPhoto): File {
        val who = photo.by.replace(Regex("[^A-Za-z0-9]+"), "-").trim('-').take(30).ifEmpty { "pexels" }
        val file = File(context.concat.mediaDir, "${System.currentTimeMillis()}-pexels-${photo.id}-$who.jpg")
        file.writeBytes(bytes(photo.full))
        return file
    }
}

/**
 * Photos from the internet for one picture wanted: searched by what it
 * should show, six to choose from; the one chosen lands in its place. With
 * no key yet, how to get one.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StockSheet(one: Wanted, tall: Boolean, onChosen: (File) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var key by remember { mutableStateOf(Pexels.key(context)) }
    var typed by remember { mutableStateOf("") }
    var query by remember { mutableStateOf(Pexels.queryOf(one.what)) }
    var asked by remember { mutableStateOf(0) }
    var photos by remember { mutableStateOf<List<Pair<StockPhoto, Bitmap?>>?>(null) }
    var trouble by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val language = context.resources.configuration.locales[0].language
    val noKey = stringResource(R.string.phoneStock_badKey)
    val failed = stringResource(R.string.phoneStock_failed)
    LaunchedEffect(key, asked) {
        val now = key ?: return@LaunchedEffect
        photos = null
        trouble = null
        try {
            val found = withContext(Dispatchers.IO) { Pexels.search(now, query, tall, language) }
            photos = withContext(Dispatchers.IO) {
                found.map { photo -> photo to runCatching { Pexels.bytes(photo.thumb).let { BitmapFactory.decodeByteArray(it, 0, it.size) } }.getOrNull() }
            }
        } catch (error: Exception) {
            trouble = if (error.message == "key") noKey else failed
            if (error.message == "key") {
                Pexels.setKey(context, null)
                key = null
            }
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(16.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            Text(stringResource(R.string.phoneStock_title), style = ConcatType.heading, color = ConcatColors.fg)
            Text(one.what, style = ConcatType.label, color = ConcatColors.fgMuted)
            trouble?.let { Text(it, style = ConcatType.label, color = ConcatColors.warn) }
            if (key == null) {
                PanelLabel(stringResource(R.string.phoneStock_keyExplain))
                GhostButton(stringResource(R.string.phoneStock_getKey), onClick = {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Pexels.SIGN_UP))) }
                }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(typed, { typed = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.phoneStock_key)) }, singleLine = true)
                AccentButton(stringResource(R.string.phoneStock_saveKey), onClick = {
                    Pexels.setKey(context, typed)
                    key = Pexels.key(context)
                }, enabled = typed.isNotBlank(), modifier = Modifier.fillMaxWidth())
                return@Column
            }
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.phoneStock_search)) }, singleLine = true)
            GhostButton(stringResource(R.string.phoneStock_searchAgain), onClick = { asked++ }, enabled = query.isNotBlank(), modifier = Modifier.fillMaxWidth())
            val found = photos
            when {
                saving -> PanelLabel(stringResource(R.string.phoneStock_saving))
                found == null && trouble == null -> PanelLabel(stringResource(R.string.phoneStock_searching))
                found != null && found.isEmpty() -> PanelLabel(stringResource(R.string.phoneStock_none))
                found != null -> for (row in found.chunked(3)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        for ((photo, picture) in row) {
                            Column(Modifier.weight(1f)) {
                                val shape = Modifier.fillMaxWidth().aspectRatio(if (tall) 9f / 16f else 16f / 9f).clip(RoundedCornerShape(8.dp))
                                    .clickable(enabled = !saving) {
                                        saving = true
                                        Thread {
                                            val file = runCatching { Pexels.save(context, photo) }.getOrNull()
                                            android.os.Handler(android.os.Looper.getMainLooper()).post {
                                                saving = false
                                                if (file != null) onChosen(file) else trouble = failed
                                            }
                                        }.start()
                                    }
                                if (picture != null) Image(picture.asImageBitmap(), photo.by, shape, contentScale = ContentScale.Crop)
                                else Text("…", modifier = shape)
                                Text(photo.by, style = ConcatType.label, color = ConcatColors.fgMuted, maxLines = 1)
                            }
                        }
                        repeat(3 - row.size) { Column(Modifier.weight(1f)) {} }
                    }
                }
            }
            Text(stringResource(R.string.phoneStock_credit), style = ConcatType.label, color = ConcatColors.fgMuted)
        }
    }
}
