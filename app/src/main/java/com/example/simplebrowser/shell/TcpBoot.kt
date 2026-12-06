package com.example.simplebrowser.shell

import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Restart ke baad bina Wi-Fi / hotspot ke server wapas laana ("adb tcpip" tareeka).
 *
 * Idea: `adb tcpip 5555` adbd ko Wi-Fi se alag, TCP port 5555 par bhi sunne ko kehta hai aur
 * `persist.adb.tcp.port` save karta hai (restart ke baad bhi rehta hai). 127.0.0.1:5555 par
 * phone khud apne aap se connect ho sakta hai, Wi-Fi ki zaroorat nahi.
 *
 * Boot par: WRITE_SECURE_SETTINGS se USB debugging ON -> 127.0.0.1:5555 connect -> server start
 * -> debugging wapas OFF.
 *
 * NOTE: ShellServer.java ko chhue bina. Sab kuch app side. Ye ROM par chalega ya nahi,
 * enable() ka test aur restart ke baad lastResult() batayega.
 */
object TcpBoot {
    const val PORT = 5555
    private const val PREFS = "shell_prefs"

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun enabled(ctx: Context): Boolean = sp(ctx).getBoolean("tcp_enabled", false)

    private fun hasSecure(ctx: Context) = androidx.core.content.ContextCompat.checkSelfPermission(
        ctx.applicationContext, "android.permission.WRITE_SECURE_SETTINGS"
    ) == PackageManager.PERMISSION_GRANTED

    private fun putGlobal(ctx: Context, key: String, v: Int): Boolean = try {
        Settings.Global.putInt(ctx.applicationContext.contentResolver, key, v)
    } catch (_: Throwable) { false }

    private fun record(ctx: Context, msg: String): String {
        val t = SimpleDateFormat("dd MMM HH:mm:ss", Locale.getDefault()).format(Date())
        val line = "[$t] $msg"
        sp(ctx).edit().putString("tcp_last", line).apply()
        return line
    }

    fun lastResult(ctx: Context): String =
        sp(ctx).getString("tcp_last", null) ?: "Abhi tak koi TCP boot result nahi (pehle 'TCP setup + test' chalao, phir restart)"

    fun disable(ctx: Context): String {
        sp(ctx).edit().putBoolean("tcp_enabled", false).apply()
        return "TCP boot mode band ✅ (purana Wi-Fi tareeka chalega)"
    }

    /** 127.0.0.1:5555 par connect, timeout ke saath. */
    private fun connectTcp(ctx: Context, waitSec: Int): Boolean {
        val m = try { AdbMgr.get(ctx) } catch (_: Throwable) { return false }
        val ex = Executors.newSingleThreadExecutor()
        try {
            val end = System.currentTimeMillis() + waitSec * 1000L
            while (System.currentTimeMillis() < end) {
                if (m.isConnected) return true
                try {
                    val f = ex.submit(Callable { try { m.connect("127.0.0.1", PORT) } catch (_: Throwable) { false } })
                    if (f.get(8, TimeUnit.SECONDS) == true && m.isConnected) return true
                } catch (_: Throwable) { }
                try { Thread.sleep(1000) } catch (_: Throwable) { }
            }
            return m.isConnected
        } finally { ex.shutdownNow() }
    }

    private fun adbRun(ctx: Context, svc: String): String = try {
        val s = AdbMgr.get(ctx).openStream(svc)
        try {
            try { s.openInputStream().bufferedReader().readText().trim() } catch (_: java.io.IOException) { "" }
        } finally { try { s.close() } catch (_: Throwable) { } }
    } catch (e: Throwable) { "ERR ${e.message}" }

