package app.telepronto

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Recorre lo principal en un teléfono virtual: voz, subtítulos y exportación. */
@RunWith(AndroidJUnit4::class)
class PruebaTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val ctx = ins.targetContext

    private fun <T> onMain(start: ((T) -> Unit) -> Unit, seconds: Long): T {
        val l = CountDownLatch(1)
        var r: T? = null
        ins.runOnMainSync { start { r = it; l.countDown() } }
        assertTrue("se acabó el tiempo", l.await(seconds, TimeUnit.SECONDS))
        return r!!
    }

    private fun foto(name: String) {
        val dir = File(ctx.getExternalFilesDir(null), "prueba").apply { mkdirs() }
        ins.uiAutomation.takeScreenshot()?.let { b -> File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) } }
    }

    /** Pantalla de repaso con subtítulos: se ven, se cambia el estilo y se guarda. */
    @Test
    fun repasoConSubtitulos() {
        val guion = ins.context.assets.open("guion.txt").bufferedReader().readText()
        val s = Script.create("Prueba", guion)
        ScriptStore(ctx).upsert(s)
        Settings(ctx).apply { subStyle = 1; subPos = 0 }
        val a = ins.startActivitySync(android.content.Intent(ctx, PrompterActivity::class.java)
            .putExtra("id", s.id).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) as PrompterActivity
        Thread.sleep(4000)
        ins.context.assets.open("video.mp4").use { i -> File(ctx.cacheDir, "toma.mp4").outputStream().use { i.copyTo(it) } }
        val words = guion.split(Regex("\\s+"))
        val cues = ScriptTracker.subtitles(guion, { true }, words.map { it.lowercase().trim('.', '?', '¿', ',') },
            LongArray(words.size) { it * 480L }, LongArray(words.size) { it * 480L + 450 })
        val before = Gallery.list(ctx).count { it.name.contains("_subtitulos") }
        ins.runOnMainSync {
            a.javaClass.getDeclaredField("cues").apply { isAccessible = true }.set(a, cues)
            a.javaClass.getDeclaredMethod("showReview").apply { isAccessible = true }.invoke(a)
        }
        Thread.sleep(3500); foto("repaso_color")
        ins.runOnMainSync { a.findViewById<android.view.View>(R.id.sub2).performClick(); a.findViewById<android.view.View>(R.id.subPos).performClick() }
        Thread.sleep(1500); foto("repaso_caja_medio")
        ins.runOnMainSync { a.findViewById<android.view.View>(R.id.sub3).performClick(); a.findViewById<android.view.View>(R.id.reviewBack).performClick() }
        Thread.sleep(1500); foto("repaso_grande")
        ins.runOnMainSync { a.findViewById<android.view.View>(R.id.btnSave).performClick() }
        Thread.sleep(2500); foto("repaso_guardando")
        var n = 0
        while (Gallery.list(ctx).count { it.name.contains("_subtitulos") } <= before && n++ < 200) Thread.sleep(1000)
        assertTrue("copia con subtítulos", n < 200)
        Thread.sleep(1500); foto("repaso_listo")
        ins.runOnMainSync { a.finish() }
    }

    /** Filtros: se ven al instante y lo guardado coincide con la vista previa. */
    @Test
    fun filtros() {
        val src = File(ctx.cacheDir, "filtro.mp4")
        ins.context.assets.open("video.mp4").use { i -> src.outputStream().use { i.copyTo(it) } }
        val uri = Gallery.save(ctx, src, "_filtro")!!
        val a = ins.startActivitySync(android.content.Intent(ctx, VideoActivity::class.java)
            .putExtra("uri", uri.toString()).putExtra("name", "filtro").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) as VideoActivity
        Thread.sleep(4000)
        val scroll = a.findViewById<android.view.View>(R.id.filters)
        ins.runOnMainSync { a.findViewById<android.view.View>(R.id.play).performClick(); scroll.requestRectangleOnScreen(android.graphics.Rect(0, 0, 10, 900)) }
        Thread.sleep(800); foto("filtro0")
        val shots = listOf(R.id.f1, R.id.f2, R.id.f3, R.id.f4)
        for ((n, id) in shots.withIndex()) { ins.runOnMainSync { a.findViewById<android.view.View>(id).performClick() }; Thread.sleep(800); foto("filtro${n + 1}") }
        ins.runOnMainSync { a.findViewById<com.google.android.material.slider.Slider>(R.id.lookWarm).value = -80f }
        Thread.sleep(800); foto("filtro_ajustado")
        ins.runOnMainSync { a.finish() }

        fun pixel(u: Uri): Int {
            val m = MediaMetadataRetriever(); m.setDataSource(ctx, u)
            val b = m.getFrameAtTime(2_000_000, MediaMetadataRetriever.OPTION_CLOSEST)!!; m.release()
            return b.getPixel(b.width / 2, b.height / 4)
        }
        val p = pixel(uri)
        for (n in 1..4) {
            val look = Look.preset(n)
            val o = EditOptions(0, 4000, false, look, true, n == 4, "Fin")
            val comp = Editor.buildEdit(ctx, uri, false, o)
            assertTrue("guardar filtro $n", onMain<Boolean>({ Editor.export(ctx, comp, false, "_look$n", it) }, 240))
            val q = pixel(Gallery.list(ctx).first { it.name.contains("_look$n") }.uri)
            val m = look.preview().array
            val rgb = floatArrayOf(((p shr 16) and 255).toFloat(), ((p shr 8) and 255).toFloat(), (p and 255).toFloat())
            for (r in 0..2) {
                val want = (m[r * 5] * rgb[0] + m[r * 5 + 1] * rgb[1] + m[r * 5 + 2] * rgb[2] + m[r * 5 + 4]).coerceIn(0f, 255f)
                val got = (q shr (16 - 8 * r)) and 255
                android.util.Log.i("Telepronto", "filtro $n canal $r esperado $want obtenido $got")
                assertTrue("filtro $n canal $r: esperado $want, salió $got", kotlin.math.abs(want - got) < 14)
            }
        }
    }

    @Test
    fun vozYSubtitulos() {
        assertTrue("descarga", onMain({ VoiceModel.download(ctx, {}, it) }, 300))
        assertTrue(VoiceModel.ready(ctx))
        val l = CountDownLatch(1)
        var model: Model? = null
        ins.runOnMainSync { VoiceModel.load(ctx) { model = it; l.countDown() } }
        l.await(60, TimeUnit.SECONDS)
        assertNotNull("modelo", model)
        val v = VoskVocabulary(model!!)
        assertTrue(v.has("ideo")); assertTrue(v.has("péndulo")); assertFalse(v.has("ideomotor"))

        // Voz artificial leyendo el guion, con el mismo motor que usa la app
        val guion = ins.context.assets.open("guion.txt").bufferedReader().readText()
        val pcm = ins.context.assets.open("voz.pcm").readBytes()
        val words = ArrayList<JSONObject>()
        val t = ScriptTracker(guion, v)
        t.moveTo(0)
        Recognizer(model, 16000f, t.grammar()).use { r ->
            r.setWords(true)
            fun add(s: String) { val a = JSONObject(s).optJSONArray("result"); if (a != null) for (i in 0 until a.length()) words += a.getJSONObject(i) }
            for (i in pcm.indices step 3200) {
                val b = pcm.copyOfRange(i, minOf(i + 3200, pcm.size))
                if (r.acceptWaveForm(b, b.size)) { val s = r.result; add(s); t.hear(JSONObject(s).optString("text"), true) }
                else t.hear(JSONObject(r.partialResult).optString("partial"), false)
            }
            val s = r.finalResult; add(s); t.hear(JSONObject(s).optString("text"), true)
        }
        assertTrue("seguimiento: ${t.cursor()} de ${t.size()}", t.cursor() >= t.size() - 2)
        val cues = ScriptTracker.subtitles(guion, v, words.map { it.getString("word") },
            LongArray(words.size) { (words[it].getDouble("start") * 1000).toLong() }, LongArray(words.size) { (words[it].getDouble("end") * 1000).toLong() })
        assertTrue("subtítulos: ${cues.size}", cues.size >= 5)

        val src = File(ctx.cacheDir, "prueba.mp4")
        ins.context.assets.open("video.mp4").use { i -> src.outputStream().use { i.copyTo(it) } }
        val outDir = File(ctx.getExternalFilesDir(null), "prueba").apply { mkdirs() }
        for ((style, pos) in listOf(1 to 0, 2 to 1, 3 to 2)) {
            val ok = onMain<Boolean>({ Editor.export(ctx, Editor.buildSubtitled(Uri.fromFile(src), cues, style, pos), false, "_subtitulos$style", it) }, 240)
            assertTrue("exportación estilo $style", ok)
            val item = Gallery.list(ctx).first { it.name.contains("_subtitulos$style") }
            val m = MediaMetadataRetriever()
            m.setDataSource(ctx, item.uri)
            assertEquals("yes", m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))
            for (s in listOf(1500L, 6000L)) m.getFrameAtTime(s * 1000, MediaMetadataRetriever.OPTION_CLOSEST)!!
                .let { b -> File(outDir, "estilo${style}_$s.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) } }
            m.release()
        }
    }
}
