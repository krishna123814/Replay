package com.example.simplebrowser

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.AttributeSet
import android.view.View
import android.webkit.WebView

/** Apne server ka page minimize / screen off par bhi live: page "visible" maana jata hai + CPU/WiFi jaage + foreground service. */
open class LiveWebView @JvmOverloads constructor(c: Context, a: AttributeSet? = null) : WebView(c, a) {
    private var lastVis = View.VISIBLE
    private val h = Handler(Looper.getMainLooper())
    private val check = object : Runnable {
        override fun run() {
            val live = LiveKeep.isMine(context, url)
            if (live) LiveKeep.hold(context, this@LiveWebView) else LiveKeep.release(context, this@LiveWebView)
            // URL badla ho to page ko sahi visibility do
            superVis(if (live) View.VISIBLE else lastVis)
            h.postDelayed(this, 10_000L)
        }
    }

    private fun superVis(v: Int) = super.onWindowVisibilityChanged(v)

    override fun onWindowVisibilityChanged(visibility: Int) {
        lastVis = visibility
        super.onWindowVisibilityChanged(if (LiveKeep.isMine(context, url)) View.VISIBLE else visibility)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        h.removeCallbacks(check)
        h.postDelayed(check, 2_000L)
    }

    override fun destroy() {
        h.removeCallbacks(check)
        LiveKeep.release(context, this)
        super.destroy()
    }
}

object LiveKeep {
    private val holders = HashSet<Any>()
    private var cpu: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    private fun host(u: String?): String? = try { Uri.parse(u ?: "").host } catch (e: Exception) { null }

    fun isMine(c: Context, url: String?): Boolean {
        val h = host(url) ?: return false
        val s = com.example.simplebrowser.files.Session
        if (!s.hasCreds()) try { s.load(c.applicationContext) } catch (e: Exception) { }
        return h == host(AppConfig.DEFAULT_URL) || h == host(s.baseUrl)
    }

    fun idle() = holders.isEmpty()

    @Suppress("DEPRECATION")
    fun hold(c: Context, who: Any) {
        val first = holders.isEmpty()
        holders.add(who)
        if (!first) return
        val a = c.applicationContext
        try {
            cpu = (a.getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lion:live").apply { setReferenceCounted(false); acquire() }
        } catch (e: Exception) { }
        try {
            wifi = (a.getSystemService(Context.WIFI_SERVICE) as WifiManager)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "lion:live").apply { setReferenceCounted(false); acquire() }
        } catch (e: Exception) { }
        try {
            val i = Intent(a, LiveService::class.java)
            if (Build.VERSION.SDK_INT >= 26) a.startForegroundService(i) else a.startService(i)
        } catch (e: Exception) { holders.clear(); unlock() }   // background se start mana ho to agle check par dobara
    }

    fun release(c: Context, who: Any) {
        if (!holders.remove(who) || holders.isNotEmpty()) return
        unlock()
        LiveService.running?.stopSelf()
    }

    private fun unlock() {
        try { cpu?.release() } catch (e: Exception) { }
        try { wifi?.release() } catch (e: Exception) { }
        cpu = null; wifi = null
    }
}

class LiveService : Service() {
    companion object { var running: LiveService? = null }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        running = this
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(NotificationChannel("lion_live", "Live connection", NotificationManager.IMPORTANCE_LOW))
        }
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "lion_live") else @Suppress("DEPRECATION") Notification.Builder(this)
        val n = b.setSmallIcon(android.R.drawable.stat_notify_sync).setContentTitle("Lion live")
            .setContentText("Server page background me chalu hai").setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(1190, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(1190, n)
        if (LiveKeep.idle()) stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = null
        super.onDestroy()
    }
}
