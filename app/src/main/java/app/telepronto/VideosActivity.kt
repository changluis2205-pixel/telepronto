package app.telepronto

import android.Manifest
import android.app.RecoverableSecurityException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Size
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/** Lista de videos y audios grabados con Telepronto: ver, recortar, compartir y eliminar. */
class VideosActivity : AppCompatActivity() {

    private lateinit var list: LinearLayout
    private lateinit var count: TextView
    private val pool = Executors.newFixedThreadPool(2)
    private var pendingDelete: Uri? = null
    private val selected = ArrayList<VideoItem>()
    private var busy = false

    private val readPerm =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO else Manifest.permission.READ_EXTERNAL_STORAGE

    private val askRead = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { load() }

    private val deleteReq = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == RESULT_OK) {
            // En Android 10 hay que volver a borrar tras recibir el permiso
            if (Build.VERSION.SDK_INT == 29) pendingDelete?.let { try { contentResolver.delete(it, null, null) } catch (e: Exception) { } }
            toast(getString(R.string.deleted))
        }
        pendingDelete = null
        load()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_videos)
        list = findViewById(R.id.list)
        count = findViewById(R.id.count)
        findViewById<View>(R.id.back).setOnClickListener { finish() }
        findViewById<View>(R.id.joinCancel).setOnClickListener { selected.clear(); load() }
        findViewById<View>(R.id.joinBtn).setOnClickListener { join() }

        val perms = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, readPerm) != PackageManager.PERMISSION_GRANTED) perms += readPerm
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) perms += Manifest.permission.READ_MEDIA_AUDIO
        if (perms.isNotEmpty()) askRead.launch(perms.toTypedArray())
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    override fun onDestroy() {
        pool.shutdownNow()
        super.onDestroy()
    }

    private fun load() {
        pool.execute {
            val items = Gallery.list(this)
            runOnUiThread { render(items) }
        }
    }

    private fun render(items: List<VideoItem>) {
        list.removeAllViews()
        selected.retainAll { s -> items.any { it.uri == s.uri } }
        findViewById<View>(R.id.joinHint).visibility = if (items.size >= 2 && selected.isEmpty()) View.VISIBLE else View.GONE
        updateJoinBar()
        count.text = if (items.isEmpty()) "" else items.size.toString()
        if (items.isEmpty()) {
            list.addView(TextView(this).apply {
                text = getString(R.string.empty_recordings)
                setTextColor(0xFF9A9DAB.toInt())
                textSize = 16f
                gravity = Gravity.CENTER
                setPadding(24, 160, 24, 0)
            })
            return
        }
        val fmt = SimpleDateFormat("d MMM yyyy · HH:mm", Locale.getDefault())
        val inf = LayoutInflater.from(this)
        for (v in items) {
            val row = inf.inflate(R.layout.item_video, list, false)
            row.findViewById<TextView>(R.id.name).text = fmt.format(Date(v.added * 1000))
            row.findViewById<TextView>(R.id.meta).text =
                getString(if (v.audio) R.string.kind_audio else R.string.kind_video) + " · " + Gallery.size(v.size)
            row.findViewById<TextView>(R.id.duration).text = Gallery.time(v.durationMs)
            val thumb = row.findViewById<ImageView>(R.id.thumb)
            if (v.audio) {
                row.findViewById<View>(R.id.kind).visibility = View.VISIBLE
            } else {
                pool.execute {
                    val bmp = try { contentResolver.loadThumbnail(v.uri, Size(300, 400), null) } catch (e: Exception) { null }
                    if (bmp != null) runOnUiThread { thumb.setImageBitmap(bmp) }
                }
            }
            val isSel = selected.any { it.uri == v.uri }
            if (isSel) row.background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 22 * resources.displayMetrics.density
                setColor(0xFF1C2A26.toInt())
                setStroke((2 * resources.displayMetrics.density).toInt(), 0xFF5EE6B8.toInt())
            }
            val tap = View.OnClickListener { if (selected.isNotEmpty()) toggle(v) else open(v) }
            val hold = View.OnLongClickListener { toggle(v); true }
            row.setOnClickListener(tap)
            row.setOnLongClickListener(hold)
            row.findViewById<View>(R.id.thumbBox).setOnClickListener(tap)
            row.findViewById<View>(R.id.thumbBox).setOnLongClickListener(hold)
            row.findViewById<View>(R.id.aCut).setOnClickListener { open(v) }
            row.findViewById<View>(R.id.aShare).setOnClickListener { share(this, v) }
            row.findViewById<View>(R.id.aDelete).setOnClickListener { confirmDelete(v) }
            list.addView(row)
        }
    }

    private fun toggle(v: VideoItem) {
        if (busy) return
        val i = selected.indexOfFirst { it.uri == v.uri }
        if (i >= 0) selected.removeAt(i)
        else {
            if (selected.isNotEmpty() && selected.first().audio != v.audio) { toast(getString(R.string.join_mix)); return }
            selected += v
        }
        load()
    }

    private fun updateJoinBar() {
        val bar = findViewById<View>(R.id.joinBar)
        bar.visibility = if (selected.isEmpty()) View.GONE else View.VISIBLE
        val btn = findViewById<com.google.android.material.button.MaterialButton>(R.id.joinBtn)
        btn.text = getString(R.string.join_n, selected.size)
        btn.isEnabled = selected.size >= 2 && !busy
    }

    private fun join() {
        if (selected.size < 2 || busy) return
        busy = true
        val btn = findViewById<com.google.android.material.button.MaterialButton>(R.id.joinBtn)
        btn.isEnabled = false
        btn.setText(R.string.joining)
        val audio = selected.first().audio
        try {
            Editor.export(this, Editor.buildJoin(selected.map { it.uri }), audio, "_unido") { ok ->
                busy = false
                toast(getString(if (ok) R.string.joined else R.string.join_error))
                if (ok) selected.clear()
                load()
            }
        } catch (e: Exception) {
            busy = false
            toast(getString(R.string.join_error))
            load()
        }
    }

    private fun open(v: VideoItem) {
        startActivity(
            Intent(this, VideoActivity::class.java)
                .putExtra("uri", v.uri.toString())
                .putExtra("audio", v.audio)
                .putExtra("name", v.name)
        )
    }

    private fun confirmDelete(v: VideoItem) {
        MaterialAlertDialogBuilder(this)
            .setTitle(if (v.audio) R.string.delete_audio_q else R.string.delete_video_q)
            .setMessage(R.string.delete_msg)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ -> delete(v.uri) }
            .show()
    }

    private fun delete(uri: Uri) {
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                // Si el archivo es nuestro se borra directo; si no, Android pide confirmar
                val n = try { contentResolver.delete(uri, null, null) } catch (e: SecurityException) { 0 }
                if (n > 0) { toast(getString(R.string.deleted)); load(); return }
                val pi = MediaStore.createDeleteRequest(contentResolver, listOf(uri))
                deleteReq.launch(IntentSenderRequest.Builder(pi.intentSender).build())
            } else {
                contentResolver.delete(uri, null, null)
                toast(getString(R.string.deleted))
                load()
            }
        } catch (e: RecoverableSecurityException) {
            pendingDelete = uri
            deleteReq.launch(IntentSenderRequest.Builder(e.userAction.actionIntent.intentSender).build())
        } catch (e: Exception) {
            toast(getString(R.string.delete_error))
        }
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()

    companion object {
        fun share(a: AppCompatActivity, v: VideoItem) = share(a, v.uri, v.audio)

        fun share(a: AppCompatActivity, uri: Uri, audio: Boolean) {
            val i = Intent(Intent.ACTION_SEND)
                .setType(if (audio) "audio/mp4" else "video/mp4")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            a.startActivity(Intent.createChooser(i, a.getString(R.string.share)))
        }
    }
}