    /**
     * Ek baar (adb connected ho tab): adb ko TCP 5555 par bhi sunne do, phir turant 127.0.0.1:5555
     * se connect karke test karo. Background thread me chalao.
     */
    fun enable(ctx: Context): String {
        val app = ctx.applicationContext
        val log = StringBuilder()
        try {
            if (!hasSecure(app)) return "❌ WRITE_SECURE_SETTINGS nahi mili. Pehle 'Connect' dabao (server chalu hone par ye khud mil jati hai)"
            val m = AdbMgr.get(app)
            if (!m.isConnected) ShellCore.connect(app)
            if (m.isConnected) {
                val r = adbRun(app, "tcpip:$PORT")
                log.append("tcpip: ").append(r.take(60)).append("; ")
                try { m.disconnect() } catch (_: Throwable) { }
            } else if (ShellCore.serverCurrent(app)) {
                // Fallback: server se property (kai ROM par shell ko allow nahi hota)
                ShellCore.exec(app, "setprop persist.adb.tcp.port $PORT")
                ShellCore.exec(app, "setprop service.adb.tcp.port $PORT")
                log.append("setprop fallback; ")
                // adbd ko naya port uthane ke liye USB debugging ek baar OFF/ON
                putGlobal(app, "adb_enabled", 0); Thread.sleep(1500); putGlobal(app, "adb_enabled", 1)
            } else {
                return "❌ Pehle Wireless debugging ON karke 'Connect' dabao (ye setup ek baar adb se hota hai)"
            }
            Thread.sleep(3000)
            if (!connectTcp(app, 20)) {
                return "❌ 127.0.0.1:$PORT par connect nahi hua. Agar 'Allow USB debugging?' popup aaya to 'Always allow' dabao aur dobara test karo. " +
                    "Nahi aaya to is ROM par ye tareeka shayad kaam nahi karta. ($log)"
            }
            val id = adbRun(app, "shell:id").take(50)
            log.append("id=").append(id).append("; ")
            // Server wapas pakka karo (is connection se)
            if (!ShellCore.serverCurrent(app)) log.append(ShellCore.startServer(app).take(60)).append("; ")
            try { m.disconnect() } catch (_: Throwable) { }
            sp(app).edit().putBoolean("tcp_enabled", true).apply()
            // Boot jaisa halat banao: USB debugging OFF. Restart ke baad app khud ON karegi.
            putGlobal(app, "adb_enabled", 0)
            return record(app, "✅ TCP setup OK, 127.0.0.1:$PORT se connect hua. Ab phone RESTART karo (Wi-Fi OFF rakh sakte ho). " +
                "Restart + unlock ke 1–2 min baad yahan 'Pichhla boot result' dabao.")
        } catch (e: Throwable) {
            return "❌ TCP setup error: ${e.message}"
        }
    }

    /**
     * Boot recovery (ShellKeepWorker se): server mara hua ho aur TCP mode enable ho.
     * true = server wapas aa gaya. Result lastResult() me save hota hai.
     */
    fun recover(ctx: Context): Boolean {
        val app = ctx.applicationContext
        if (!enabled(app)) return false
        try {
            if (!hasSecure(app)) { record(app, "❌ boot: WRITE_SECURE_SETTINGS nahi"); return false }
            putGlobal(app, "development_settings_enabled", 1)
            putGlobal(app, "adb_enabled", 1)
            try { Thread.sleep(2500) } catch (_: Throwable) { }
            if (!connectTcp(app, 40)) {
                record(app, "❌ boot: 127.0.0.1:$PORT connect nahi hua (persist port gaya ya auth popup). Wi-Fi tareeke par wapas")
                putGlobal(app, "adb_enabled", 0)
                return false
            }
            val r = ShellCore.startServer(app)
            val ok = ShellCore.serverCurrent(app)
            try { AdbMgr.get(app).disconnect() } catch (_: Throwable) { }
            // Banking-safe: debugging wapas OFF (server chalta rahega)
            putGlobal(app, "adb_enabled", 0)
            putGlobal(app, "adb_wifi_enabled", 0)
            putGlobal(app, "development_settings_enabled", 0)
            val msg = record(app, if (ok) "✅ boot: bina Wi-Fi ke server wapas aa gaya" else "❌ boot: connect hua par server nahi chala (${r.take(60)})")
            ShellCore.notifyResult(app, msg)
            return ok
        } catch (e: Throwable) {
            record(app, "❌ boot error: ${e.message}")
            return false
        }
    }
}
