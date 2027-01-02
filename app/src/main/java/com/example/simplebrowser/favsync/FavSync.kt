package com.example.simplebrowser.favsync

import android.annotation.SuppressLint
import android.app.*
import android.content.*
import android.os.*
import android.view.View
import android.view.WindowManager
import android.webkit.*
import android.widget.Toast
import com.example.simplebrowser.*
import com.example.simplebrowser.phonelink.OfflineAlert
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** xHamster favourites -> HF2 (server khud download karta hai; Telegram summary bhi server bhejta hai). */
object FavSync {
    private const val K_ON = "fav_on"
    private const val K_URL = "fav_url"
    private const val DEF_URL = "https://xhamster46.desi/my/favorites/videos"
    private const val PER_RUN = 30          // zyada bhejne par stream link queue me expire ho sakte hain

    /** Error ka Telegram alert (server ke /api/offline_alert se; net na ho to baad me jata hai). */
    fun alert(c: Context, text: String) {
        try { OfflineAlert.add(c, "⚠️ Favourites auto save\n$text") } catch (_: Throwable) { }
    }

    fun on(c: Context) = DlSettings.getBool(c, K_ON, false)

    fun folder(c: Context) =
        if (ServerSync.store(c) == "hf2" && ServerSync.path(c) != "/") ServerSync.path(c) else "/xHamster"

    private fun pending(c: Context) = PendingIntent.getBroadcast(c, 7301,
        Intent(c, FavSyncReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    fun arm(c: Context) {
        val am = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.cancel(pending(c))
        if (on(c)) am.setInexactRepeating(AlarmManager.RTC_WAKEUP,
            System.currentTimeMillis() + AlarmManager.INTERVAL_HALF_DAY,
            AlarmManager.INTERVAL_HALF_DAY, pending(c))
    }

    fun start(c: Context, preview: Boolean) {
        try {
            val i = Intent(c, FavSyncService::class.java).putExtra("preview", preview)
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
        } catch (e: Throwable) {
            alert(c, "Background me shuru nahi hua, app ki battery restriction hatao")
            Toast.makeText(c, "Auto save shuru nahi hua: app ki battery restriction hatao", Toast.LENGTH_LONG).show()
        }
    }

    fun dialog(t: Context, overlay: Boolean) {
        val c = t.applicationContext
        val items = arrayOf(if (on(c)) "Auto save: ON (band karo)" else "Auto save: OFF (chalu karo)",
            "Sirf jaanch (kuch download nahi)", "Abhi save karo")
        val d = AlertDialog.Builder(t).setTitle("⭐ Favourites → HF2 " + folder(c))
            .setItems(items) { _, i ->
                if (i == 0) {
                    DlSettings.setBool(c, K_ON, !on(c)); arm(c)
                    Toast.makeText(c, if (on(c)) "Har 12 ghante me check hoga" else "Band", Toast.LENGTH_SHORT).show()
                } else start(c, i == 1)
            }.create()
        if (overlay && Build.VERSION.SDK_INT >= 26) d.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        d.show()
    }

    // title se quality / [id] / (2) hata ke milaan
    private fun key(n: String): String = n.replace(Regex("\\.(mp4|ts|mkv|webm)$", RegexOption.IGNORE_CASE), "")
        .replace(Regex("\\s*\\(\\d+\\)$"), "").replace(Regex("_\\d{3,4}p$"), "")
        .lowercase().filter { it.isLetterOrDigit() }.take(45)

    private const val JS = """(function(){
      var v=[],p=[];
      document.querySelectorAll('a[href]').forEach(function(a){
        var u; try{u=new URL(a.href)}catch(e){return}
        if(u.host!==location.host)return;
        if(u.pathname.indexOf('/my/favorites/videos')===0){p.push(u.origin+u.pathname+u.search);return}
        if(u.pathname.indexOf('/videos/')===0){
          var i=a.querySelector('img');
          v.push({u:u.origin+u.pathname,t:(a.getAttribute('title')||(i&&i.alt)||a.textContent||'').trim()})
        }
      });
      return JSON.stringify({at:location.pathname,v:v,p:p})
    })()"""

    /** Chhupe WebView me saare favourites page (sub group + page 2,3..) padho. id -> (link, title) */
    @SuppressLint("SetJavaScriptEnabled")
    private fun scan(c: Context): Map<String, Pair<String, String>> {
        val main = Handler(Looper.getMainLooper())
        var web: WebView? = null
        var done = CountDownLatch(1)
        var result = ""
        main.post {
            web = WebView(c).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.userAgentString = PopupLogin.cleanUa(c)
                measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(4000, View.MeasureSpec.EXACTLY))
                layout(0, 0, 1080, 4000)
                webViewClient = WebViewClient()
            }
        }
        val found = LinkedHashMap<String, Pair<String, String>>()
        val queue = ArrayList<String>()
        queue.add(DlSettings.getStr(c, K_URL, DEF_URL))
        try {
            var n = 0
            while (n < queue.size && n < 200) {
                done = CountDownLatch(1); result = ""
                val url = queue[n++]
                val latch = done
                main.post { web?.loadUrl(url) }
                Thread.sleep(8000)
                main.post {
                    web?.evaluateJavascript(JS) { r ->
                        result = try { org.json.JSONTokener(r).nextValue() as String } catch (e: Exception) { "" }
                        latch.countDown()
                    }
                }
                if (!latch.await(20, TimeUnit.SECONDS) || result.isEmpty()) throw Exception("page load nahi hua")
                val o = JSONObject(result)
                if (!o.optString("at").startsWith("/my/")) throw Exception("login nahi hai, ek baar browser me login karo")
                val v = o.getJSONArray("v")
                for (i in 0 until v.length()) {
                    val link = v.getJSONObject(i).getString("u")
                    val id = link.trimEnd('/').substringAfterLast('-')
                    val title = v.getJSONObject(i).optString("t").replace(Regex("[\\\\/:*?\"<>|\\s]+"), " ").trim().take(80)
                    val old = found[id]?.second ?: ""
                    if (old.isEmpty() || title.length > old.length) found[id] = link to title
                }
                val p = o.getJSONArray("p")
                for (i in 0 until p.length()) if (p.getString(i) !in queue) queue.add(p.getString(i))
            }
        } finally {
            main.post { web?.destroy() }
        }
        if (found.isEmpty()) throw Exception("koi video nahi mili (page ka design alag ho sakta hai)")
        return found
    }

