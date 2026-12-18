package app.telepronto

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class VideoItem(val uri: Uri, val name: String, val durationMs: Long, val size: Long, val added: Long, val audio: Boolean)

/** Guarda y lista los videos de Telepronto en la galería (Movies/Telepronto). */
object Gallery {
    private const val FOLDER = "Movies/Telepronto"
    private const val AUDIO_FOLDER = "Music/Telepronto"

    private fun base(audio: Boolean) =
        if (audio) MediaStore.Audio.Media.EXTERNAL_CONTENT_URI else MediaStore.Video.Media.EXTERNAL_CONTENT_URI

    fun save(ctx: Context, file: File, suffix: String = "", audio: Boolean = false): Uri? = try {
        val name = "Telepronto_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + suffix
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, if (audio) "audio/mp4" else "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, if (audio) AUDIO_FOLDER else FOLDER)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val r = ctx.contentResolver
        val uri = r.insert(base(audio), values)!!
        r.openOutputStream(uri)!!.use { o -> file.inputStream().use { it.copyTo(o) } }
        values.clear()
        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
        r.update(uri, values, null, null)
        uri
    } catch (e: Exception) { null }

    fun list(ctx: Context): List<VideoItem> {
        val out = mutableListOf<VideoItem>()
        for (audio in listOf(false, true)) {
            val proj = arrayOf(
                MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.DURATION, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_ADDED
            )
            try {
                ctx.contentResolver.query(
                    base(audio), proj,
                    "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?", arrayOf((if (audio) AUDIO_FOLDER else FOLDER) + "%"),
                    null
                )?.use { c ->
                    while (c.moveToNext()) {
                        out += VideoItem(
                            ContentUris.withAppendedId(base(audio), c.getLong(0)),
                            c.getString(1) ?: ctx.getString(R.string.recording_default), c.getLong(2), c.getLong(3), c.getLong(4), audio
                        )
                    }
                }
            } catch (e: Exception) { }
        }
        return out.sortedByDescending { it.added }
    }

    fun time(ms: Long): String {
        val s = (ms / 1000).toInt()
        return "%d:%02d".format(s / 60, s % 60)
    }

    fun size(b: Long): String = if (b >= 1_000_000_000) "%.1f GB".format(b / 1e9) else "%.0f MB".format(b / 1e6)
}
