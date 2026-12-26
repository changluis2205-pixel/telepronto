package app.telepronto

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

class Script(val id: String, var title: String, var body: String, var updated: Long) {
    companion object {
        fun create(title: String, body: String) =
            Script(UUID.randomUUID().toString(), title, body, System.currentTimeMillis())
    }
}

/** Guarda los guiones en el teléfono. Nada sale del dispositivo. */
class ScriptStore(ctx: Context) {
    private val p = ctx.getSharedPreferences("scripts", Context.MODE_PRIVATE)

    fun all(): List<Script> {
        val arr = try { JSONArray(p.getString("data", "[]")) } catch (e: Exception) { JSONArray() }
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            Script(o.getString("id"), o.optString("title"), o.optString("body"), o.optLong("updated"))
        }
    }

    fun get(id: String?): Script? = all().firstOrNull { it.id == id }

    fun upsert(s: Script) = save(all().filter { it.id != s.id } + s)

    fun delete(id: String) = save(all().filter { it.id != id })

    private fun save(list: List<Script>) {
        val a = JSONArray()
        list.forEach {
            a.put(JSONObject().put("id", it.id).put("title", it.title).put("body", it.body).put("updated", it.updated))
        }
        p.edit().putString("data", a.toString()).apply()
    }
}

class Settings(ctx: Context) {
    private val p = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private fun int(k: String, d: Int) = p.getInt(k, d)
    private fun setInt(k: String, v: Int) = p.edit().putInt(k, v).apply()
    private fun bool(k: String, d: Boolean) = p.getBoolean(k, d)
    private fun setBool(k: String, v: Boolean) = p.edit().putBoolean(k, v).apply()

    var fontSize: Int get() = int("font", 34); set(v) = setInt("font", v)
    var speed: Int get() = int("speed", 6); set(v) = setInt("speed", v)
    var margin: Int get() = int("margin", 6); set(v) = setInt("margin", v)
    var area: Int get() = int("area", 42); set(v) = setInt("area", v)
    var textColor: Int get() = int("textColor", 0xFFFFFFFF.toInt()); set(v) = setInt("textColor", v)
    var bandColor: Int get() = int("bandColor", 0xB3000000.toInt()); set(v) = setInt("bandColor", v)
    var hlColor: Int get() = int("hlColor", 0xFFFFE066.toInt()); set(v) = setInt("hlColor", v)
    var hlKeep: Boolean get() = bool("hlKeep", false); set(v) = setBool("hlKeep", v)
    var voice: Boolean get() = bool("voice", true); set(v) = setBool("voice", v)
    var subStyle: Int get() = int("subStyle", 0); set(v) = setInt("subStyle", v)
    var subPos: Int get() = int("subPos", 0); set(v) = setInt("subPos", v)
    var light: Boolean get() = bool("light", false); set(v) = setBool("light", v)
    var mirror: Boolean get() = bool("mirror", false); set(v) = setBool("mirror", v)
    var front: Boolean get() = bool("front", true); set(v) = setBool("front", v)
    var countdown: Boolean get() = bool("countdown", true); set(v) = setBool("countdown", v)
    var lastScriptId: String? get() = p.getString("last", null); set(v) = p.edit().putString("last", v).apply()
}
