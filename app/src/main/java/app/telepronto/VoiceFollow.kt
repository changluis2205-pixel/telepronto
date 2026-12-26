package app.telepronto

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipInputStream
import java.util.concurrent.Executors

/** Pregunta al motor si conoce una palabra; si no se puede preguntar, supone que sí. */
class VoskVocabulary(private val model: Model) : ScriptTracker.Vocabulary {
    private val find = try {
        com.sun.jna.Function.getFunction("vosk", "vosk_model_find_word")
    } catch (e: Throwable) {
        Log.e("Telepronto", "No se pudo consultar el vocabulario", e)
        null
    }

    override fun has(word: String): Boolean {
        val f = find ?: return true
        return try {
            f.invokeInt(arrayOf<Any>(model.pointer, (word + "\u0000").toByteArray(Charsets.UTF_8))) >= 0
        } catch (e: Throwable) {
            true
        }
    }
}

/** Modelo de voz en español. Se descarga una sola vez; después todo funciona sin internet. */
object VoiceModel {
    private const val VERSION = "es-0.42"
    private val URLS = listOf(
        "https://github.com/changluis2205-pixel/telepronto/releases/download/voz-es/voz-es.zip",
        "https://alphacephei.com/vosk/models/vosk-model-small-es-0.42.zip"
    )
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var model: Model? = null

    private fun dir(ctx: Context) = File(ctx.noBackupFilesDir, "voz-es")

    fun ready(ctx: Context): Boolean = try {
        File(dir(ctx), "listo").readText() == VERSION
    } catch (e: Exception) { false }

    fun load(ctx: Context, done: (Model?) -> Unit) {
        val app = ctx.applicationContext
        worker.execute {
            val m = model ?: try {
                check(ready(app)) { "falta descargar la voz" }
                Model(dir(app).absolutePath)
            } catch (e: Throwable) {
                Log.e("Telepronto", "No se pudo cargar el modelo de voz", e)
                null
            }
            model = m
            main.post { done(m) }
        }
    }

    /** progress va de 0 a 100. Devuelve una función para cancelar. */
    fun download(ctx: Context, progress: (Int) -> Unit, done: (Boolean) -> Unit): () -> Unit {
        val app = ctx.applicationContext
        val stop = AtomicBoolean(false)
        worker.execute {
            val zip = File(app.cacheDir, "voz-es.zip")
            var ok = ready(app)
            for (url in URLS) {
                if (ok || stop.get()) break
                ok = try {
                    fetch(url, zip, stop) { p -> main.post { if (!stop.get()) progress(p) } }
                    install(zip, dir(app), stop)
                    true
                } catch (e: Throwable) {
                    Log.e("Telepronto", "Falló la descarga de la voz", e)
                    false
                }
            }
            zip.delete()
            main.post { if (!stop.get()) done(ok) }
        }
        return { stop.set(true) }
    }

    private fun fetch(url: String, out: File, stop: AtomicBoolean, progress: (Int) -> Unit) {
        val con = URL(url).openConnection() as HttpURLConnection
        con.connectTimeout = 20_000
        con.readTimeout = 30_000
        try {
            check(con.responseCode == 200) { "respuesta ${con.responseCode}" }
            val total = con.contentLengthLong
            var got = 0L
            var shown = -1
            con.inputStream.use { i ->
                out.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        check(!stop.get()) { "cancelado" }
                        val n = i.read(buf)
                        if (n < 0) break
                        o.write(buf, 0, n)
                        got += n
                        val p = if (total > 0) (got * 100 / total).toInt() else 0
                        if (p != shown) { shown = p; progress(p) }
                    }
                }
            }
            check(total <= 0 || got == total) { "descarga incompleta" }
        } finally {
            con.disconnect()
        }
    }

    private fun install(zip: File, dir: File, stop: AtomicBoolean) {
        val tmp = File(dir.parentFile, "voz-es-nueva")
        tmp.deleteRecursively()
        ZipInputStream(zip.inputStream().buffered()).use { z ->
            while (true) {
                check(!stop.get()) { "cancelado" }
                val e = z.nextEntry ?: break
                val name = e.name.substringAfter('/', "")   // quita la carpeta principal
                if (e.isDirectory || name.isEmpty()) continue
                val f = File(tmp, name)
                check(f.canonicalPath.startsWith(tmp.canonicalPath + File.separator)) { "archivo inválido" }
                f.parentFile?.mkdirs()
                f.outputStream().use { z.copyTo(it) }
            }
        }
        check(File(tmp, "am/final.mdl").length() == 16098256L && File(tmp, "graph/Gr.fst").length() == 21818215L) { "voz incompleta" }
        File(tmp, "listo").writeText(VERSION)
        dir.deleteRecursively()
        check(tmp.renameTo(dir)) { "no se pudo guardar la voz" }
    }
}

