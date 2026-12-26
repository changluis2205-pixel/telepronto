package app.telepronto

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var store: ScriptStore
    private lateinit var settings: Settings
    private lateinit var chips: ChipGroup
    private lateinit var titleEt: EditText
    private lateinit var bodyEt: EditText
    private lateinit var statsTv: TextView
    private var current: Script? = null
    private var loading = false

    private val openDoc = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            val txt = try {
                contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            } catch (e: Exception) { null }
            if (txt.isNullOrBlank()) toast(getString(R.string.err_read_file)) else newScript(getString(R.string.imported), txt)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        store = ScriptStore(this)
        settings = Settings(this)
        chips = findViewById(R.id.chips)
        titleEt = findViewById(R.id.title)
        bodyEt = findViewById(R.id.body)
        statsTv = findViewById(R.id.stats)

        if (store.all().isEmpty()) store.upsert(Script.create(getString(R.string.first_script), getString(R.string.welcome)))
        open(store.get(settings.lastScriptId) ?: store.all().first())
        handleShare(intent)

        titleEt.doAfterTextChanged {
            if (!loading) { current?.title = it.toString(); persist(); renderChips() }
        }
        bodyEt.doAfterTextChanged {
            if (!loading) { current?.body = it.toString(); persist() }
            updateStats()
        }

        findViewById<android.view.View>(R.id.btnVideos).setOnClickListener {
            startActivity(Intent(this, VideosActivity::class.java))
        }
        val body = findViewById<android.view.View>(R.id.settingsBody)
        val chevron = findViewById<android.view.View>(R.id.settingsChevron)
        findViewById<android.view.View>(R.id.settingsHeader).setOnClickListener {
            val open = body.visibility != android.view.View.VISIBLE
            body.visibility = if (open) android.view.View.VISIBLE else android.view.View.GONE
            chevron.animate().rotation(if (open) 180f else 0f).setDuration(180).start()
        }
        findViewById<Button>(R.id.btnNew).setOnClickListener { newScript(getString(R.string.new_script), "") }
        findViewById<Button>(R.id.btnImport).setOnClickListener { openDoc.launch(arrayOf("text/*")) }
        findViewById<Button>(R.id.btnDelete).setOnClickListener { confirmDelete() }
        findViewById<android.view.View>(R.id.btnPractice).setOnClickListener { launch(true) }
        findViewById<Button>(R.id.btnRecord).setOnClickListener { launch(false) }
        findViewById<android.view.View>(R.id.btnAudio).setOnClickListener { launch(false, audio = true) }

        setupMenu()
        slider(R.id.sFont, settings.fontSize) { settings.fontSize = it }
        slider(R.id.sSpeed, settings.speed) { settings.speed = it }
        slider(R.id.sMargin, settings.margin) { settings.margin = it }
        slider(R.id.sArea, settings.area) { settings.area = it }
        setupColors()
        switch(R.id.swVoice, settings.voice) { settings.voice = it }
        switch(R.id.swLight, settings.light) { settings.light = it }
        switch(R.id.swFront, settings.front) { settings.front = it }
        switch(R.id.swCountdown, settings.countdown) { settings.countdown = it }
        switch(R.id.swMirror, settings.mirror) { settings.mirror = it }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    override fun onPause() {
        super.onPause()
        persist()
    }

    /** Permite compartir texto desde WhatsApp, Notas, Docs, etc. directo a Telepronto. */
    private fun handleShare(i: Intent?) {
        if (i?.action == Intent.ACTION_SEND) {
            val t = i.getStringExtra(Intent.EXTRA_TEXT)
            if (!t.isNullOrBlank()) newScript(i.getStringExtra(Intent.EXTRA_SUBJECT) ?: getString(R.string.shared), t)
            i.action = null
        }
    }

    private fun slider(id: Int, value: Int, onChange: (Int) -> Unit) {
        val s = findViewById<Slider>(id)
        s.value = value.toFloat().coerceIn(s.valueFrom, s.valueTo)
        s.addOnChangeListener { _, v, _ -> onChange(v.roundToInt()) }
    }

    private fun switch(id: Int, value: Boolean, onChange: (Boolean) -> Unit) {
        val s = findViewById<MaterialSwitch>(id)
        s.isChecked = value
        s.setOnCheckedChangeListener { _, c -> onChange(c) }
    }

    private fun setupColors() {
        val textOpts = intArrayOf(0xFFFFFFFF.toInt(), 0xFFFFE066.toInt(), 0xFF5EE6B8.toInt(), 0xFF7CC8FF.toInt(), 0xFFFF9EC4.toInt(), 0xFF111111.toInt())
        val bandOpts = intArrayOf(0xB3000000.toInt(), 0xE6000000.toInt(), 0xCC1B2A4A.toInt(), 0xCC2B1B3F.toInt(), 0xCC0F3B2E.toInt(), 0xE6F4F4F7.toInt())
        renderSwatches(findViewById(R.id.textColors), textOpts, { settings.textColor }) { settings.textColor = it }
        renderSwatches(findViewById(R.id.bandColors), bandOpts, { settings.bandColor }) { settings.bandColor = it }
        val hlOpts = intArrayOf(0, 0xFFFFE066.toInt(), 0xFF5EE6B8.toInt(), 0xFF7CC8FF.toInt(), 0xFFFF9EC4.toInt(), 0xFFFF6B5E.toInt())
        renderSwatches(findViewById(R.id.hlColors), hlOpts, { settings.hlColor }) { settings.hlColor = it }
        switch(R.id.swKeep, settings.hlKeep) { settings.hlKeep = it; updatePreview() }
        updatePreview()
    }

    private fun renderSwatches(row: android.widget.LinearLayout, opts: IntArray, current: () -> Int, pick: (Int) -> Unit) {
        row.removeAllViews()
        val d = resources.displayMetrics.density
        for (c in opts) {
            val v = android.view.View(this)
            val selected = c == current()
            v.background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                if (c == 0) {
                    setColor(0)
                    setStroke((if (selected) 3 * d else 2 * d).toInt(), if (selected) 0xFF5EE6B8.toInt() else 0xFF9A9DAB.toInt(), 6 * d, 4 * d)
                } else {
                    setColor(c or 0xFF000000.toInt())
                    setStroke((if (selected) 3 * d else 1 * d).toInt(), if (selected) 0xFF5EE6B8.toInt() else 0x55FFFFFF)
                }
            }
            v.contentDescription = getString(R.string.color)
            v.layoutParams = android.widget.LinearLayout.LayoutParams((40 * d).toInt(), (40 * d).toInt()).apply {
                marginEnd = (12 * d).toInt()
            }
            v.setOnClickListener {
                pick(c)
                renderSwatches(row, opts, current, pick)
                updatePreview()
            }
            row.addView(v)
        }
    }

    private fun updatePreview() {
        val p = findViewById<TextView>(R.id.colorPreview)
        p.setTextColor(settings.textColor)
        val sample = getString(R.string.preview_sample)
        val sp = android.text.SpannableString(sample)
        val words = Regex("\\S+").findAll(sample).toList()
        if (settings.hlColor != 0 && words.size >= 4) {
            val a = if (settings.hlKeep) 0 else words[words.size / 3].range.first
            val b = words[words.size / 3 + 1].range.last + 1
            sp.setSpan(android.text.style.ForegroundColorSpan(settings.hlColor), a, b, 0)
        }
        p.text = sp
        p.background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = 18 * resources.displayMetrics.density
            setColor(settings.bandColor)
        }
    }

    private fun open(s: Script) {
        loading = true
        current = s
        titleEt.setText(s.title)
        bodyEt.setText(s.body)
        loading = false
        settings.lastScriptId = s.id
        renderChips()
        updateStats()
    }

    private fun newScript(title: String, body: String) {
        persist()
        val s = Script.create(title, body)
        store.upsert(s)
        open(s)
    }

    private fun persist() {
        current?.let { it.updated = System.currentTimeMillis(); store.upsert(it) }
    }

    private fun renderChips() {
        chips.removeAllViews()
        for (s in store.all().sortedByDescending { it.updated }) {
            val c = Chip(this)
            c.text = s.title.ifBlank { getString(R.string.untitled) }
            c.isCheckable = true
            c.isChecked = s.id == current?.id
            c.setOnClickListener {
                if (s.id != current?.id) {
                    persist()
                    open(store.get(s.id) ?: s)
                } else c.isChecked = true
            }
            chips.addView(c)
        }
    }

    private fun updateStats() {
        val words = bodyEt.text.split(Regex("\\s+")).count { it.isNotBlank() }
        val secs = (words / resources.getInteger(R.integer.wpm).toFloat() * 60f).roundToInt()
        statsTv.text = getString(R.string.stats, words, "${secs / 60}:${"%02d".format(secs % 60)}")
    }

    private fun confirmDelete() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.delete_script_q)
            .setMessage(R.string.cant_undo)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.erase) { _, _ ->
                current?.let { store.delete(it.id) }
                current = null
                if (store.all().isEmpty()) store.upsert(Script.create(getString(R.string.new_script), ""))
                open(store.all().maxBy { it.updated })
            }
            .show()
    }

    private fun launch(practice: Boolean, audio: Boolean = false) {
        persist()
        val s = current ?: return
        if (s.body.isBlank()) { toast(getString(R.string.write_first)); return }
        if (settings.voice && !VoiceModel.ready(this) && ScriptTracker.isSpanish(s.body)) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.voice_title)
                .setMessage(R.string.voice_ask)
                .setNegativeButton(R.string.voice_skip) { _, _ -> openPrompter(s, practice, audio) }
                .setPositiveButton(R.string.voice_download) { _, _ -> downloadVoice { openPrompter(s, practice, audio) } }
                .show()
            return
        }
        openPrompter(s, practice, audio)
    }

    // ---------- Menú lateral ----------

    private fun setupMenu() {
        val drawer = findViewById<androidx.drawerlayout.widget.DrawerLayout>(R.id.drawer)
        val nav = findViewById<com.google.android.material.navigation.NavigationView>(R.id.nav)
        findViewById<android.view.View>(R.id.btnMenu).setOnClickListener {
            hideKeyboard()
            drawer.open()
        }
        val version = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "" }
        nav.menu.findItem(R.id.navVersion).title = "Telepronto $version"
        nav.setNavigationItemSelectedListener {
            drawer.close()
            when (it.itemId) {
                R.id.navVideos -> startActivity(Intent(this, VideosActivity::class.java))
                R.id.navVoice -> if (VoiceModel.ready(this)) toast(getString(R.string.voice_ready)) else downloadVoice { }
                R.id.navHelp -> info(R.string.nav_help, R.string.help_text)
                R.id.navPrivacy -> info(R.string.nav_privacy, R.string.privacy_text)
                R.id.navShare -> startActivity(Intent.createChooser(
                    Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, getString(R.string.share_text, SHARE_URL)), null))
            }
            true
        }
        val back = object : androidx.activity.OnBackPressedCallback(false) {
            override fun handleOnBackPressed() = drawer.close()
        }
        onBackPressedDispatcher.addCallback(this, back)
        drawer.addDrawerListener(object : androidx.drawerlayout.widget.DrawerLayout.SimpleDrawerListener() {
            override fun onDrawerOpened(v: android.view.View) { back.isEnabled = true }
            override fun onDrawerClosed(v: android.view.View) { back.isEnabled = false }
        })
    }

    private fun hideKeyboard() {
        currentFocus?.let {
            getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.hideSoftInputFromWindow(it.windowToken, 0)
        }
    }

    private fun info(title: Int, message: Int) {
        MaterialAlertDialogBuilder(this).setTitle(title).setMessage(message).setPositiveButton(R.string.understood, null).show()
    }

    private fun downloadVoice(then: () -> Unit) {
        val d = resources.displayMetrics.density
        val bar = com.google.android.material.progressindicator.LinearProgressIndicator(this).apply { max = 100 }
        val box = android.widget.FrameLayout(this).apply {
            setPadding((24 * d).toInt(), (20 * d).toInt(), (24 * d).toInt(), 0)
            addView(bar)
        }
        var cancel: () -> Unit = {}
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.voice_downloading)
            .setMessage(R.string.voice_once)
            .setView(box)
            .setCancelable(false)
            .setNegativeButton(R.string.cancel) { _, _ -> cancel() }
            .show()
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        cancel = VoiceModel.download(this, { bar.setProgressCompat(it, true) }) { ok ->
            if (isDestroyed) return@download
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            dialog.dismiss()
            if (ok) { toast(getString(R.string.voice_ready)); then() } else info(R.string.voice_title, R.string.voice_failed)
        }
    }

    private fun openPrompter(s: Script, practice: Boolean, audio: Boolean) {
        startActivity(
            Intent(this, PrompterActivity::class.java)
                .putExtra("id", s.id)
                .putExtra("practice", practice)
                .putExtra("audio", audio)
        )
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()

    private companion object {
        // Cuando esté en Google Play, cambiar por el enlace de la ficha
        const val SHARE_URL = "https://github.com/changluis2205-pixel/telepronto/releases/download/ultima/Telepronto.apk"
    }

}
