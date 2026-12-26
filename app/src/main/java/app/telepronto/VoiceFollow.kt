package app.telepronto

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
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

/** Modelo de voz en español. Va dentro de la app: no usa internet ni envía nada. */
object VoiceModel {
    private const val ASSETS = "voz-es"
    private const val VERSION = "es-0.42"
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var model: Model? = null

    fun load(ctx: Context, done: (Model?) -> Unit) {
        val app = ctx.applicationContext
        worker.execute {
            val m = model ?: try {
                Model(unpack(app).absolutePath)
            } catch (e: Throwable) {
                Log.e("Telepronto", "No se pudo cargar el modelo de voz", e)
                null
            }
            model = m
            main.post { done(m) }
        }
    }

    /** La primera vez copia el modelo al almacenamiento interno; después lo reutiliza. */
    private fun unpack(ctx: Context): File {
        val dir = File(ctx.noBackupFilesDir, ASSETS)
        val mark = File(dir, "listo")
        if (mark.exists() && mark.readText() == VERSION) return dir
        dir.deleteRecursively()
        copy(ctx, ASSETS, dir)
        mark.writeText(VERSION)
        return dir
    }

    private fun copy(ctx: Context, path: String, out: File) {
        val inside = ctx.assets.list(path).orEmpty()
        if (inside.isEmpty()) {
            ctx.assets.open(path).use { i -> out.outputStream().use { o -> i.copyTo(o) } }
        } else {
            out.mkdirs()
            inside.forEach { copy(ctx, "$path/$it", File(out, it)) }
        }
    }
}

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
    private val onFail: () -> Unit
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
        try {
            rz = Recognizer(model, RATE.toFloat(), tracker.grammar())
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
                var peak = 0
                for (i in 0 until n) { val a = kotlin.math.abs(buf[i].toInt()); if (a > peak) peak = a }
                // Silencio digital: el sistema no le está dando el micrófono a la app
                silent = if (peak == 0) silent + 1 else 0
                check(silent < 20) { "el micrófono no entrega sonido" }
                val talking = onLevel(peak / 32768.0)
                val end = rz.acceptWaveForm(buf, n)
                val said = if (end) JSONObject(rz.result).optString("text")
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
            rec?.let { try { it.stop() } catch (e: Exception) { }; it.release() }
            rz?.close()
        }
    }

    private companion object { const val RATE = 16000 }
}
