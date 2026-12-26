package app.telepronto

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.TypedValue
import android.view.Choreographer
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.widget.SeekBar
import android.widget.Button
import android.net.Uri
import java.io.File
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.ui.PlayerView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class PrompterActivity : AppCompatActivity() {

    private lateinit var settings: Settings
    private lateinit var root: FrameLayout
    private lateinit var preview: PreviewView
    private lateinit var panel: FrameLayout
    private lateinit var scroll: ScrollView
    private lateinit var text: TextView
    private lateinit var guide: View
    private lateinit var dim: View
    private lateinit var timerTv: TextView
    private lateinit var countdownTv: TextView
    private lateinit var speedTv: TextView
    private lateinit var sizeTv: TextView
    private lateinit var recInner: View
    private lateinit var playPause: ImageButton
    private lateinit var flip: ImageButton
    private lateinit var reviewLayer: View
    private lateinit var reviewVideo: PlayerView
    private lateinit var reviewSeek: SeekBar
    private lateinit var reviewPlay: ImageButton
    private lateinit var reviewTime: TextView
    private var player: ExoPlayer? = null
    private var seeking = false
    private var resumeAfterSeek = false
    private lateinit var btnSave: Button
    private lateinit var btnRetake: Button
    private lateinit var reviewTitle: TextView
    private val take by lazy { File(cacheDir, "toma.mp4") }

    private var practice = false
    private var audioMode = false
    private var audioRec: MediaRecorder? = null
    private val takeAudio by lazy { File(cacheDir, "toma.m4a") }
    private val currentTake get() = if (audioMode) takeAudio else take
    private var useFront = true
    private var cameraProvider: ProcessCameraProvider? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    private var recStart = 0L
    private var counting = false

    private var scrolling = false

    // ---- Sigue tu voz ----
    private var voiceOn = false
    @Volatile private var lastVoiceAt = 0L
    @Volatile private var noiseFloor = 0.02
    private var gate = 1f
    private var levelRec: AudioRecord? = null
    @Volatile private var levelRunning = false
    // Seguimiento palabra por palabra (guiones en español); si no se puede, queda el modo por volumen
    private var tracker: ScriptTracker? = null
    private var voiceModel: org.vosk.Model? = null
    private var follow: VoiceFollow? = null
    private var needFollow = false
    private var glide = 0f
    private var takeId = 0
    private var cues: List<ScriptTracker.Cue> = emptyList()
    private lateinit var subView: SubtitleView

    private var touching = false
    private var touchY = 0
    private var pos = 0f
    private var lastFrame = 0L
    private val main = Handler(Looper.getMainLooper())

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(t: Long) {
            if (lastFrame != 0L && scrolling && !touching) {
                val dt = (t - lastFrame) / 1_000_000_000f
                if (follow != null) followStep(dt.coerceAtMost(0.1f))
                else {
                if (voiceOn) {
                    val talking = SystemClock.elapsedRealtime() - lastVoiceAt < 650
                    val target = if (talking) 1f else 0f
                    gate += (target - gate) * 0.18f
                    guide.alpha = 0.35f + 0.65f * gate
                } else gate = 1f
                pos += pxPerSecond() * dt * gate
                val max = (text.height - scroll.height).coerceAtLeast(0).toFloat()
                if (pos >= max) { pos = max; setScrolling(false) }
                }
                scroll.scrollTo(0, pos.toInt())
            }
            updateHighlight()
            lastFrame = t
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!isRecording()) return
            val s = ((SystemClock.elapsedRealtime() - recStart) / 1000).toInt()
            timerTv.text = "● %02d:%02d".format(s / 60, s % 60)
            main.postDelayed(this, 500)
        }
    }

    private val askPerms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (practice) return@registerForActivityResult
        if (audioMode) { if (r[Manifest.permission.RECORD_AUDIO] == false) toast(getString(R.string.no_mic_audio)); return@registerForActivityResult }
        if (r[Manifest.permission.CAMERA] == true || has(Manifest.permission.CAMERA)) startCamera()
        else toast(getString(R.string.no_cam))
        if (r[Manifest.permission.RECORD_AUDIO] == false) toast(getString(R.string.no_mic_video))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_prompter)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        settings = Settings(this)
        practice = intent.getBooleanExtra("practice", false)
        audioMode = intent.getBooleanExtra("audio", false)
        voiceOn = settings.voice
        useFront = settings.front

        root = findViewById(R.id.root)
        preview = findViewById(R.id.preview)
        panel = findViewById(R.id.panel)
        scroll = findViewById(R.id.scroll)
        text = findViewById(R.id.text)
        guide = findViewById(R.id.guide)
        dim = findViewById(R.id.dim)
        panel.clipToOutline = true
        panel.background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = dp(26).toFloat()
            setColor(settings.bandColor)
            setStroke(dp(1), 0x1FFFFFFF)
        }
        text.setTextColor(settings.textColor)
        // Con texto oscuro sobre fondo claro, la sombra se ve mal
        if (android.graphics.Color.luminance(settings.textColor) < 0.3f) text.setShadowLayer(0f, 0f, 0f, 0)
        timerTv = findViewById(R.id.timer)
        countdownTv = findViewById(R.id.countdown)
        speedTv = findViewById(R.id.speedTv)
        sizeTv = findViewById(R.id.sizeTv)
        recInner = findViewById(R.id.recInner)
        playPause = findViewById(R.id.playPause)
        flip = findViewById(R.id.flip)
        reviewLayer = findViewById(R.id.reviewLayer)
        reviewVideo = findViewById(R.id.reviewVideo)
        setupReview()
        setupSubtitles()
        btnSave = findViewById(R.id.btnSave)
        btnRetake = findViewById(R.id.btnRetake)
        reviewTitle = findViewById(R.id.reviewTitle)
        btnSave.setOnClickListener { saveTake() }
        btnRetake.setOnClickListener { closeReview() }

        val body = ScriptStore(this).get(intent.getStringExtra("id"))?.body ?: ""
        text.setText(body, TextView.BufferType.SPANNABLE)
        if (voiceOn && VoiceModel.ready(this) && ScriptTracker.isSpanish(body)) {
            VoiceModel.load(this) { m ->
                if (isDestroyed) return@load
                if (m == null) { toast(getString(R.string.voice_fallback)); return@load }
                val tr = ScriptTracker(body, VoskVocabulary(m))
                if (tr.size() == 0) return@load
                tracker = tr
                voiceModel = m
                if (needFollow) startFollow()
            }
        }
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, settings.fontSize.toFloat())
        if (settings.mirror) text.scaleX = -1f
        updateLabels()

        root.post { layoutPanel() }

        setupTouch()
        findViewById<View>(R.id.close).setOnClickListener { finish() }
        findViewById<View>(R.id.restart).setOnClickListener { toTop() }
        findViewById<View>(R.id.rec).setOnClickListener { onRecPressed() }
        playPause.setOnClickListener { setScrolling(!scrolling) }
        findViewById<View>(R.id.speedDown).setOnClickListener { changeSpeed(-1) }
        findViewById<View>(R.id.speedUp).setOnClickListener { changeSpeed(1) }
        findViewById<View>(R.id.sizeDown).setOnClickListener { changeSize(-2) }
        findViewById<View>(R.id.sizeUp).setOnClickListener { changeSize(2) }
        flip.setOnClickListener {
            if (recording == null && !practice) {
                useFront = !useFront
                bindCamera()
            }
        }

        if (audioMode) {
            flip.visibility = View.GONE
            preview.visibility = View.GONE
            root.setBackgroundColor(0xFF0E0F13.toInt())
            if (!has(Manifest.permission.RECORD_AUDIO)) askPerms.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
        } else if (practice) {
            if (voiceOn && !has(Manifest.permission.RECORD_AUDIO)) askPerms.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
            flip.visibility = View.GONE
            preview.visibility = View.GONE
            root.setBackgroundColor(0xFF0E0F13.toInt())
        } else {
            val need = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
            if (need.all { has(it) }) startCamera() else askPerms.launch(need)
        }

        Choreographer.getInstance().postFrameCallback(frame)
    }

    // ---------- Texto ----------

    /** Ubica el texto arriba, pegado a la cámara, con la línea de lectura a un tercio. */
    private fun layoutPanel() {
        val h = if (practice || audioMode) root.height - dp(220) else root.height * settings.area / 100
        panel.layoutParams = panel.layoutParams.apply { height = h }
        val side = root.width * settings.margin / 100 + dp(18)
        val readLine = h / 3
        text.setPadding(side, readLine, side, h)
        // Atenúa las líneas ya leídas y las que vienen; la línea actual queda brillante
        val focusEnd = ((readLine + text.lineHeight * 2.2f) / h).coerceAtMost(0.95f)
        dim.background = android.graphics.drawable.GradientDrawable().apply {
            orientation = android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM
            setColors(
                intArrayOf(dimColor(0xCC), dimColor(0x00), dimColor(0x00), dimColor(0xB3)),
                floatArrayOf(0f, (readLine - dp(6)).toFloat() / h, focusEnd, 1f)
            )
        }
        (guide.layoutParams as FrameLayout.LayoutParams).topMargin = readLine + dp(2)
        guide.requestLayout()
        panel.requestLayout()
    }

    // ---------- Color al llegar a la línea de lectura ----------

    private val hlSpan by lazy { android.text.style.ForegroundColorSpan(settings.hlColor) }
    private var hlLine = -1

    private fun updateHighlight() {
        if (settings.hlColor == 0) return
        val layout = text.layout ?: return
        val sp = text.text as? android.text.Spannable ?: return
        val tr = tracker
        val line = if (follow != null && scrolling && !touching && tr != null) layout.getLineForOffset(tr.nextOffset())
        else layout.getLineForVertical(scroll.scrollY + text.lineHeight / 2)
        if (line == hlLine) return
        hlLine = line
        val start = if (settings.hlKeep) 0 else layout.getLineStart(line)
        val end = layout.getLineEnd(line)
        sp.removeSpan(hlSpan)
        if (end > start) sp.setSpan(hlSpan, start, end, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    private fun dimColor(alpha: Int): Int = (settings.bandColor and 0x00FFFFFF) or (alpha shl 24)

    private fun pxPerSecond(): Float = settings.speed * 0.12f * text.textSize

    private fun setScrolling(on: Boolean) {
        if (on) pos = scroll.scrollY.toFloat()
        scrolling = on
        playPause.setImageResource(if (on) R.drawable.ic_pause else R.drawable.ic_play)
    }

    // ---------- Seguimiento palabra por palabra ----------

    /** Lleva a la línea de lectura la palabra que toca decir, con un movimiento suave. */
    private fun followStep(dt: Float) {
        val layout = text.layout ?: return
        val off = tracker?.nextOffset() ?: return
        val line = layout.getLineForOffset(off)
        val a = layout.getLineStart(line)
        val b = layout.getLineEnd(line)
        val part = if (b > a) (off - a).toFloat() / (b - a) else 0f
        val h = layout.getLineBottom(line) - layout.getLineTop(line)
        val max = (text.height - scroll.height).coerceAtLeast(0).toFloat()
        // Avanza parejo dentro de la línea, no de línea en línea
        val target = (layout.getLineTop(line) + h * part).coerceAtMost(max)
        // Solo sube si de verdad volviste a una frase anterior; nunca por un ajuste pequeño
        val goal = if (target < pos && pos - target < h * 1.5f) pos else target
        // Movimiento sin rebote: se acerca y se detiene
        val want = ((goal - pos) * 2f).coerceIn(-8f * h, 4f * h)
        glide += (want - glide) * (dt * 8f).coerceAtMost(1f)
        pos = (pos + glide * dt).coerceIn(0f, max)
        guide.alpha = 1f
        scroll.scrollTo(0, pos.toInt())
    }

    private fun startFollow() {
        needFollow = true
        val m = voiceModel ?: return
        val tr = tracker ?: return
        if (follow != null || !has(Manifest.permission.RECORD_AUDIO)) return
        // Ensayar: este micrófono reemplaza al medidor de volumen
        if (levelRunning) stopLevelMeter()
        tr.newTake()
        syncTracker()
        val src = if (practice || audioMode) MediaRecorder.AudioSource.MIC else MediaRecorder.AudioSource.CAMCORDER
        lateinit var f: VoiceFollow
        val id = takeId
        val body = text.text.toString()
        f = VoiceFollow(m, tr, src, { scrolling && !touching }, { onLevel(it) }, {
            main.post {
                if (follow === f) {
                    follow = null
                    toast(getString(R.string.voice_fallback))
                    if (practice) startLevelMeter()
                }
            }
        }, { words, began -> if (!practice && !audioMode) makeCues(id, body, m, words, began) })
        follow = f
        f.start()
    }

    /** Arma los subtítulos con las palabras del guion. Corre en el hilo de la voz. */
    private fun makeCues(id: Int, body: String, m: org.vosk.Model, words: List<HeardWord>, began: Long) {
        val list = try {
            ScriptTracker.subtitles(
                body, VoskVocabulary(m), words.map { it.word },
                LongArray(words.size) { words[it].start }, LongArray(words.size) { words[it].end }
            )
        } catch (e: Throwable) { emptyList() }
        main.post {
            if (isDestroyed || id != takeId) return@post
            // Pasa del reloj del micrófono al del video
            val shift = began - recStart
            for (c in list) {
                c.start = (c.start + shift).coerceAtLeast(0)
                c.end = (c.end + shift).coerceAtLeast(c.start)
                for (i in c.at.indices) c.at[i] = c.at[i] + shift
            }
            cues = list
            refreshSubtitles()
        }
    }

    private fun refreshSubtitles() {
        val on = cues.isNotEmpty() && !audioMode
        findViewById<View>(R.id.subRow).visibility = if (on) View.VISIBLE else View.GONE
        subView.cues = cues
        subView.style = if (on) settings.subStyle else SubtitleArt.NONE
        subView.position = settings.subPos
        subView.invalidate()
        val chips = intArrayOf(R.id.sub0, R.id.sub1, R.id.sub2, R.id.sub3)
        findViewById<com.google.android.material.chip.ChipGroup>(R.id.subStyles).check(chips[settings.subStyle.coerceIn(0, 3)])
        val pos = findViewById<Button>(R.id.subPos)
        pos.setText(when (settings.subPos) { 1 -> R.string.sub_middle; 2 -> R.string.sub_top; else -> R.string.sub_bottom })
        pos.isEnabled = settings.subStyle != 0
    }

    private fun setupSubtitles() {
        subView = findViewById(R.id.subView)
        listOf(R.id.sub0, R.id.sub1, R.id.sub2, R.id.sub3).forEachIndexed { i, chip ->
            findViewById<View>(chip).setOnClickListener { settings.subStyle = i; refreshSubtitles() }
        }
        findViewById<View>(R.id.subPos).setOnClickListener { settings.subPos = (settings.subPos + 1) % 3; refreshSubtitles() }
    }

    private fun stopFollow() {
        needFollow = false
        follow?.stop()
        follow = null
    }

    /** Si moviste el texto a mano, el seguimiento parte desde la línea que quedó en la guía. */
    private fun syncTracker() {
        val layout = text.layout ?: return
        val line = layout.getLineForVertical(scroll.scrollY + text.lineHeight / 2)
        tracker?.moveTo(layout.getLineStart(line))
        glide = 0f
    }

    private fun toTop() {
        tracker?.moveTo(0)
        glide = 0f
        pos = 0f
        scroll.scrollTo(0, 0)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupTouch() {
        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                setScrolling(!scrolling)
                return true
            }
        })
        scroll.setOnTouchListener { _, e ->
            gd.onTouchEvent(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { touching = true; touchY = scroll.scrollY }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    touching = false
                    scroll.post {
                        pos = scroll.scrollY.toFloat()
                        if (kotlin.math.abs(scroll.scrollY - touchY) > text.lineHeight / 2) syncTracker()
                    }
                }
            }
            false
        }
    }

    private fun changeSpeed(d: Int) {
        settings.speed = (settings.speed + d).coerceIn(1, 20)
        updateLabels()
    }

    private fun changeSize(d: Int) {
        settings.fontSize = (settings.fontSize + d).coerceIn(18, 72)
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, settings.fontSize.toFloat())
        updateLabels()
        hlLine = -1
        text.post { layoutPanel() }
    }

    private fun updateLabels() {
        speedTv.text = getString(R.string.speed_label, settings.speed)
        sizeTv.text = "Aa ${settings.fontSize}"
    }

    // ---------- Cámara ----------

    private fun has(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun startCamera() {
        val f = ProcessCameraProvider.getInstance(this)
        f.addListener({
            cameraProvider = f.get()
            bindCamera()
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCamera() {
        val provider = cameraProvider ?: return
        val pv = Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }
        val quality = QualitySelector.fromOrderedList(
            if (settings.light) listOf(Quality.HD, Quality.SD) else listOf(Quality.FHD, Quality.HD, Quality.SD),
            FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)
        )
        val vc = VideoCapture.withOutput(Recorder.Builder().setQualitySelector(quality).build())
        videoCapture = vc
        val selector = if (useFront) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        try {
            provider.unbindAll()
            provider.bindToLifecycle(this, selector, pv, vc)
        } catch (e: Exception) {
            toast(getString(R.string.cam_error))
        }
    }

    // ---------- Grabación ----------

    private fun onRecPressed() {
        if (counting || reviewLayer.visibility == View.VISIBLE) return
        if (isRecording()) { stopRecording(); return }
        if (audioMode && !has(Manifest.permission.RECORD_AUDIO)) { toast(getString(R.string.need_mic)); return }
        if (!practice && !audioMode && videoCapture == null) { toast(getString(R.string.cam_not_ready)); return }
        setScrolling(false)
        toTop()
        if (settings.countdown) countdown(3) else begin()
    }

    private fun countdown(n: Int) {
        counting = true
        countdownTv.visibility = View.VISIBLE
        countdownTv.text = n.toString()
        countdownTv.scaleX = 1.4f; countdownTv.scaleY = 1.4f; countdownTv.alpha = 0f
        countdownTv.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(300).start()
        main.postDelayed({
            if (isFinishing) return@postDelayed
            if (n > 1) countdown(n - 1) else {
                countdownTv.visibility = View.GONE
                counting = false
                begin()
            }
        }, 1000)
    }

    private fun begin() {
        if (practice) {
            startFollow()
            if (follow == null) startLevelMeter()
            setScrolling(true)
            return
        }
        if (audioMode) startAudio() else startRecording()
    }

    @SuppressLint("MissingPermission")
    private fun startRecording() {
        val vc = videoCapture ?: return
        if (take.exists()) take.delete()
        takeId++
        cues = emptyList()
        val out = FileOutputOptions.Builder(take).build()
        var pending = vc.output.prepareRecording(this, out)
        if (has(Manifest.permission.RECORD_AUDIO)) pending = pending.withAudioEnabled()
        recording = pending.start(ContextCompat.getMainExecutor(this)) { ev ->
            when (ev) {
                is VideoRecordEvent.Start -> {
                    recStart = SystemClock.elapsedRealtime()
                    timerTv.visibility = View.VISIBLE
                    main.post(tick)
                    setRecUi(true)
                    startFollow()
                    setScrolling(true)
                }
                is VideoRecordEvent.Status -> {
                    if (voiceOn && follow == null) onLevel(ev.recordingStats.audioStats.audioAmplitude)
                }
                is VideoRecordEvent.Finalize -> {
                    recording = null
                    stopFollow()
                    if (!ev.hasError() || take.length() > 0) showReview()
                    else toast(getString(R.string.rec_error, ev.error))
                    timerTv.visibility = View.GONE
                    setRecUi(false)
                    setScrolling(false)
                }
                else -> {}
            }
        }
    }

    // ---------- Revisión antes de guardar ----------

    private fun showReview() {
        reviewLayer.visibility = View.VISIBLE
        btnRetake.isEnabled = true
        refreshSubtitles()
        btnSave.isEnabled = true
        btnSave.setText(R.string.save_gallery)
        reviewTitle.setText(if (audioMode) R.string.review_audio else R.string.review_take)
        releasePlayer()
        val p = ExoPlayer.Builder(this).build()
        player = p
        reviewVideo.player = p
        p.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                reviewPlay.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
            }
        })
        p.setMediaItem(MediaItem.fromUri(Uri.fromFile(currentTake)))
        p.prepare()
        p.play()
        main.removeCallbacks(reviewTick)
        main.post(reviewTick)
    }

    private val reviewTick = object : Runnable {
        override fun run() {
            val p = player ?: return
            if (!seeking && p.duration > 0) reviewSeek.progress = (p.currentPosition * 1000 / p.duration).toInt()
            showReviewTime()
            subView.show(p.currentPosition, p.videoSize.width, p.videoSize.height)
            main.postDelayed(this, 50)
        }
    }

    private fun showReviewTime() {
        val p = player ?: return
        val total = p.duration.coerceAtLeast(0)
        reviewTime.text = "${Gallery.time(p.currentPosition.coerceIn(0, maxOf(total, 0)))} / ${Gallery.time(total)}"
    }

    private fun setupReview() {
        reviewSeek = findViewById(R.id.reviewSeek)
        reviewPlay = findViewById(R.id.reviewPlay)
        reviewTime = findViewById(R.id.reviewTime)
        val toggle = View.OnClickListener {
            player?.let { p ->
                if (p.isPlaying) p.pause() else {
                    if (p.playbackState == Player.STATE_ENDED) p.seekTo(0)
                    p.play()
                }
            }
        }
        reviewPlay.setOnClickListener(toggle)
        reviewVideo.setOnClickListener(toggle)
        findViewById<View>(R.id.reviewBack).setOnClickListener { jump(-5000) }
        findViewById<View>(R.id.reviewForward).setOnClickListener { jump(5000) }
        reviewSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(s: SeekBar) {
                val p = player ?: return
                seeking = true
                resumeAfterSeek = p.isPlaying
                p.pause()
                // Mientras arrastras muestra cuadros rápidos; al soltar, el punto exacto
                p.setSeekParameters(SeekParameters.CLOSEST_SYNC)
            }

            override fun onProgressChanged(s: SeekBar, value: Int, fromUser: Boolean) {
                val p = player ?: return
                if (fromUser && p.duration > 0) p.seekTo(p.duration * value / 1000)
            }

            override fun onStopTrackingTouch(s: SeekBar) {
                seeking = false
                val p = player ?: return
                p.setSeekParameters(SeekParameters.EXACT)
                if (p.duration > 0) p.seekTo(p.duration * s.progress / 1000)
                if (resumeAfterSeek) p.play()
            }
        })
    }

    private fun jump(ms: Long) {
        val p = player ?: return
        if (p.duration > 0) p.seekTo((p.currentPosition + ms).coerceIn(0, p.duration))
    }

    private fun releasePlayer() {
        main.removeCallbacks(reviewTick)
        reviewVideo.player = null
        player?.release()
        player = null
        seeking = false
    }

    private fun closeReview() {
        releasePlayer()
        reviewLayer.visibility = View.GONE
        currentTake.delete()
        toTop()
    }

    private fun saveTake() {
        btnSave.isEnabled = false
        btnSave.setText(R.string.saving)
        btnRetake.isEnabled = false
        player?.pause()
        Thread {
            val ok = Gallery.save(this, currentTake, audio = audioMode) != null
            runOnUiThread {
                if (ok && !audioMode && cues.isNotEmpty() && settings.subStyle != SubtitleArt.NONE) {
                    saveSubtitled()
                } else if (ok) {
                    toast(getString(if (audioMode) R.string.audio_saved else R.string.video_saved))
                    closeReview()
                } else {
                    toast(getString(R.string.save_error))
                    btnSave.isEnabled = true
                    btnRetake.isEnabled = true
                    btnSave.setText(R.string.save_gallery)
                }
            }
        }.start()
    }

    /** El original ya está en la galería; esto agrega una copia con subtítulos. */
    private fun saveSubtitled() {
        btnSave.setText(R.string.sub_making)
        findViewById<View>(R.id.subRow).visibility = View.GONE
        val done = { ok: Boolean ->
            if (!isDestroyed) {
                toast(getString(if (ok) R.string.sub_saved else R.string.sub_error))
                closeReview()
                bindCamera()
            }
        }
        try {
            // Suelta el reproductor: algunos teléfonos no pueden abrir el video dos veces
            releasePlayer()
            // Sin cámara ni fondo en movimiento, el teléfono trabaja solo en el video
            cameraProvider?.unbindAll()
            Editor.export(this, Editor.buildSubtitled(Uri.fromFile(take), cues, settings.subStyle, settings.subPos), false, "_subtitulos", done)
        } catch (e: Throwable) {
            done(false)
        }
    }

    /** Recibe un nivel de 0 a 1 y decide si estás hablando, adaptándose al ruido del lugar. */
    private fun onLevel(level: Double): Boolean {
        if (level < noiseFloor * 1.5) noiseFloor = noiseFloor * 0.95 + level * 0.05
        else noiseFloor = (noiseFloor * 0.999 + level * 0.001)
        noiseFloor = noiseFloor.coerceIn(0.005, 0.2)
        val threshold = maxOf(0.035, noiseFloor * 2.8)
        val talking = level > threshold
        if (talking) lastVoiceAt = SystemClock.elapsedRealtime()
        return talking
    }

    /** Para Ensayar: escucha el micrófono solo para medir el volumen (no graba nada). */
    @SuppressLint("MissingPermission")
    private fun startLevelMeter() {
        if (!voiceOn || levelRunning || !has(Manifest.permission.RECORD_AUDIO)) return
        val rate = 16000
        val size = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(2048)
        val rec = try {
            AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size)
        } catch (e: Exception) { return }
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); return }
        levelRec = rec
        levelRunning = true
        rec.startRecording()
        Thread {
            val buf = ShortArray(size / 2)
            while (levelRunning) {
                val n = rec.read(buf, 0, buf.size)
                var peak = 0
                for (i in 0 until n.coerceAtLeast(0)) { val a = kotlin.math.abs(buf[i].toInt()); if (a > peak) peak = a }
                onLevel(peak / 32768.0)
            }
        }.start()
    }

    private fun stopLevelMeter() {
        levelRunning = false
        levelRec?.let { try { it.stop() } catch (e: Exception) { }; it.release() }
        levelRec = null
    }

    private val audioPoll = object : Runnable {
        override fun run() {
            val r = audioRec ?: return
            if (follow == null) try { onLevel(r.maxAmplitude / 32767.0) } catch (e: Exception) { }
            main.postDelayed(this, 80)
        }
    }

    private fun isRecording() = recording != null || audioRec != null

    @Suppress("DEPRECATION")
    private fun startAudio() {
        if (takeAudio.exists()) takeAudio.delete()
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else MediaRecorder()
        try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioEncodingBitRate(128_000)
            r.setAudioSamplingRate(44_100)
            r.setOutputFile(takeAudio.absolutePath)
            r.prepare()
            r.start()
        } catch (e: Exception) {
            r.release(); toast(getString(R.string.mic_error)); return
        }
        audioRec = r
        if (voiceOn) main.post(audioPoll)
        recStart = SystemClock.elapsedRealtime()
        timerTv.visibility = View.VISIBLE
        main.post(tick)
        setRecUi(true)
        startFollow()
        setScrolling(true)
    }

    private fun stopAudio() {
        val r = audioRec ?: return
        stopFollow()
        audioRec = null
        val ok = try { r.stop(); true } catch (e: Exception) { false }
        r.release()
        timerTv.visibility = View.GONE
        setRecUi(false)
        setScrolling(false)
        if (ok && takeAudio.length() > 0) showReview() else toast(getString(R.string.too_short))
    }

    private fun stopRecording() {
        if (audioRec != null) { stopAudio(); return }
        recording?.stop()
    }

    private fun setRecUi(on: Boolean) {
        recInner.setBackgroundResource(if (on) R.drawable.rec_square else R.drawable.rec_dot)
        val s = if (on) 0.55f else 1f
        recInner.animate().scaleX(s).scaleY(s).setDuration(180).start()
        flip.alpha = if (on) 0.35f else 1f
    }

    // ---------- Control remoto / teclas ----------

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        return when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_PAGE_DOWN -> {
                if (event.repeatCount == 0) setScrolling(!scrolling); true
            }
            KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_CAMERA -> {
                if (event.repeatCount == 0) onRecPressed(); true
            }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_PAGE_UP -> {
                pos = (pos - text.lineHeight * 2).coerceAtLeast(0f); scroll.scrollTo(0, pos.toInt()); syncTracker(); true
            }
            else -> super.onKeyDown(keyCode, event)
        }
    }

    override fun onStop() {
        super.onStop()
        player?.pause()
        stopFollow()
        stopLevelMeter()
        stopRecording()
        setScrolling(false)
    }

    override fun onDestroy() {
        Choreographer.getInstance().removeFrameCallback(frame)
        releasePlayer()
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()
}
