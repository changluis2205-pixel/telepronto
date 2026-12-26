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