    /** Blocking. Notification ke liye ek line lautata hai. */
    fun run(c: Context, preview: Boolean): String {
        if (DlSettings.getStr(c, ServerSync.K_USER, "").isEmpty()) return "Server settings me login daalo"
        val found = scan(c)
        val dir = folder(c)
        if (!preview) ServerSync.mkdir(c, "hf2", dir)
        val have = ServerSync.fileNames(c, "hf2", dir).map { key(it) }.toHashSet()
        val busy = ServerSync.history(c).filter { it.state in listOf("queued", "running", "paused") }
            .map { it.name }.map { key(it) }.toHashSet()
        val fresh = found.entries.filter {
            val k = key(it.value.second.ifEmpty { "video " + it.key })
            k !in have && k !in busy
        }
        if (preview) return "Favourites: ${found.size}, HF2 par nahi: ${fresh.size}"
        var sent = 0
        var failed = 0
        for (e in fresh.take(PER_RUN)) {
            val (link, title) = e.value
            val cookie = CookieManager.getInstance().getCookie(link) ?: ""
            val spec = DlSpec(link, cookie, PopupLogin.cleanUa(c), link, title.ifEmpty { "video " + e.key }, "")
            if (ServerSync.sendToHf2(c, dir, spec)) sent++ else failed++
        }
        if (failed > 0) alert(c, "$failed video server ko nahi bhej paye (agli baar dobara koshish)")
        return "$sent server ko bheji, $failed nahi gayi, ${(fresh.size - sent - failed).coerceAtLeast(0)} agli baar"
    }
}

class FavSyncReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = FavSync.start(context, false)
}

class FavSyncService : Service() {
    @Volatile private var running = false
    override fun onBind(intent: Intent?): IBinder? = null

    private fun note(text: String, ongoing: Boolean): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val b = if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel("favsync", "Auto save", NotificationManager.IMPORTANCE_LOW))
            Notification.Builder(this, "favsync")
        } else @Suppress("DEPRECATION") Notification.Builder(this)
        return b.setSmallIcon(android.R.drawable.stat_sys_download_done).setContentTitle("Auto save")
            .setContentText(text).setOngoing(ongoing).build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(7302, note("Favourites check ho rahe hain…", true))
        if (running) return START_NOT_STICKY
        running = true
        val preview = intent?.getBooleanExtra("preview", false) ?: false
        val wake = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lion:favsync")
        wake.acquire(60 * 60 * 1000L)
        Thread {
            val msg = try { FavSync.run(applicationContext, preview) }
                catch (e: Throwable) {
                    val why = "Nahi ho paya: " + (e.message ?: e.javaClass.simpleName)
                    FavSync.alert(applicationContext, why)
                    why
                }
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(7303, note(msg, false))
            if (wake.isHeld) wake.release()
            running = false
            stopForeground(true)
            stopSelf()
        }.start()
        return START_NOT_STICKY
    }
}
