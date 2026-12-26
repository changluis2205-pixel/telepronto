package app.telepronto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import androidx.media3.common.util.Size
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.OverlaySettings

/** Dibujo de los subtítulos. Lo usan la vista previa y el video final, para que se vean igual. */
object SubtitleArt {
    const val NONE = 0
    const val COLOR = 1
    const val BOX = 2
    const val BIG = 3

    /** Altura del centro del subtítulo, de 0 (arriba) a 1 (abajo). */
    fun center(position: Int) = when (position) { 1 -> 0.5f; 2 -> 0.2f; else -> 0.74f }

    fun cueAt(cues: List<ScriptTracker.Cue>, ms: Long): Int {
        var a = 0
        var b = cues.size - 1
        while (a <= b) {
            val m = (a + b) / 2
            val c = cues[m]
            if (ms < c.start) b = m - 1 else if (ms >= c.end) a = m + 1 else return m
        }
        return -1
    }

    fun wordAt(cue: ScriptTracker.Cue, ms: Long): Int = cue.at.indexOfLast { it <= ms }.coerceAtLeast(0)

    fun draw(c: Canvas, w: Float, short: Float, cx: Float, cy: Float, cue: ScriptTracker.Cue, word: Int, style: Int) {
        val big = style == BIG
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
            textSize = short * (if (big) 0.085f else 0.062f)
        }
        val words = cue.spans.map { cue.text.substring(it[0], it[1]).let { t -> if (big) t.uppercase() else t } }
        val maxW = w * 0.88f
        // Una palabra larguísima no debe salirse de la pantalla
        val widest = words.maxOf { p.measureText(it) }
        if (widest > maxW) p.textSize *= maxW / widest
        val space = p.measureText(" ")
        val lines = ArrayList<MutableList<Int>>()
        var x = 0f
        words.forEachIndexed { i, t ->
            val tw = p.measureText(t)
            if (lines.isEmpty() || x + space + tw > maxW) { lines += mutableListOf(i); x = tw }
            else { lines.last() += i; x += space + tw }
        }
        val lh = p.textSize * 1.22f
        val top = cy - lines.size * lh / 2
        val widths = lines.map { l -> l.sumOf { p.measureText(words[it]).toDouble() }.toFloat() + space * (l.size - 1) }
        if (style == BOX) {
            val pad = p.textSize * 0.4f
            val bw = widths.max() / 2 + pad
            p.color = 0xCC0E0F13.toInt()
            c.drawRoundRect(RectF(cx - bw, top - pad * 0.6f, cx + bw, top + lines.size * lh + pad * 0.6f), pad, pad, p)
        }
        lines.forEachIndexed { n, l ->
            var px = cx - widths[n] / 2
            val base = top + n * lh + lh * 0.78f
            for (i in l) {
                if (style != BOX) {
                    p.style = Paint.Style.STROKE
                    p.strokeJoin = Paint.Join.ROUND
                    p.strokeWidth = p.textSize * 0.18f
                    p.color = Color.BLACK
                    c.drawText(words[i], px, base, p)
                    p.style = Paint.Style.FILL
                }
                p.color = if (i == word) (if (style == BOX) 0xFF5EE6B8.toInt() else 0xFFFFE066.toInt()) else Color.WHITE
                c.drawText(words[i], px, base, p)
                px += p.measureText(words[i]) + space
            }
        }
    }
}

/** Pone los subtítulos sobre cada cuadro al exportar. */
class SubtitleOverlay(
    private val cues: List<ScriptTracker.Cue>,
    private val style: Int,
    private val position: Int
) : BitmapOverlay() {
    private var w = 1080
    private var h = 1920
    private var empty: Bitmap? = null
    private var shown: Bitmap? = null
    private var key = -1

    override fun configure(videoSize: Size) {
        super.configure(videoSize)
        w = videoSize.width
        h = videoSize.height
    }

    // Todas las imágenes miden lo mismo: una franja del ancho del video
    private fun strip() = Bitmap.createBitmap(w, (minOf(w, h) * 0.42f).toInt().coerceIn(2, h), Bitmap.Config.ARGB_8888)

    override fun getBitmap(presentationTimeUs: Long): Bitmap {
        val ms = presentationTimeUs / 1000
        val i = SubtitleArt.cueAt(cues, ms)
        if (i < 0) return empty ?: strip().also { empty = it }
        val word = SubtitleArt.wordAt(cues[i], ms)
        val k = i * 100 + word
        val now = shown
        if (now != null && k == key) return now
        val b = strip()
        SubtitleArt.draw(Canvas(b), w.toFloat(), minOf(w, h).toFloat(), w / 2f, b.height / 2f, cues[i], word, style)
        shown = b
        key = k
        return b
    }

    override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings =
        OverlaySettings.Builder().setBackgroundFrameAnchor(0f, 1f - 2f * SubtitleArt.center(position)).build()
}

/** Vista previa de los subtítulos encima del reproductor. */
class SubtitleView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    var cues: List<ScriptTracker.Cue> = emptyList()
    var style = SubtitleArt.NONE
    var position = 0
    private var ms = 0L
    private var vw = 0
    private var vh = 0

    fun show(timeMs: Long, videoW: Int, videoH: Int) {
        ms = timeMs; vw = videoW; vh = videoH
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        if (style == SubtitleArt.NONE || vw <= 0 || vh <= 0) return
        val i = SubtitleArt.cueAt(cues, ms)
        if (i < 0) return
        // El video queda centrado y completo dentro de esta vista
        val k = minOf(width.toFloat() / vw, height.toFloat() / vh)
        val w = vw * k
        val h = vh * k
        val top = (height - h) / 2
        SubtitleArt.draw(c, w, minOf(w, h), width / 2f, top + h * SubtitleArt.center(position), cues[i], SubtitleArt.wordAt(cues[i], ms), style)
    }
}
