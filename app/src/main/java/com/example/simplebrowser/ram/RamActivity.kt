package com.example.simplebrowser.ram

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.example.simplebrowser.shell.ShellCore
import java.io.File

/**
 * 📱 Phone RAM: total / used / available / cached RAM + virtual RAM + storage,
 * har process ki RAM (mini-Shizuku server se `dumpsys meminfo`), cached apps band karke "RAM cache clear".
 */
@Suppress("DEPRECATION")
class RamActivity : Activity() {

    private class Mem(val total: Long, val avail: Long, val free: Long, val cached: Long, val swapTotal: Long, val swapFree: Long)
    private class Proc(val pkg: String, val name: String, val pid: Int, val kb: Long, val cat: String, val ui: Boolean)

    private lateinit var col: LinearLayout
    private lateinit var summary: TextView
    private lateinit var bar: LinearLayout
    private lateinit var barUsed: View
    private lateinit var barFree: View
    private lateinit var info: TextView
    private lateinit var listBox: LinearLayout
    private var procs: List<Proc> = emptyList()
    private val prefs by lazy { getSharedPreferences("ram_prefs", Context.MODE_PRIVATE) }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun mb(kb: Long) = kb / 1024

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val sv = ScrollView(this)
        sv.setBackgroundColor(Color.parseColor("#0E0E12"))
        sv.fitsSystemWindows = true
        col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(14), dp(14), dp(14), dp(28))
        sv.addView(col)
        setContentView(sv)

        col.addView(TextView(this).apply { text = "📱 Phone RAM"; setTextColor(Color.WHITE); textSize = 20f; setPadding(0, 0, 0, dp(8)) })
        summary = TextView(this).apply { setTextColor(Color.WHITE); textSize = 13f; setLineSpacing(0f, 1.15f) }
        col.addView(summary)

        bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.background = GradientDrawable().apply { setColor(Color.parseColor("#33FFFFFF")); cornerRadius = dp(6).toFloat() }
        barUsed = View(this).apply { background = GradientDrawable().apply { setColor(Color.parseColor("#FF7043")); cornerRadius = dp(6).toFloat() } }
        barFree = View(this).apply { background = GradientDrawable().apply { setColor(Color.parseColor("#66BB6A")); cornerRadius = dp(6).toFloat() } }
        bar.addView(barUsed, LinearLayout.LayoutParams(0, dp(12), 1f))
        bar.addView(barFree, LinearLayout.LayoutParams(0, dp(12), 1f))
        col.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(12)).also { it.topMargin = dp(8); it.bottomMargin = dp(10) })

        fun btn(t: String, a: () -> Unit) = Button(this).apply {
            text = t; isAllCaps = false; textSize = 13f
            setOnClickListener { a() }
            col.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.bottomMargin = dp(6) })
        }
        btn("🔄  Refresh") { refresh() }
        btn("🧹  RAM cache clear (cached apps band)") { clearCached(false) }
        btn("⚡  Heavy background apps band (150 MB+)") { clearCached(true) }
        btn("🛡  Whitelist dekho / badlo") { showWhitelist() }

        info = TextView(this).apply { setTextColor(Color.parseColor("#FFB300")); textSize = 12f; setPadding(0, dp(6), 0, dp(6)) }
        col.addView(info)
        col.addView(TextView(this).apply { text = "Top apps (RAM ke hisaab se) — tap karke menu"; setTextColor(Color.parseColor("#B0FFFFFF")); textSize = 12f; setPadding(0, dp(8), 0, dp(4)) })
        listBox = LinearLayout(this)
        listBox.orientation = LinearLayout.VERTICAL
        col.addView(listBox)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    // ───────────── data ─────────────

    private fun readMem(): Mem {
        val m = HashMap<String, Long>()
        try {
            File("/proc/meminfo").forEachLine { l ->
                val p = l.split(Regex("\\s+"))
                if (p.size >= 2) m[p[0].removeSuffix(":")] = p[1].toLongOrNull() ?: 0L
            }
        } catch (_: Throwable) { }
        return Mem(
            m["MemTotal"] ?: 0, m["MemAvailable"] ?: 0, m["MemFree"] ?: 0,
            (m["Cached"] ?: 0) + (m["Buffers"] ?: 0), m["SwapTotal"] ?: 0, m["SwapFree"] ?: 0
        )
    }

    private fun parseProcs(out: String): List<Proc> {
        val res = ArrayList<Proc>()
        val sec = out.indexOf("Total PSS by OOM adjustment:")
        if (sec < 0) return res
        val end = out.indexOf("Total PSS by category:", sec).let { if (it < 0) out.length else it }
        val lineRe = Regex("""^(\s+)([\d,]+)K: (.*)$""")
        var cat = "?"
        for (line in out.substring(sec, end).lineSequence()) {
            val m = lineRe.find(line) ?: continue
            val indent = m.groupValues[1].length
            val kb = m.groupValues[2].replace(",", "").toLongOrNull() ?: continue
            val rest = m.groupValues[3]
            if (indent <= 5) { cat = rest.trim(); continue }
            val pidIdx = rest.indexOf(" (pid ")
            if (pidIdx < 0) continue
            val name = rest.substring(0, pidIdx).trim()
            val pid = Regex("""pid (\d+)""").find(rest)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            res.add(Proc(name.substringBefore(':'), name, pid, kb, cat, rest.contains("activities")))
        }
        return res
    }

    private fun refresh() {
        info.text = "padh raha hun…"
        Thread {
            val mem = readMem()
            var list: List<Proc> = emptyList()
            var msg = ""
            if (!ShellCore.serverAlive(applicationContext)) msg = "Shell server band hai — per-app RAM list ke liye Shizuku screen se Connect karo."
            else {
                val out = try { ShellCore.exec(applicationContext, "dumpsys meminfo") } catch (e: Throwable) { "ERR ${e.message}" }
                if (out.startsWith("DENIED") || out.startsWith("ERR")) msg = "Server purana hai ya error: ${out.take(60)} — Shizuku screen se naya server start karo."
                else { list = parseProcs(out).sortedByDescending { it.kb }; if (list.isEmpty()) msg = "dumpsys ka format samajh nahi aaya." }
            }
            runOnUiThread { render(mem, list, msg) }
        }.start()
    }

    // ───────────── UI ─────────────

    private fun render(mem: Mem, list: List<Proc>, msg: String) {
        procs = list
        val used = mem.total - mem.avail
        val st = StatFs(Environment.getDataDirectory().path)
        val stTotal = st.totalBytes / 1048576; val stFree = st.availableBytes / 1048576
        val cachedApps = list.filter { it.cat.startsWith("Cached") }
        summary.text = buildString {
            append("Total RAM: ${mb(mem.total)} MB\n")
            append("Use ho rahi: ${mb(used)} MB (${if (mem.total > 0) used * 100 / mem.total else 0}%)\n")
            append("Available (asli khaali): ${mb(mem.avail)} MB\n")
            append("Free (bilkul khaali): ${mb(mem.free)} MB\n")
            append("Cache (page cache): ${mb(mem.cached)} MB\n")
            if (list.isNotEmpty()) append("Cached apps (background): ${cachedApps.size} apps, ${mb(cachedApps.sumOf { it.kb })} MB\n")
            if (mem.swapTotal > 0) append("Virtual RAM: ${mb(mem.swapTotal - mem.swapFree)} / ${mb(mem.swapTotal)} MB use\n")
            append("Storage: ${(stTotal - stFree) / 1024} / ${stTotal / 1024} GB use (${stFree / 1024} GB khaali)")
        }
        (barUsed.layoutParams as LinearLayout.LayoutParams).weight = maxOf(used, 1L).toFloat()
        (barFree.layoutParams as LinearLayout.LayoutParams).weight = maxOf(mem.avail, 1L).toFloat()
        bar.requestLayout()
        info.text = if (msg.isNotEmpty()) msg else "Note: Android jaan-boojh kar RAM bhara rakhta hai. Asli number 'Available' hai."
        listBox.removeAllViews()
        val wl = protectedSet()
        for (p in list.take(30)) {
            val row = TextView(this)
            val safe = p.pkg in wl || isCritical(p.pkg)
            row.text = "${mb(p.kb)} MB · ${p.pkg}\n${p.cat}${if (p.ui) " · activity" else ""}${if (safe) " · 🛡" else ""}"
            row.setTextColor(if (safe) Color.parseColor("#80FFFFFF") else Color.WHITE)
            row.textSize = 12f
            row.setPadding(dp(10), dp(8), dp(10), dp(8))
            row.background = GradientDrawable().apply { setColor(Color.parseColor("#1AFFFFFF")); cornerRadius = dp(8).toFloat() }
            row.setOnClickListener { appMenu(p) }
            listBox.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.bottomMargin = dp(4) })
        }
    }

    // ───────────── safety / whitelist ─────────────

    private fun userWhitelist(): Set<String> = HashSet(prefs.getStringSet("wl", emptySet()) ?: emptySet())

    private fun protectedSet(): Set<String> {
        val s = HashSet<String>(userWhitelist())
        s.add(packageName)
        try { Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)?.substringBefore('/')?.let { s.add(it) } } catch (_: Throwable) { }
        try {
            val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            packageManager.queryIntentActivities(i, 0).forEach { s.add(it.activityInfo.packageName) }
        } catch (_: Throwable) { }
        return s
    }

    private val criticalPrefixes = listOf(
        "android", "system", "com.android.systemui", "com.android.phone", "com.android.server", "com.android.providers",
        "com.miui.home", "com.android.launcher", "com.android.bluetooth", "com.android.nfc", "com.android.se",
        "com.mediatek", "com.android.inputmethod", "com.google.android.inputmethod", "com.android.settings"
    )

    private fun isCritical(pkg: String) = criticalPrefixes.any { pkg == it || pkg.startsWith("$it.") } || !pkg.contains('.')

    private fun candidates(heavy: Boolean): List<Proc> {
        val wl = protectedSet()
        return procs.filter { p ->
            p.pkg !in wl && !isCritical(p.pkg) && !p.ui && (
                if (heavy) (p.cat.startsWith("Cached") || p.cat.contains("Services")) && p.kb >= 150 * 1024
                else p.cat.startsWith("Cached")
            )
        }.distinctBy { it.pkg }
    }

    // ───────────── actions ─────────────

    private fun clearCached(heavy: Boolean) {
        if (procs.isEmpty()) { Toast.makeText(this, "Pehle server chalu karo / Refresh dabao", Toast.LENGTH_LONG).show(); return }
        val c = candidates(heavy)
        if (c.isEmpty()) { Toast.makeText(this, "Band karne layak kuch nahi mila", Toast.LENGTH_LONG).show(); return }
        val total = c.sumOf { it.kb }
        val names = c.take(12).joinToString("\n") { "• ${it.pkg} (${mb(it.kb)} MB)" } + if (c.size > 12) "\n… aur ${c.size - 12}" else ""
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("${c.size} apps band karun? (~${mb(total)} MB)")
            .setMessage(names + "\n\nWhitelist wali, keyboard, launcher aur system apps nahi chhui jayengi.")
            .setPositiveButton("Band karo") { _, _ -> doKill(c) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun doKill(list: List<Proc>) {
        info.text = "band kar raha hun…"
        Thread {
            val before = readMem().avail
            for (p in list) { try { ShellCore.exec(applicationContext, "am kill ${p.pkg}") } catch (_: Throwable) { } }
            try { Thread.sleep(2000) } catch (_: Throwable) { }
            val after = readMem().avail
            runOnUiThread {
                Toast.makeText(this, "Available: ${mb(before)} → ${mb(after)} MB (${if (after >= before) "+" else ""}${mb(after - before)} MB)", Toast.LENGTH_LONG).show()
                refresh()
            }
        }.start()
    }

    private fun appMenu(p: Proc) {
        val wl = userWhitelist()
        val inWl = p.pkg in wl
        val items = arrayOf("Band karo (force-stop)", if (inWl) "Whitelist se hatao" else "Whitelist mein daalo", "App info")
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("${p.pkg} · ${mb(p.kb)} MB")
            .setItems(items) { _, i ->
                when (i) {
                    0 -> if (isCritical(p.pkg) || p.pkg == packageName) Toast.makeText(this, "Ye zaroori app hai, band nahi karunga", Toast.LENGTH_LONG).show()
                    else Thread { try { ShellCore.exec(applicationContext, "am force-stop ${p.pkg}") } catch (_: Throwable) { }; try { Thread.sleep(1200) } catch (_: Throwable) { }; runOnUiThread { refresh() } }.start()
                    1 -> { val n = HashSet(wl); if (inWl) n.remove(p.pkg) else n.add(p.pkg); prefs.edit().putStringSet("wl", n).apply(); refresh() }
                    2 -> try { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${p.pkg}"))) } catch (_: Throwable) { }
                }
            }.show()
    }

    private fun showWhitelist() {
        val wl = userWhitelist().sorted()
        val auto = protectedSet().filter { it !in wl }.sorted()
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Whitelist (kabhi band nahi hongi)")
            .setMessage(
                "Aapne daali:\n" + (if (wl.isEmpty()) "(kuch nahi)" else wl.joinToString("\n") { "• $it" }) +
                    "\n\nAutomatic (keyboard, launcher, Lion):\n" + auto.joinToString("\n") { "• $it" } +
                    "\n\nKisi app ko whitelist karne ke liye list mein uspar tap karo."
            )
            .setPositiveButton("OK", null)
            .setNeutralButton("Mere wali saaf karo") { _, _ -> prefs.edit().remove("wl").apply(); refresh() }
            .show()
    }
}