/** Palabra reconocida, con su inicio y fin en milisegundos desde que empezó a escuchar. */
class HeardWord(val word: String, val start: Long, val end: Long)

/**
 * Escucha el micrófono y le va diciendo al [tracker] lo que reconoce.
 * onLevel recibe el volumen (0 a 1); onFail avisa si el micrófono no entrega sonido.
 */
class VoiceFollow(
    private val model: Model,
    private val tracker: ScriptTracker,
    private val source: Int,
    private val listening: () -> Boolean,
    private val onLevel: (Double) -> Boolean,
    private val onFail: () -> Unit,
    /** Al terminar entrega todo lo oído y la hora (elapsedRealtime) en que empezó a escuchar. */
    private val onWords: (List<HeardWord>, Long) -> Unit
) {
    @Volatile private var running = false
    private var thread: Thread? = null

    fun start() {
        if (running) return
        running = true
        thread = Thread({ listen() }, "voz").also { it.start() }
    }

    fun stop() {
        running = false
        thread = null
    }

    @SuppressLint("MissingPermission")
    private fun listen() {
        var rec: AudioRecord? = null
        var rz: Recognizer? = null
        val words = ArrayList<HeardWord>()
        var began = 0L
        try {
            rz = Recognizer(model, RATE.toFloat(), tracker.grammar())
            rz.setWords(true)
            val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            // Un segundo de reserva por si el teléfono se demora
            rec = AudioRecord(source, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, RATE * 2))
            check(rec.state == AudioRecord.STATE_INITIALIZED) { "micrófono ocupado" }
            rec.startRecording()
            val buf = ShortArray(RATE / 10)
            var last = ""
            var silent = 0
            while (running) {
                val n = rec.read(buf, 0, buf.size)
                check(n >= 0) { "error de micrófono $n" }
                if (n == 0) continue
                if (began == 0L) began = SystemClock.elapsedRealtime() - n * 1000L / RATE
                var peak = 0
                for (i in 0 until n) { val a = kotlin.math.abs(buf[i].toInt()); if (a > peak) peak = a }
                // Silencio digital: el sistema no le está dando el micrófono a la app
                silent = if (peak == 0) silent + 1 else 0
                check(silent < 20) { "el micrófono no entrega sonido" }
                val talking = onLevel(peak / 32768.0)
                val end = rz.acceptWaveForm(buf, n)
                val said = if (end) JSONObject(rz.result).also { collect(it, words) }.optString("text")
                else JSONObject(rz.partialResult).optString("partial")
                if (!running) break
                if (listening()) {
                    val moved = (end || said != last) && tracker.hear(said, end)
                    if (talking && !moved) tracker.voiced(n * 1000 / RATE)
                } else {
                    // En pausa: lo que se diga no mueve el texto
                    tracker.ignore(said, end)
                }
                last = if (end) "" else said
            }
        } catch (e: Throwable) {
            Log.e("Telepronto", "Seguimiento de voz detenido", e)
            if (running) onFail()
        } finally {
            running = false
            try { rz?.let { collect(JSONObject(it.finalResult), words) } } catch (e: Throwable) { }
            onWords(words, began)
            rec?.let { try { it.stop() } catch (e: Exception) { }; it.release() }
            rz?.close()
        }
    }

    private fun collect(o: JSONObject, out: MutableList<HeardWord>) {
        val r = o.optJSONArray("result") ?: return
        for (i in 0 until r.length()) {
            val w = r.getJSONObject(i)
            out += HeardWord(w.getString("word"), (w.getDouble("start") * 1000).toLong(), (w.getDouble("end") * 1000).toLong())
        }
    }

    private companion object { const val RATE = 16000 }
}
