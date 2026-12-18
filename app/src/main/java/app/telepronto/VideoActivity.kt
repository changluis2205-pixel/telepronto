package app.telepronto

import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import com.google.android.material.slider.RangeSlider
import java.io.File

/** Reproduce una grabación y permite recortarla (se guarda como archivo nuevo). */
class VideoActivity : AppCompatActivity() {

    private lateinit var video: VideoView
    private lateinit var range: RangeSlider
    private lateinit var times: TextView
    private lateinit var play: ImageButton
    private lateinit var saveCut: Button
    private lateinit var uri: Uri
    private var audio = false
    private var duration = 0
    private var start = 0
    private var end = 0
    private val main = Handler(Looper.getMainLooper())

    private val loop = object : Runnable {
        override fun run() {
            if (video.isPlaying && end > 0 && video.currentPosition >= end) video.seekTo(start)
            main.postDelayed(this, 100)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_video)
        uri = Uri.parse(intent.getStringExtra("uri"))
        audio = intent.getBooleanExtra("audio", false)
        video = findViewById(R.id.video)
        range = findViewById(R.id.range)
        times = findViewById(R.id.times)
        play = findViewById(R.id.play)
        saveCut = findViewById(R.id.saveCut)
        findViewById<TextView>(R.id.name).text = intent.getStringExtra("name") ?: ""
        if (audio) findViewById<View>(R.id.audioLabel).visibility = View.VISIBLE

        findViewById<View>(R.id.back).setOnClickListener { finish() }
        findViewById<View>(R.id.share).setOnClickListener { VideosActivity.share(this, uri, audio) }
        play.setOnClickListener { if (video.isPlaying) pause() else resume() }
        saveCut.setOnClickListener { exportCut() }
        range.isEnabled = false
        saveCut.isEnabled = false

        video.setVideoURI(uri)
        video.setOnPreparedListener { mp ->
            duration = mp.duration.coerceAtLeast(1)
            start = 0
            end = duration
            range.valueFrom = 0f
            range.valueTo = duration / 1000f
            range.values = listOf(0f, duration / 1000f)
            range.isEnabled = true
            updateTimes()
            resume()
        }
        video.setOnCompletionListener { video.seekTo(start); resume() }
        range.addOnChangeListener { s, _, fromUser ->
            if (!fromUser) return@addOnChangeListener
            val a = (s.values[0] * 1000).toInt()
            val b = (s.values[1] * 1000).toInt()
            val movedStart = a != start
            start = a; end = b
            pause()
            video.seekTo(if (movedStart) start else (end - 300).coerceAtLeast(start))
            saveCut.isEnabled = start > 300 || end < duration - 300
            updateTimes()
        }
        main.post(loop)
    }

    private fun resume() {
        if (video.currentPosition < start || video.currentPosition >= end) video.seekTo(start)
        video.start()
        play.setImageResource(R.drawable.ic_pause)
    }

    private fun pause() {
        video.pause()
        play.setImageResource(R.drawable.ic_play)
    }

    private fun updateTimes() {
        times.text = "Inicio ${Gallery.time(start.toLong())}  ·  Fin ${Gallery.time(end.toLong())}  ·  Queda ${Gallery.time((end - start).toLong())}"
    }

    private fun exportCut() {
        pause()
        saveCut.isEnabled = false
        range.isEnabled = false
        saveCut.text = "Recortando…"
        val out = File(cacheDir, if (audio) "recorte.m4a" else "recorte.mp4")
        if (out.exists()) out.delete()
        val item = MediaItem.Builder()
            .setUri(uri)
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(start.toLong())
                    .setEndPositionMs(end.toLong())
                    .build()
            )
            .build()
        val transformer = Transformer.Builder(this)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    Thread {
                        val saved = Gallery.save(this@VideoActivity, out, "_recorte", audio) != null
                        out.delete()
                        runOnUiThread {
                            toast(if (saved) "Recorte guardado en Grabaciones" else "No se pudo guardar el recorte")
                            if (saved) finish() else resetButton()
                        }
                    }.start()
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    toast("No se pudo recortar")
                    resetButton()
                }
            })
            .build()
        transformer.start(EditedMediaItem.Builder(item).build(), out.absolutePath)
    }

    private fun resetButton() {
        saveCut.text = "Guardar recorte como nuevo"
        saveCut.isEnabled = true
        range.isEnabled = true
    }

    override fun onPause() {
        super.onPause()
        pause()
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()
}
