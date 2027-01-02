package com.example.simplebrowser.phonelink

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** PC <-> phone file transfer ki history. App band hone par bhi bachi rehti hai. */
object LinkHist {
    class Rec(
        val id: String,
        var name: String,
        var size: Long,
        val toPc: Boolean,
        var state: String = "run",   // run, pause, save, done, cancel, fail
        var done: Long = 0,
        var prep: Boolean = false,   // PC bhejne se pehle copy ban rahi hai
        var uri: String = "",        // PC se aayi file kahan save hui
        var hidden: Boolean = false,
        val time: Long = System.currentTimeMillis()
    ) {
        val finished get() = state == "done" || state == "cancel"
    }

    @Volatile
    var rev = System.currentTimeMillis()
        private set

    private val items = ArrayList<Rec>()
    private var app: Context? = null
    private var saved = 0L

    @Synchronized
    fun init(c: Context) {
        if (app != null) return
        val a = c.applicationContext
        app = a
        File(a.cacheDir, "pl_out").deleteRecursively()   // purane version ki bachi copy
        try {
            val arr = JSONArray(a.getSharedPreferences("phone_link_hist", Context.MODE_PRIVATE).getString("list", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                items.add(
                    Rec(
                        o.getString("id"), o.getString("name"), o.getLong("size"), o.getBoolean("toPc"),
                        o.getString("state"), o.getLong("done"), o.optBoolean("prep"),
                        o.optString("uri"), o.optBoolean("hidden"), o.getLong("time")
                    )
                )
            }
        } catch (_: Exception) { }
        for (r in items) {
            if (r.finished) continue
            if (r.toPc && (r.prep || !temp(r).isFile)) {
                r.state = "fail"
                r.prep = false
            } else if (r.state == "save") {
                r.state = "run"
            }
        }
    }

    fun temp(r: Rec): File {
        val dir = File(app!!.noBackupFilesDir, if (r.toPc) "pl_out" else "pl_in")
        dir.mkdirs()
        return File(dir, r.id)
    }

    private fun json(r: Rec) = JSONObject().put("id", r.id).put("name", r.name).put("size", r.size)
        .put("toPc", r.toPc).put("state", r.state).put("done", r.done).put("prep", r.prep)
        .put("uri", r.uri).put("hidden", r.hidden).put("time", r.time)

    @Synchronized
    private fun save() {
        val c = app ?: return
        val arr = JSONArray()
        for (r in items) arr.put(json(r))
        c.getSharedPreferences("phone_link_hist", Context.MODE_PRIVATE).edit().putString("list", arr.toString()).apply()
        saved = System.currentTimeMillis()
    }

    /** State badla: save karo aur PC ke long-poll ko jagao. (Lock ke bahar se hi bulayein) */
    private fun changed() {
        synchronized(this) {
            rev++
            save()
        }
        synchronized(PhoneLink.lock) { PhoneLink.lock.notifyAll() }
    }

    @Synchronized
    fun get(id: String): Rec? = items.firstOrNull { it.id == id }

    @Synchronized
    fun visible(): List<Rec> = items.filter { !it.hidden }.reversed()

    @Synchronized
    fun offers(): List<Rec> = items.filter { it.toPc && it.state == "run" && !it.prep }

    @Synchronized
    fun forPc(): JSONArray {
        val arr = JSONArray()
        for (r in items) {
            arr.put(
                JSONObject().put("id", r.id).put("name", r.name).put("size", r.size)
                    .put("toPc", r.toPc).put("state", r.state).put("prep", r.prep)
            )
        }
        return arr
    }

    fun add(r: Rec) {
        synchronized(this) {
            items.add(r)
            while (items.size > 100) {
                val old = items.firstOrNull { it.finished } ?: break
                items.remove(old)
            }
        }
        changed()
    }

    @Synchronized
    fun progress(r: Rec, done: Long) {
        r.done = done
        if (System.currentTimeMillis() - saved > 2000) save()
    }

    fun set(r: Rec, state: String) {
        synchronized(this) {
            if (r.state == "cancel") return
            r.state = state
            if (state == "done") r.done = r.size
            if (r.finished) temp(r).delete()
        }
        changed()
    }

    /** Copy ban gayi: ab PC le sakta hai. */
    fun ready(r: Rec, size: Long) {
        synchronized(this) {
            r.prep = false
            r.size = size
            r.done = 0
            if (r.state == "cancel") temp(r).delete()
        }
        changed()
    }

    /** Phone ya PC ke button: pause, resume, cancel, fail */
    fun act(id: String, act: String) {
        val r = get(id) ?: return
        if (r.finished || r.state == "save") return
        when (act) {
            "pause" -> if (r.state == "run") set(r, "pause")
            "resume" -> if (r.state == "pause" || (r.state == "fail" && temp(r).isFile)) set(r, "run")
            "cancel" -> set(r, "cancel")
            "fail" -> set(r, "fail")
        }
    }

    /** History se hatao. Chalu transfer pehle cancel hota hai. */
    fun delete(c: Context, id: String, alsoFile: Boolean) {
        val r = get(id) ?: return
        if (r.state == "save") return
        if (!r.finished) set(r, "cancel")
        if (alsoFile && r.uri.isNotEmpty()) {
            try {
                if (r.uri.startsWith("content:")) c.contentResolver.delete(Uri.parse(r.uri), null, null)
                else File(r.uri).delete()
            } catch (_: Exception) { }
        }
        synchronized(this) { r.hidden = true }
        changed()
    }

    fun human(n: Long): String = when {
        n >= 1L shl 30 -> String.format("%.2f GB", n / (1L shl 30).toDouble())
        n >= 1L shl 20 -> String.format("%.1f MB", n / (1L shl 20).toDouble())
        else -> "${n / 1024} KB"
    }

    fun percent(r: Rec): Int = if (r.size <= 0) 0 else (r.done * 100 / r.size).toInt().coerceIn(0, 100)

    fun status(r: Rec): String = when {
        r.state == "done" -> "Poori ho gayi ✅"
        r.state == "cancel" -> "Cancel hui"
        r.state == "fail" -> "Ruk gayi (error), dobara bhejein ya Resume"
        r.state == "pause" -> "Pause hai"
        r.state == "save" -> "Phone me save ho rahi hai..."
        r.prep -> "Taiyaar ho rahi hai..."
        else -> "Chalu"
    }
}
