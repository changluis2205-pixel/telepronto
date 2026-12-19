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
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.google.android.material.chip.ChipGroup
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.RangeSlider

/** Reproduce una grabación y permite recortarla (se guarda como archivo nuevo). */
class VideoActivity : AppCompatActivity() {

    private lateinit var video: PlayerView
    private lateinit var player: ExoPlayer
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
            if (player.isPlaying && end > 0 && player.currentPosition >= end) player.seekTo(start.toLong())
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
        play.setOnClickListener { if (player.isPlaying) pause() else resume() }
        saveCut.setOnClickListener { exportCut() }
        range.isEnabled = false
        saveCut.isEnabled = false
        val cardText = findViewById<android.widget.EditText>(R.id.cardText)
        if (audio) findViewById<View>(R.id.videoOnly).visibility = View.GONE
        findViewById<MaterialSwitch>(R.id.swCard).setOnCheckedChangeListener { _, on ->
            cardText.visibility = if (on) View.VISIBLE else View.GONE
        }

        player = ExoPlayer.Builder(this).build()
        video.player = player
        player.setMediaItem(MediaItem.fromUri(uri))
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY && duration == 0) {
                    duration = player.duration.toInt().coerceAtLeast(1)
                    start = 0
                    end = duration
                    range.valueFrom = 0f
                    range.valueTo = duration / 1000f
                    range.values = listOf(0f, duration / 1000f)
                    range.isEnabled = true
                    saveCut.isEnabled = true
                    updateTimes()
                    resume()
                }
                if (state == Player.STATE_ENDED) { player.seekTo(start.toLong()); player.play() }
            }
        })
        player.prepare()

        // Vista previa en vivo de filtros y formato vertical
        if (!audio) {
            val filters = findViewById<ChipGroup>(R.id.filters)
            val vertical = findViewById<MaterialSwitch>(R.id.swVertical)
            val apply = { applyPreview() }
            filters.setOnCheckedStateChangeListener { _, _ -> apply() }
            vertical.setOnCheckedChangeListener { _, _ -> apply() }
        }
        range.addOnChangeListener { s, _, fromUser ->
            if (!fromUser) return@addOnChangeListener
            val a = (s.values[0] * 1000).toInt()
            val b = (s.values[1] * 1000).toInt()
            val movedStart = a != start
            start = a; end = b
            pause()
            player.seekTo((if (movedStart) start else (end - 300).coerceAtLeast(start)).toLong())
            updateTimes()
        }
        main.post(loop)
    }

    private fun currentFilter() = when (findViewById<ChipGroup>(R.id.filters).checkedChipId) {
        R.id.f1 -> 1; R.id.f2 -> 2; R.id.f3 -> 3; R.id.f4 -> 4; else -> 0
    }

    private fun applyPreview() {
        try {
            player.setVideoEffects(Editor.previewEffects(currentFilter(), findViewById<MaterialSwitch>(R.id.swVertical).isChecked))
        } catch (e: Exception) { }
    }

    private fun resume() {
        if (player.currentPosition < start || player.currentPosition >= end) player.seekTo(start.toLong())
        player.play()
        play.setImageResource(R.drawable.ic_pause)
    }

    private fun pause() {
        player.pause()
        play.setImageResource(R.drawable.ic_play)
    }

    private fun updateTimes() {
        times.text = getString(R.string.trim_times, Gallery.time(start.toLong()), Gallery.time(end.toLong()), Gallery.time((end - start).toLong()))
    }

    private fun exportCut() {
        pause()
        saveCut.isEnabled = false
        range.isEnabled = false
        saveCut.setText(R.string.processing)
        val filter = currentFilter()
        val opts = EditOptions(
            startMs = start.toLong(),
            endMs = end.toLong(),
            removeSilence = findViewById<MaterialSwitch>(R.id.swSilence).isChecked,
            filter = filter,
            vertical = findViewById<MaterialSwitch>(R.id.swVertical).isChecked,
            endCard = findViewById<MaterialSwitch>(R.id.swCard).isChecked,
            cardText = findViewById<android.widget.EditText>(R.id.cardText).text.toString()
        )
        Thread {
            val comp = try { Editor.buildEdit(this, uri, audio, opts) } catch (e: Exception) { null }
            runOnUiThread {
                if (comp == null) { toast(getString(R.string.edit_error)); resetButton(); return@runOnUiThread }
                try {
                    Editor.export(this, comp, audio, "_editado") { ok ->
                        toast(getString(if (ok) R.string.edited_saved else R.string.edit_error))
                        if (ok) finish() else resetButton()
                    }
                } catch (e: Exception) {
                    toast(getString(R.string.edit_error)); resetButton()
                }
            }
        }.start()
    }

    private fun resetButton() {
        saveCut.setText(R.string.save_new)
        saveCut.isEnabled = true
        range.isEnabled = true
    }

    override fun onPause() {
        super.onPause()
        pause()
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        player.release()
        super.onDestroy()
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()
}
