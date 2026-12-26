package app.telepronto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.effect.Brightness
import androidx.media3.effect.Contrast
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.RgbAdjustment
import androidx.media3.effect.RgbFilter
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import com.google.common.collect.ImmutableList
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Opciones de edición que elige la persona. */
class EditOptions(
    val startMs: Long,
    val endMs: Long,
    val removeSilence: Boolean,
    val filter: Int,          // 0 normal, 1 brillo, 2 contraste, 3 blanco y negro, 4 cálido
    val vertical: Boolean,
    val endCard: Boolean,
    val cardText: String
)

/** Motor de edición: todo se procesa en el teléfono, sin internet. */
object Editor {

    /**
     * Busca los tramos donde hay voz. Devuelve pares (inicio, fin) en milisegundos,
     * o null si no se pudo analizar el audio.
     */
    fun speechSegments(ctx: Context, uri: Uri): List<Pair<Long, Long>>? {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(ctx, uri, null)
            var track = -1
            for (i in 0 until ex.trackCount) {
                if (ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) { track = i; break }
            }
            if (track < 0) return null
            ex.selectTrack(track)
            val fmt = ex.getTrackFormat(track)
            var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val c = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            codec = c
            c.configure(fmt, null, null, 0)
            c.start()

            val levels = ArrayList<Double>()
            var acc = 0.0
            var n = 0
            var window = rate * channels / 10   // 100 ms
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            while (true) {
                if (!inputDone) {
                    val i = c.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val buf = c.getInputBuffer(i)!!
                        val size = ex.readSampleData(buf, 0)
                        if (size < 0) {
                            c.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            c.queueInputBuffer(i, 0, size, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val o = c.dequeueOutputBuffer(info, 10_000)
                if (o >= 0) {
                    val ob = c.getOutputBuffer(o)
                    if (ob != null && info.size > 0) {
                        ob.position(info.offset)
                        ob.limit(info.offset + info.size)
                        val sb = ob.order(ByteOrder.nativeOrder()).asShortBuffer()
                        while (sb.hasRemaining()) {
                            val s = sb.get().toDouble() / 32768.0
                            acc += s * s
                            n++
                            if (n >= window) { levels += sqrt(acc / n); acc = 0.0; n = 0 }
                        }
                    }
                    c.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                } else if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = c.outputFormat
                    rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    window = rate * channels / 10
                }
            }
            if (levels.size < 5) return null

            // Umbral según el ruido de fondo y la voz de esta grabación
            val sorted = levels.sorted()
            val noise = sorted[(sorted.size * 0.2).toInt()]
            val voice = sorted[(sorted.size * 0.9).toInt().coerceAtMost(sorted.size - 1)]
            val threshold = noise + (voice - noise) * 0.18
            val voiced = BooleanArray(levels.size) { levels[it] > threshold }

            // Pausas cortas (menos de 0,6 s) se mantienen para que no suene cortado
            var i = 0
            while (i < voiced.size) {
                if (!voiced[i]) {
                    var j = i
                    while (j < voiced.size && !voiced[j]) j++
                    if (i > 0 && j < voiced.size && j - i < 6) for (k in i until j) voiced[k] = true
                    i = j
                } else i++
            }
            val out = ArrayList<Pair<Long, Long>>()
            i = 0
            while (i < voiced.size) {
                if (voiced[i]) {
                    var j = i
                    while (j < voiced.size && voiced[j]) j++
                    val a = max(0, i - 2) * 100L          // 0,2 s de margen antes
                    val b = min(voiced.size, j + 2) * 100L // y después
                    if (out.isNotEmpty() && a <= out.last().second) out[out.size - 1] = out.last().first to b
                    else out += a to b
                    i = j
                } else i++
            }
            return out
        } catch (e: Exception) {
            return null
        } finally {
            try { codec?.stop() } catch (e: Exception) { }
            codec?.release()
            ex.release()
        }
    }

    /** Ancho y alto reales del video (girado si corresponde), en números pares. */
    fun videoSize(ctx: Context, uri: Uri): Pair<Int, Int> {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(ctx, uri)
            var w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 1080
            var h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 1920
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rot == 90 || rot == 270) { val t = w; w = h; h = t }
            (w / 2 * 2) to (h / 2 * 2)
        } catch (e: Exception) { 1080 to 1920 } finally { r.release() }
    }

    fun filterEffects(filter: Int): List<Effect> = when (filter) {
        1 -> listOf(Brightness(0.12f))
        2 -> listOf(Contrast(0.25f))
        3 -> listOf(RgbFilter.createGrayscaleFilter())
        4 -> listOf(RgbAdjustment.Builder().setRedScale(1.08f).setGreenScale(1.0f).setBlueScale(0.88f).build())
        else -> emptyList()
    }

    /** Efectos para la vista previa en vivo (filtro + formato vertical). */
    fun previewEffects(filter: Int, vertical: Boolean): List<Effect> {
        val l = ArrayList<Effect>(filterEffects(filter))
        if (vertical) l += Presentation.createForAspectRatio(9f / 16f, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP)
        return l
    }

    /** Dibuja la placa final como imagen PNG. */
    private fun cardImage(ctx: Context, w: Int, h: Int, text: String): File {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.parseColor("#0E0F13"))
        val big = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            textSize = w * 0.075f
        }
        while (big.measureText(text) > w * 0.86f && big.textSize > 20f) big.textSize -= 2f
        c.drawText(text, w / 2f, h / 2f, big)
        val small = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#5EE6B8")
            textAlign = Paint.Align.CENTER
            textSize = w * 0.035f
        }
        c.drawText(ctx.getString(R.string.recorded_with), w / 2f, h * 0.9f, small)
        val f = File(ctx.cacheDir, "placa.png")
        FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        return f
    }

    /** Arma la edición de un video o audio. Se llama fuera del hilo principal (analiza audio). */
    @Suppress("DEPRECATION")
    fun buildEdit(ctx: Context, uri: Uri, audio: Boolean, o: EditOptions): Composition {
        var segs = listOf(o.startMs to o.endMs)
        if (o.removeSilence) {
            val speech = speechSegments(ctx, uri)
            if (speech != null) {
                val cut = speech.mapNotNull { (a, b) ->
                    val s = max(a, o.startMs); val e = min(b, o.endMs)
                    if (e - s > 250) s to e else null
                }
                if (cut.isNotEmpty()) segs = cut
            }
        }
        val video = ArrayList<Effect>()
        var outW = 0
        var outH = 0
        if (!audio) {
            video += filterEffects(o.filter)
            if (o.vertical || o.endCard) {
                val (w, h) = videoSize(ctx, uri)
                if (o.vertical && w * 16 > h * 9) { outH = h; outW = (h * 9 / 16) / 2 * 2 } else { outW = w; outH = h }
                video += Presentation.createForWidthAndHeight(outW, outH, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP)
            }
        }
        val items = ArrayList<EditedMediaItem>()
        for ((a, b) in segs) {
            val mi = MediaItem.Builder().setUri(uri).setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder().setStartPositionMs(a).setEndPositionMs(b).build()
            ).build()
            items += EditedMediaItem.Builder(mi).setEffects(Effects(emptyList(), video)).build()
        }
        val withCard = !audio && o.endCard && outW > 0
        if (withCard) {
            val png = cardImage(ctx, outW, outH, o.cardText.ifBlank { ctx.getString(R.string.card_default) })
            items += EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(png)))
                .setDurationUs(2_500_000)
                .setFrameRate(30)
                .setEffects(Effects(emptyList(), listOf<Effect>(Presentation.createForWidthAndHeight(outW, outH, Presentation.LAYOUT_SCALE_TO_FIT))))
                .build()
        }
        val b = Composition.Builder(EditedMediaItemSequence(items))
        if (withCard) b.experimentalSetForceAudioTrack(true)
        return b.build()
    }

    /** Copia del video con los subtítulos dibujados. */
    fun buildSubtitled(uri: Uri, cues: List<ScriptTracker.Cue>, style: Int, position: Int): Composition {
        val overlay = OverlayEffect(ImmutableList.of<TextureOverlay>(SubtitleOverlay(cues, style, position)))
        val item = EditedMediaItem.Builder(MediaItem.fromUri(uri)).setEffects(Effects(emptyList(), listOf<Effect>(overlay))).build()
        return Composition.Builder(EditedMediaItemSequence(listOf(item))).build()
    }

    /** Une varias grabaciones en una sola, en el orden dado. */
    fun buildJoin(uris: List<Uri>): Composition {
        val items = uris.map { EditedMediaItem.Builder(MediaItem.fromUri(it)).build() }
        return Composition.Builder(EditedMediaItemSequence(items)).build()
    }

    /**
     * Exporta la composición a un archivo temporal y lo guarda en la galería.
     * Se llama desde el hilo principal. onDone(true) si salió bien.
     */
    fun export(ctx: Context, comp: Composition, audio: Boolean, suffix: String, onDone: (Boolean) -> Unit) {
        val out = File(ctx.cacheDir, if (audio) "edicion.m4a" else "edicion.mp4")
        if (out.exists()) out.delete()
        val t = Transformer.Builder(ctx)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    Thread {
                        val ok = Gallery.save(ctx, out, suffix, audio) != null
                        out.delete()
                        android.os.Handler(android.os.Looper.getMainLooper()).post { onDone(ok) }
                    }.start()
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    out.delete()
                    onDone(false)
                }
            })
            .build()
        t.start(comp, out.absolutePath)
    }
}
