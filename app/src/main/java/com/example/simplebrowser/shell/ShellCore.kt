package com.example.simplebrowser.shell

import android.app.ActivityOptions
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.DisplayMetrics
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import com.example.simplebrowser.R
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom

/**
 * Mini-Shizuku: Wireless debugging (adb over Wi-Fi) se shell-level access.
 *
 * Flow: pair (ek baar) -> connect -> freeform ON (ek baar) -> kisi bhi app ko floating window me kholo.
 * Freeform ON hone ke baad "launch bounds" tareeke se adb ke bina bhi floating khul sakta hai
 * (banking-safe: developer options / debugging band rakh sakte ho).
 */
object ShellCore {
    const val CH = "shell_pair"
    const val NOTIF_ID = 7731
    const val ACTION_PAIR = "com.example.simplebrowser.SHELL_PAIR"
    const val KEY_CODE = "pair_code"

    @Volatile var pairPort: Int = -1
    @Volatile var statusListener: ((String) -> Unit)? = null

    private var nsd: NsdManager? = null
    private var discovery: NsdManager.DiscoveryListener? = null

    fun say(msg: String) { statusListener?.invoke(msg) }

    fun isConnected(ctx: Context): Boolean = try { AdbMgr.get(ctx).isConnected } catch (_: Throwable) { false }

    // ───────────────────────── Pairing ─────────────────────────

