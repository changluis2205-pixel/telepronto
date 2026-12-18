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
            if (txt.isNullOrBlank()) toast("No se pudo leer el archivo") else newScript("Importado", txt)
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

        if (store.all().isEmpty()) store.upsert(Script.create("Mi primer guion", WELCOME))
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
        findViewById<Button>(R.id.btnNew).setOnClickListener { newScript("Nuevo guion", "") }
        findViewById<Button>(R.id.btnImport).setOnClickListener { openDoc.launch(arrayOf("text/*")) }
        findViewById<Button>(R.id.btnDelete).setOnClickListener { confirmDelete() }
        findViewById<android.view.View>(R.id.btnPractice).setOnClickListener { launch(true) }
        findViewById<Button>(R.id.btnRecord).setOnClickListener { launch(false) }
        findViewById<android.view.View>(R.id.btnAudio).setOnClickListener { launch(false, audio = true) }

        slider(R.id.sFont, settings.fontSize) { settings.fontSize = it }
        slider(R.id.sSpeed, settings.speed) { settings.speed = it }
        slider(R.id.sMargin, settings.margin) { settings.margin = it }
        slider(R.id.sArea, settings.area) { settings.area = it }
        setupColors()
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
            if (!t.isNullOrBlank()) newScript(i.getStringExtra(Intent.EXTRA_SUBJECT) ?: "Compartido", t)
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
            v.contentDescription = "Color"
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
        val sample = "Así se verá tu guion mientras lees"
        val sp = android.text.SpannableString(sample)
        if (settings.hlColor != 0) {
            val a = if (settings.hlKeep) 0 else sample.indexOf("guion")
            sp.setSpan(android.text.style.ForegroundColorSpan(settings.hlColor), a, sample.indexOf(" mientras"), 0)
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
            c.text = s.title.ifBlank { "Sin título" }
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
        val secs = (words / 140f * 60f).roundToInt()
        statsTv.text = "$words palabras  ·  ≈ ${secs / 60}:${"%02d".format(secs % 60)} min a ritmo natural"
    }

    private fun confirmDelete() {
        MaterialAlertDialogBuilder(this)
            .setTitle("¿Borrar este guion?")
            .setMessage("No se puede deshacer.")
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Borrar") { _, _ ->
                current?.let { store.delete(it.id) }
                current = null
                if (store.all().isEmpty()) store.upsert(Script.create("Nuevo guion", ""))
                open(store.all().maxBy { it.updated })
            }
            .show()
    }

    private fun launch(practice: Boolean, audio: Boolean = false) {
        persist()
        val s = current ?: return
        if (s.body.isBlank()) { toast("Escribe tu guion primero"); return }
        startActivity(
            Intent(this, PrompterActivity::class.java)
                .putExtra("id", s.id)
                .putExtra("practice", practice)
                .putExtra("audio", audio)
        )
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()

    companion object {
        const val WELCOME = "Hola. Este es tu teleprompter.\n\n" +
            "Escribe o pega tu guion, elige el tamaño de letra y la velocidad, y toca Grabar.\n\n" +
            "Mientras grabas, toca el texto para pausarlo o seguir. Arrástralo con el dedo para retroceder o adelantar.\n\n" +
            "Al terminar puedes revisar la toma y elegir Guardar o Repetir. Tus videos quedan en Mis videos, sin marca de agua.\n\n" +
            "Mira la franja verde a la izquierda: esa es tu línea de lectura. Lee siempre a esa altura, cerca de la cámara, y tus ojos parecerán mirar al público."
    }
}
