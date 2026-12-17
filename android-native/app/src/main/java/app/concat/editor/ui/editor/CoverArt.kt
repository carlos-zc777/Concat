// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui.editor

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import java.io.File

/** A cover with its title written on it, as a picture: the title large, white on a dark edge, in the lower part where no face is. */
object CoverArt {
    /** What the files made here begin with; the picture without its title is kept beside each. */
    private const val MARK = "portada-"
    private const val PLAIN = "-sola.png"

    /** The picture under the title of [cover], when it was made here. */
    fun plain(cover: File): File? =
        File(cover.parentFile, cover.name.removeSuffix(".png") + PLAIN).takeIf { cover.name.startsWith(MARK) && it.isFile }

    /** [picture] with [title] on it, in [folder]; the cover's file. */
    fun write(picture: File, title: String, folder: File): File {
        val target = File(folder, "$MARK${System.currentTimeMillis()}.png")
        picture.copyTo(File(folder, target.name.removeSuffix(".png") + PLAIN), overwrite = true)
        val source = BitmapFactory.decodeFile(picture.absolutePath) ?: error("the cover did not open")
        val image = source.copy(Bitmap.Config.ARGB_8888, true)
        source.recycle()
        draw(Canvas(image), title.trim(), image.width, image.height)
        target.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
        return target
    }

    private fun draw(canvas: Canvas, title: String, width: Int, height: Int) {
        val room = (width * 0.88f).toInt()
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-black", Typeface.BOLD) }
        fun laid() = StaticLayout.Builder.obtain(title, 0, title.length, paint, room)
            .setAlignment(Layout.Alignment.ALIGN_CENTER).setLineSpacing(0f, 0.95f).setIncludePad(false).build()
        // As large as three lines and a third of the picture allow, no word broken.
        var size = minOf(width, height) * 0.17f
        val words = title.split(Regex("\\s+"))
        while (size > 12f) {
            paint.textSize = size
            val layout = laid()
            if (layout.lineCount <= 3 && layout.height <= height * 0.36f && words.all { paint.measureText(it) <= room }) break
            size *= 0.94f
        }
        val layout = laid()
        canvas.save()
        canvas.translate((width - room) / 2f, height * 0.93f - layout.height - height * (if (height > width) 0.12f else 0f))
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = size * 0.2f
        paint.strokeJoin = Paint.Join.ROUND
        paint.color = Color.BLACK
        layout.draw(canvas)
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        layout.draw(canvas)
        canvas.restore()
    }

    /** [file] into the phone's gallery, in Pictures/Corte. */
    fun publish(context: Context, file: File) {
        val modern = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, file.name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            if (modern) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Corte")
            } else {
                @Suppress("DEPRECATION")
                val folder = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "Corte").apply { mkdirs() }
                @Suppress("DEPRECATION")
                put(MediaStore.Images.Media.DATA, File(folder, file.name).absolutePath)
            }
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("the gallery made no entry")
        try {
            resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } } ?: error("the gallery would not open the entry")
        } catch (error: Exception) {
            resolver.delete(uri, null, null)
            throw error
        }
    }
}