    /** Pairing service (_adb-tls-pairing._tcp) dhundho, phir notification me code maango. */
    @Suppress("DEPRECATION")
    fun startPairingFlow(ctx: Context) {
        if (Build.VERSION.SDK_INT < 30) { say("Wireless debugging Android 11+ par hi hai"); return }
        stopDiscovery()
        pairPort = -1
        postNotif(ctx, "Pairing", "Settings > Developer options > Wireless debugging > \"Pair device with pairing code\" kholo", false)
        say("Pairing ki khoj chalu… Wireless debugging me \"Pair device with pairing code\" kholo")
        val mgr = ctx.applicationContext.getSystemService(Context.NSD_SERVICE) as NsdManager
        nsd = mgr
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String?) {}
            override fun onServiceFound(info: NsdServiceInfo) {
                try {
                    mgr.resolveService(info, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(si: NsdServiceInfo?, errorCode: Int) {}
                        override fun onServiceResolved(si: NsdServiceInfo) {
                            pairPort = si.port
                            postNotif(ctx, "Pairing code daalo", "Port ${si.port} mila. Neeche code likho (6 digit)", true)
                            say("Pairing port mila: ${si.port}. Notification me code daalo")
                        }
                    })
                } catch (_: Throwable) { }
            }
            override fun onServiceLost(info: NsdServiceInfo?) {}
            override fun onDiscoveryStopped(serviceType: String?) {}
            override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) { say("Discovery fail ($errorCode)") }
            override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {}
        }
        discovery = l
        try { mgr.discoverServices("_adb-tls-pairing._tcp", NsdManager.PROTOCOL_DNS_SD, l) }
        catch (e: Throwable) { say("Discovery error: ${e.message}") }
    }

    fun stopDiscovery() {
        try { discovery?.let { nsd?.stopServiceDiscovery(it) } } catch (_: Throwable) { }
        discovery = null
    }

    /** Code se pair. Background thread me chalao. */
    fun pair(ctx: Context, code: String, portOverride: Int = -1): String {
        val port = if (portOverride > 0) portOverride else pairPort
        if (port <= 0) return "Pairing port nahi mila. Pehle \"Pair device with pairing code\" dialog kholo"
        return try {
            val ok = AdbMgr.get(ctx).pair("127.0.0.1", port, code.trim())
            stopDiscovery()
            if (ok) {
                say("Pairing ho gayi ✅ Ab khud connect + server chalu kar raha hoon…")
                "Pairing ho gayi ✅ " + connectAndServe(ctx)
            } else "Pairing fail (code galat ya dialog band ho gaya)"
        } catch (e: Throwable) {
            "Pairing error: ${e.message}"
        }
    }

    private fun postNotif(ctx: Context, title: String, text: String, withInput: Boolean) {
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(NotificationChannel(CH, "Shell pairing", NotificationManager.IMPORTANCE_HIGH))
            }
            val b = NotificationCompat.Builder(ctx, CH)
                .setSmallIcon(R.drawable.ic_notif_lion)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setOngoing(withInput)
                .setAutoCancel(!withInput)
            if (withInput) {
                val ri = RemoteInput.Builder(KEY_CODE).setLabel("Pairing code").build()
                val i = Intent(ctx, ShellPairReceiver::class.java).setAction(ACTION_PAIR)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                val pi = PendingIntent.getBroadcast(ctx, 1, i, flags)
                val act = NotificationCompat.Action.Builder(R.drawable.ic_notif_lion, "Code daalo", pi)
                    .addRemoteInput(ri).build()
                b.addAction(act)
            }
            nm.notify(NOTIF_ID, b.build())
        } catch (_: Throwable) { }
    }

    fun notifyResult(ctx: Context, text: String) {
        postNotif(ctx, "Lion Shell", text, false)
        say(text)
    }

    // ───────────────────────── Connect / exec ─────────────────────────

    /** Wireless debugging se connect (mDNS se port khud milta hai). Background thread me chalao. */
    fun connect(ctx: Context): String {
        return try {
            val m = AdbMgr.get(ctx)
            if (m.isConnected) return "Pehle se connected ✅"
            val ok = if (Build.VERSION.SDK_INT >= 30) m.connectTls(ctx.applicationContext, 10000L) else false
            if (ok && m.isConnected) "Connected ✅" else "Connect nahi hua. Wi-Fi ON hai? Wireless debugging ON hai? Pehle pair kiya?"
        } catch (e: Throwable) {
            "Connect error: ${e.message}"
        }
    }

    /**
     * Ek hi call me: connect -> persistent server start -> freeform ON (sirf pehli baar).
     * Kuch dabane ki zarurat nahi. Background thread me chalao.
     */
    @Synchronized
    fun connectAndServe(ctx: Context): String {
        return try {
            if (serverCurrent(ctx)) {
                ensureSecureGrant(ctx)
                val sp0 = ctx.applicationContext.getSharedPreferences("shell_prefs", Context.MODE_PRIVATE)
                if (!sp0.getBoolean("cam_hardened_v1", false)) { hardenCamera(ctx); sp0.edit().putBoolean("cam_hardened_v1", true).apply() }
                return "Server pehle se chal raha hai ✅"
            }
            val c = connect(ctx)
            if (!isConnected(ctx)) return c
            say("Connected ✅ Server chalu kar raha hoon…")
            val sv = startServer(ctx)
            if (!serverCurrent(ctx)) return sv
            val sp = ctx.applicationContext.getSharedPreferences("shell_prefs", Context.MODE_PRIVATE)
            var extra = ""
            if (!sp.getBoolean("freeform_done", false)) {
                enableFreeform(ctx)
                sp.edit().putBoolean("freeform_done", true).apply()
                extra = " Freeform ON ✅"
            }
            "Connected + server chalu ✅$extra Ab Wi-Fi/debugging band kar sakte ho (restart tak chalega)"
        } catch (e: Throwable) {
            "Auto connect error: ${e.message}"
        }
    }

    fun disconnect(ctx: Context) {
        try { AdbMgr.get(ctx).disconnect() } catch (_: Throwable) { }
    }

    // ───────────────────────── Persistent server (debugging OFF ke baad bhi) ─────────────────────────

    const val SRV_PORT = 38517

    private fun token(ctx: Context): String {
        val sp = ctx.applicationContext.getSharedPreferences("shell_prefs", Context.MODE_PRIVATE)
        var t = sp.getString("srv_token", null)
        if (t.isNullOrEmpty()) {
            val b = ByteArray(24); SecureRandom().nextBytes(b)
            t = b.joinToString("") { "%02x".format(it) }
            sp.edit().putString("srv_token", t).apply()
        }
        return t!!
    }

    /** Server ko command bhejo. Server na mile to null. */
    fun srvExec(ctx: Context, cmd: String): String? {
        if (!cmdAllowed(cmd)) return "DENIED: command app policy me nahi (ShellCore.cmdAllowed)"
        return try {
            Socket().use { s ->
                s.connect(InetSocketAddress("127.0.0.1", SRV_PORT), 1500)
                s.soTimeout = 25000
                s.getOutputStream().apply { write((token(ctx) + "\n" + cmd + "\n").toByteArray()); flush() }
                s.getInputStream().readBytes().toString(Charsets.UTF_8).trim()
            }
        } catch (_: Throwable) { null }
    }

    /**
     * FROZEN server version. ShellServer.java ke PONG se match hota hai.
     * ISE KABHI MAT BADLO (jab tak ShellServer.java ka socket/protocol logic sach me kharab na ho):
     * badalne se har user ko Wi-Fi + Wireless debugging se dobara connect karna padta hai.
     * Naye commands ke liye sirf cmdAllowed() badlo.
     */
    const val SERVER_PONG = "pong8"

    /** Koi bhi (purana ya naya) server chal raha ho. */
    fun serverAlive(ctx: Context): Boolean = srvExec(ctx, "ping").let { it == "pong2" || it == "pong3" || it == "pong4" || it == "pong5" || it == "pong6" || it == "pong7" || it == SERVER_PONG }

    /** Frozen (generic) server chal raha ho. */
    fun serverCurrent(ctx: Context): Boolean = srvExec(ctx, "ping") == SERVER_PONG

    /**
     * App-side policy: server ab har command chalata hai, isliye yahan filter hota hai.
     * Naya command allow karna ho to sirf yahan badlo, server ko mat chhuo.
     * Shell metacharacters (; & | ` $ > < \\ newline) block hain.
     */
    private val DENY = arrayOf(
        "reboot", "recovery", "bootloader", "wipe", "factory", "flash", "setprop ", "dd ", "mkfs",
        "rm -r", "rm -f /", "su ", "su\n", "pm uninstall com.android", "pm uninstall android",
        "pm clear com.android", "pm clear android", "pm disable com.android", "pm disable-user com.android",
        "svc power shutdown", "settings put global adb_enabled 0"
    )

    fun cmdAllowed(cmd: String): Boolean {
        if (cmd == "ping") return true
        val c = cmd.trim()
        if (c.isEmpty() || c.length > 2000) return false
        for (ch in c) {
            if (ch == ';' || ch == '&' || ch == '|' || ch == '`' || ch == '$' || ch == '>' || ch == '<' ||
                ch == '\n' || ch == '\r' || ch == '\\') return false
        }
        val low = c.lowercase()
        // Chhoti exceptions (TcpBoot): sirf adb TCP port property, aur getprop (read-only)
        if (low.startsWith("setprop persist.adb.tcp.port ") || low.startsWith("setprop service.adb.tcp.port ") ||
            low.startsWith("getprop ")) return true
        for (d in DENY) if (low.startsWith(d) || low.contains(" $d")) return false
        return true
    }

    /** WRITE_SECURE_SETTINGS nahi mili ho to server se grant karwao (server chal raha ho tab). */
    fun ensureSecureGrant(ctx: Context): String {
        val app = ctx.applicationContext
        if (androidx.core.content.ContextCompat.checkSelfPermission(app, "android.permission.WRITE_SECURE_SETTINGS")
            == PackageManager.PERMISSION_GRANTED) return "grant ok"
        val r = srvExec(app, "pm grant ${app.packageName} android.permission.WRITE_SECURE_SETTINGS") ?: "server nahi"
        return "grant: " + r.take(80)
    }

    /** adb connected ho tab: persistent shell server start karo (restart tak chalega). */
    fun startServer(ctx: Context): String {
        val ping = srvExec(ctx, "ping")
        if (ping == SERVER_PONG) return "Server pehle se chal raha hai ✅"
        return try {
            if (!isConnected(ctx)) return if (ping != null) "Purana server chal raha hai: Connect karke dobara Server start dabao" else "Pehle Connect karo"
            if (ping != null) { try { adbExec(ctx, "pkill -f lion_shell") } catch (_: Throwable) { }; Thread.sleep(1000) }
            val apk = ctx.applicationInfo.sourceDir
            val srvArgs = "app_process /system/bin --nice-name=lion_shell " +
                "com.example.simplebrowser.shell.ShellServer $SRV_PORT ${token(ctx)}"
            val logf = "/data/local/tmp/lion_shell.log"
            // Pehle OS ke background-kill rokne wale settings (server abhi nahi hai to adb se)
            listOf(
                "settings put global settings_enable_monitor_phantom_procs false",
                "device_config set_sync_disabled_for_tests persistent",
                "device_config put activity_manager max_phantom_processes 2147483647"
            ).forEach { try { adbExec(ctx, it) } catch (_: Throwable) { } }
            // Alag-alag tareeke se launch: jo pehle chale wahi sahi
            val variants = listOf(
                "CLASSPATH='$apk' nohup setsid $srvArgs </dev/null >$logf 2>&1 & echo started",
                "(CLASSPATH='$apk' setsid $srvArgs </dev/null >$logf 2>&1 &) ; echo started",
                "nohup sh -c \"CLASSPATH='$apk' exec setsid $srvArgs\" </dev/null >$logf 2>&1 & echo started"
            )
            var launchOut = ""
            var ok = false
            for ((vi, cmd) in variants.withIndex()) {
                try { launchOut = "v${vi + 1}: " + adbExec(ctx, cmd) } catch (e: Throwable) { launchOut = "v${vi + 1}: ERR ${e.message}" }
                Thread.sleep(500)
                for (i in 0 until 14) {
                    Thread.sleep(500)
                    if (serverCurrent(ctx)) { ok = true; break }
                }
                if (ok) break
                try { adbExec(ctx, "pkill -f lion_shell") } catch (_: Throwable) { }
                Thread.sleep(500)
            }
            if (ok) {
                // Ek baar grant: baad me server ke bina bhi location setting badal sake
                srvExec(ctx, "pm grant ${ctx.packageName} android.permission.WRITE_SECURE_SETTINGS")
                hardenServer(ctx)
                hardenCamera(ctx)
                ShellKeepWorker.schedule(ctx)
                "Server chalu ✅ Keep-alive laga diya. Debugging OFF kar sakte ho (restart / power-off tak chalega)"
            } else {
                // Asli wajah dikhao: server ka apna log + process list
                val log = try { adbExec(ctx, "tail -n 8 /data/local/tmp/lion_shell.log").take(500) } catch (e: Throwable) { "log ERR ${e.message}" }
                val ps = try { adbExec(ctx, "ps -A | grep lion_shell | grep -v grep").take(200) } catch (e: Throwable) { "" }
                val pg = srvExec(ctx, "ping")
                val kl = try {
                    adbExec(ctx, "logcat -d -t 600 | grep -iE 'lion_shell|lmkd|killing|phantom|am_kill|app_process' | tail -n 4").take(300)
                } catch (e: Throwable) { "" }
                // Foreground test (4 sec, alag port): chalta hai to rc=124, crash ho to error dikhega
                val fg = try {
                    adbExec(ctx, "CLASSPATH='$apk' timeout 4 app_process /system/bin com.example.simplebrowser.shell.ShellServer 38518 diag 2>&1; echo rc=\$?").take(400)
                } catch (e: Throwable) { "fg ERR ${e.message}" }
                "Server start nahi hua\nforeground test: ${fg.ifBlank { "(khali)" }}\nlaunch: ${launchOut.take(80)}\nping: $pg\nprocess: ${if (ps.isBlank()) "koi nahi" else ps}\nlog: ${if (log.isBlank()) "(khali)" else log}\nkill-log: ${if (kl.isBlank()) "(kuch nahi)" else kl}"
            }
        } catch (e: Throwable) {
            "Server error: ${e.message}"
        }
    }

    /**
     * Server/connection ko zyada se zyada jeevit rakhne ke settings:
     * - adb authorization 7-din ka timeout band (pairing expire na ho)
     * - Android 12+ "phantom process killer" band
     * - app ko battery (doze) whitelist me
     */
    fun hardenServer(ctx: Context) {
        listOf(
            "settings put global adb_allowed_connection_time 0",
            "settings put global settings_enable_monitor_phantom_procs false",
            "device_config set_sync_disabled_for_tests persistent",
            "device_config put activity_manager max_phantom_processes 2147483647",
            "dumpsys deviceidle whitelist +com.example.simplebrowser"
        ).forEach { try { exec(ctx, it) } catch (_: Throwable) { } }
    }

    /** Camera/background ke OS-roke kam karne wale appops (best-effort). */
    fun hardenCamera(ctx: Context) {
        val pkg = ctx.packageName
        listOf(
            "START_FOREGROUND", "RUN_IN_BACKGROUND", "RUN_ANY_IN_BACKGROUND",
            "SYSTEM_ALERT_WINDOW", "CAMERA", "RECORD_AUDIO", "10021"
        ).forEach { op -> try { exec(ctx, "cmd appops set $pkg $op allow") } catch (_: Throwable) { } }
    }

    /** Direct adb se command (server ke bina). */
    private fun adbExec(ctx: Context, cmd: String): String {
        val m = AdbMgr.get(ctx)
        if (!m.isConnected) return "ERR: connected nahi"
        val s = m.openStream("shell:$cmd")
        return try {
            // Chhote command me stream jaldi band ho jati hai ("Stream closed") — use error mat maano
            try { s.openInputStream().bufferedReader().readText().trim() }
            catch (e: java.io.IOException) { "" }
        } finally {
            try { s.close() } catch (_: Throwable) { }
        }
    }

    /** Shell command: pehle server se, na ho to adb se. Background thread me chalao. */
    fun exec(ctx: Context, cmd: String): String {
        srvExec(ctx, cmd)?.let { return it }
        return adbExec(ctx, cmd)
    }

    fun canShell(ctx: Context): Boolean = serverAlive(ctx) || isConnected(ctx)

    /** Freeform windows ON (ek baar). Kuch phones par reboot ke baad asar dikhta hai. */
    fun enableFreeform(ctx: Context): String {
        return try {
            val cmds = listOf(
                "settings put global enable_freeform_support 1",
                "settings put global force_resizable_activities 1",
                "settings put global freeform_window_management 1",
                "settings put global enable_non_resizable_multi_window 1"
            )
            cmds.forEach { exec(ctx, it) }
            "Freeform ON ✅ (agar floating na khule to ek baar phone restart karo)"
        } catch (e: Throwable) {
            "Freeform error: ${e.message}"
        }
    }

    /** Banking-safe: wireless debugging + developer options band. Pehle server chalu karta hai taaki shell bana rahe. */
    fun debuggingOff(ctx: Context): String {
        return try {
            if (!serverAlive(ctx)) {
                val r = startServer(ctx)
                if (!serverAlive(ctx)) return "Pehle server chalu hona chahiye ($r). Debugging abhi OFF nahi ki"
            }
            exec(ctx, "settings put global adb_wifi_enabled 0")
            exec(ctx, "settings put global development_settings_enabled 0")
            "Debugging OFF ✅ Server chal raha hai, banking apps normal chalengi"
        } catch (e: Throwable) {
            "Off error: ${e.message}"
        }
    }

    // ───────────────────────── Launch ─────────────────────────

    private fun launchIntent(ctx: Context, pkg: String): Intent? =
        ctx.packageManager.getLaunchIntentForPackage(pkg)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Aadhi-si screen ka rectangle (upar wala hissa). */
    private fun defaultBounds(ctx: Context): Rect {
        val dm: DisplayMetrics = ctx.resources.displayMetrics
        val w = dm.widthPixels
        val h = dm.heightPixels
        val l = (w * 0.05f).toInt()
        val r = (w * 0.95f).toInt()
        val t = (h * 0.08f).toInt()
        val b = (h * 0.58f).toInt()
        return Rect(l, t, r, b)
    }

    /**
     * App ko floating me kholo.
     * 1) adb connected ho to: am start --windowingMode 5 (asli freeform)
     * 2) warna / fail ho to: launch bounds (freeform ON ho chuka ho to adb ke bina bhi chalta hai)
     */
    fun launchFloating(ctx: Context, pkg: String): String {
        val li = launchIntent(ctx, pkg) ?: return "Is app ka launcher nahi mila"
        val comp = li.component
        if (comp != null && canShell(ctx)) {
            try {
                val out = exec(ctx, "am start -n '${comp.flattenToShortString()}' --windowingMode 5")
                if (!out.contains("Error", ignoreCase = true) && !out.startsWith("ERR") && !out.startsWith("DENIED")) {
                    FloatResizeService.start(ctx, pkg)
                    return "Floating me khola ✅ (shell) — dot: tap = show/hide, long-press = menu"
                }
            } catch (_: Throwable) { }
        }
        return try {
            val opts = ActivityOptions.makeBasic().setLaunchBounds(defaultBounds(ctx))
            ctx.startActivity(li, opts.toBundle())
            "Launch kiya (bounds). Floating na dikhe to Connect + Freeform ON karo"
        } catch (e: Throwable) {
            "Launch error: ${e.message}"
        }
    }

    data class AppItem(val label: String, val pkg: String)

    fun listApps(ctx: Context): List<AppItem> {
        val pm = ctx.packageManager
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val flags = 0
        return pm.queryIntentActivities(i, flags)
            .map { AppItem(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
            .filter { it.pkg != ctx.packageName }
            .distinctBy { it.pkg }
            .sortedBy { it.label.lowercase() }
    }

    @Suppress("unused")
    private fun has(ctx: Context, pkg: String): Boolean = try {
        ctx.packageManager.getPackageInfo(pkg, 0); true
    } catch (_: PackageManager.NameNotFoundException) { false }
}
