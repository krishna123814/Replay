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

/** xHamster favourites -> HF (server khud download karta hai; Telegram summary bhi server bhejta hai). */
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
        if (ServerSync.store(c) == "hf" && ServerSync.path(c) != "/") ServerSync.path(c) else "/xHamster"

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
        val d = AlertDialog.Builder(t).setTitle("⭐ Favourites → HF " + folder(c))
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
      var pl=[], max=1, locked=0, v=[];
      document.querySelectorAll('a[href]').forEach(function(a){
        var u; try{u=new URL(a.href)}catch(e){return}
        var path=u.pathname.replace(/\/$/,'');
        if(u.host===location.host && /^\/my\/favorites\/videos\/[0-9a-f]{24}[^\/]*$/.test(path)) pl.push(u.origin+path);
      });
      document.querySelectorAll('nav[class*=pagination] *').forEach(function(e){
        var t=e.textContent.trim(); if(e.children.length===0 && /^\d+$/.test(t)) max=Math.max(max,parseInt(t,10))
      });
      // sirf playlist ke apne card (recommended videos nahi)
      var seen=window.__fav||(window.__fav={});
      document.querySelectorAll('div.video_block[data-ecommerce-list-name="default"] [data-video-id]').forEach(function(c){
        var id=c.getAttribute('data-video-id'), a=c.querySelector('a[href*="/videos/"]');
        if(!a){ if(/not available in your country/i.test(c.textContent)) seen[id]={x:1}; return }
        var i=c.querySelector('img[alt]'), t=i?i.alt.trim():'';
        c.querySelectorAll('a[href*="/videos/"]').forEach(function(l){var s=l.textContent.trim(); if(!t&&!/^Watched/.test(s))t=s});
        var u=new URL(a.href); seen[id]={u:u.origin+u.pathname,t:t}
      });
      Object.keys(seen).forEach(function(k){ if(seen[k].x) locked++; else v.push(seen[k]) });
      var h=document.querySelector('h3[class*="title-"]');
      var m=h?h.parentElement.textContent.trim().match(/^([\s\S]*?)\s*(\d+)$/):null;
      var bottom=window.innerHeight+window.pageYOffset>=document.documentElement.scrollHeight-200;
      window.scrollBy(0,1500); window.dispatchEvent(new Event('scroll'));
      return JSON.stringify({at:location.pathname,v:v,pl:pl,max:max,locked:locked,bottom:bottom,
        name:m?m[1].trim():'',total:m?parseInt(m[2],10):0})
    })()"""

    private val buf = StringBuilder()

    /** Poora record jama hota hai, aakhir me ek hi message. */
    @Synchronized fun log(c: Context, line: String) {
        val t = java.text.SimpleDateFormat("mm:ss", java.util.Locale.US).format(java.util.Date())
        buf.append(t).append(' ').append(line.take(200)).append('\n')
    }

    @Synchronized fun flush(c: Context) {
        if (buf.isEmpty()) return
        var text = "⭐ Favourites report + log\n$buf"
        if (text.length > 3900) text = text.take(1200) + "\n… (beech ki lines kati) …\n" + text.takeLast(2600)
        try { OfflineAlert.add(c, text) } catch (_: Throwable) { }
        buf.setLength(0)
    }

    private class Scan(val videos: LinkedHashMap<String, Pair<String, String>>, val lines: List<String>)

    /** Page kholo aur videos ki ginti tikne tak ruko. Na khule to null. */
    private fun load(c: Context, main: Handler, web: WebView, url: String): JSONObject? {
        val short = url.substringAfter("/my/favorites/")
        repeat(2) { attempt ->
            var seen = "page se jawab nahi"
            main.post { web.loadUrl(url) }
            Thread.sleep(3000)
            var last = -1
            var same = 0
            for (t in 0 until 40) {
                Thread.sleep(1500)
                val latch = CountDownLatch(1)
                var res = ""
                main.post {
                    web.evaluateJavascript(JS) { r ->
                        res = try { org.json.JSONTokener(r).nextValue() as String } catch (e: Exception) { "" }
                        latch.countDown()
                    }
                }
                if (!latch.await(10, TimeUnit.SECONDS) || res.isEmpty()) continue
                val o = JSONObject(res)
                val want = android.net.Uri.parse(url).path?.trimEnd('/') ?: ""
                val at = o.optString("at").trimEnd('/')
                if (at.isNotEmpty() && !at.startsWith("/my/")) throw Exception("login nahi hai, ek baar browser me login karo")
                if (at != want && !(want.endsWith("/1") && at == want.dropLast(2))) continue
                seen = "at=$at videos=${o.getJSONArray("v").length()} locked=${o.getInt("locked")} pages=${o.getInt("max")} neeche=${o.optBoolean("bottom")}"
                val n = o.getJSONArray("v").length() + o.getInt("locked") + o.getJSONArray("pl").length()
                same = if (n == last) same + 1 else 0
                last = n
                // neeche tak pahunch gaye aur ginti 3 baar se tiki hai
                val pg = url.substringAfterLast('/').toIntOrNull() ?: 1
                val expect = minOf(60, o.getInt("total") - (pg - 1) * 60)
                val got = o.getJSONArray("v").length() + o.getInt("locked")
                if (n > 0 && same >= 3 && ((expect > 0 && got >= expect) || t > 30)) return o
            }
            log(c, "Nahi khula: $short, aakhri haal: $seen")
        }
        return null
    }

    /** Har playlist ke saare page (/2, /3 ...) padho. */
    @SuppressLint("SetJavaScriptEnabled")
    private fun scan(c: Context): Scan {
        val main = Handler(Looper.getMainLooper())
        var web: WebView? = null
        val ready = CountDownLatch(1)
        main.post {
            web = WebView(c).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.userAgentString = PopupLogin.cleanUa(c)
                measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(12000, View.MeasureSpec.EXACTLY))
                layout(0, 0, 1080, 12000)
                webViewClient = WebViewClient()
            }
            ready.countDown()
        }
        val found = LinkedHashMap<String, Pair<String, String>>()
        val lines = ArrayList<String>()
        try {
            ready.await(20, TimeUnit.SECONDS)
            val w = web ?: throw Exception("WebView nahi bana")
            val home = load(c, main, w, DlSettings.getStr(c, K_URL, DEF_URL)) ?: throw Exception("favourites page load nahi hua")
            val pl = home.getJSONArray("pl")
            val lists = (0 until pl.length()).map { pl.getString(it) }.distinct()
            if (lists.isEmpty()) throw Exception("koi playlist nahi mili (page ka design alag ho sakta hai)")
            log(c, "${lists.size} playlist mili")
            for ((li, base) in lists.withIndex()) {
                log(c, "▶ Playlist ${li + 1}/${lists.size}: ${base.substringAfterLast('/').substringAfter('-')}")
                var page = 1; var max = 1; var total = 0; var locked = 0
                var name = base.substringAfterLast('/').substringAfter('-')
                val ids = HashSet<String>()
                val bad = ArrayList<Int>()
                val counts = ArrayList<Int>()
                while (page <= max && page <= 100) {
                    val o = load(c, main, w, if (page == 1) base else "$base/$page")
                    if (o == null) { bad.add(page); page++; continue }
                    max = maxOf(max, o.getInt("max"))
                    locked += o.getInt("locked")
                    if (page == 1) { total = o.getInt("total"); if (o.getString("name").isNotEmpty()) name = o.getString("name") }
                    val v = o.getJSONArray("v")
                    val before = ids.size
                    for (i in 0 until v.length()) {
                        val link = v.getJSONObject(i).getString("u")
                        val id = link.substringAfterLast('-')
                        ids.add(id)
                        val title = v.getJSONObject(i).optString("t").replace(Regex("[\\\\/:*?\"<>|\\s]+"), " ").trim().take(80)
                        if (title.length >= (found[id]?.second?.length ?: 0)) found[id] = link to title
                    }
                    counts.add(ids.size - before)
                    log(c, "Page $page: ${ids.size - before} nayi, playlist me ab tak ${ids.size}" + if (total > 0) "/$total" else "")
                    page++
                }
                var line = "$name: ${ids.size}" + (if (total > 0) "/$total" else "") + " mili"
                line += "\n  • ${counts.size} page padhe, har page par: ${counts.joinToString()}"
                if (locked > 0) line += "\n  • $locked: aapke desh me available nahi (locked)"
                if (bad.isNotEmpty()) line += "\n  • page ${bad.joinToString()} load nahi hua (net / site)"
                val rest = total - ids.size - locked
                if (total > 0 && rest > 0) line += "\n  • $rest: page par nahi dikhi (hati hui / private ho sakti hai, pakka pata nahi)"
                lines.add(line)
            }
        } finally {
            main.post { web?.destroy() }
        }
        if (found.isEmpty()) throw Exception("koi video nahi mili\n" + lines.joinToString("\n"))
        return Scan(found, lines)
    }

    /** Blocking. Notification ke liye ek line lautata hai. */
    fun run(c: Context, preview: Boolean): String {
        if (DlSettings.getStr(c, ServerSync.K_USER, "").isEmpty()) return "Server settings me login daalo".also { alert(c, it) }
        log(c, "=== Shuru: " + (if (preview) "sirf jaanch" else "save") + " ===")
        val scan = scan(c)
        val found = scan.videos
        val dir = folder(c)
        if (!preview) ServerSync.mkdir(c, "hf", dir)
        log(c, "HF folder $dir padh raha")
        val files = ServerSync.fileNames(c, "hf", dir)
        val have = files.map { key(it) }.toHashSet()
        log(c, "HF par ${files.size} file. Server ki download list le raha")
        val refreshed = CountDownLatch(1)
        ServerSync.refreshServer(c) { refreshed.countDown() }
        refreshed.await(20, TimeUnit.SECONDS)
        val hist = ServerSync.history(c)
        log(c, "Server history: " + hist.groupingBy { it.state }.eachCount().entries.joinToString { "${it.key}=${it.value}" }.ifEmpty { "khali" })
        val busy = hist.filter { it.state in listOf("queued", "running", "paused") }.map { it.url }.toHashSet()
        // Ek jaise title wali videos ko ID se pehchano
        val same = found.values.groupingBy { key(it.second) }.eachCount()
        fun nameOf(id: String, title: String) = when {
            title.isEmpty() -> "video $id"
            (same[key(title)] ?: 0) > 1 -> "[$id] $title"
            else -> title
        }
        fun vid(u: String) = u.trimEnd('/').substringAfterLast('-')
        val saved = hist.filter { it.state == "done" }.map { vid(it.url) }.toHashSet()
        var byName = 0
        var byHist = 0
        val fresh = found.entries.filter {
            if (key(nameOf(it.key, it.value.second)) in have) byName++
            else if (vid(it.value.first) in saved) byHist++
            key(nameOf(it.key, it.value.second)) !in have && vid(it.value.first) !in saved && it.value.first !in busy
        }
        val out = ArrayList(scan.lines)
        out.add("Pehle se saved: naam se $byName, server history se $byHist")
        out.add("Kul alag videos: ${found.size}, HF par nahi: ${fresh.size}")
        val why = ArrayList<String>()
        for (e in fresh) {
            val last = hist.firstOrNull { it.url == e.value.first } ?: continue
            if (last.state in listOf("error", "lost", "cancelled"))
                why.add("• ${nameOf(e.key, e.value.second).take(50)}: ${last.error.ifEmpty { last.state }.take(150)}")
        }
        var result = "Favourites: ${found.size}, HF par nahi: ${fresh.size}"
        if (!preview) {
            var sent = 0
            for (e in fresh.take(PER_RUN)) {
                val (link, title) = e.value
                val name = nameOf(e.key, title)
                val cookie = CookieManager.getInstance().getCookie(link) ?: ""
                val err = ServerSync.sendToHf2(c, dir, DlSpec(link, cookie, PopupLogin.cleanUa(c), link, name, ""))
                
                if (err == null) sent++ else why.add("• ${name.take(50)}: server ko nahi gayi, $err")
            }
            result = "$sent server ko bheji, ${(fresh.size - sent).coerceAtLeast(0)} baaki"
            out.add(result + " (ek baar me $PER_RUN)")
        }
        if (why.isNotEmpty()) {
            out.add("Download na hone ki wajah:")
            out.addAll(why.take(40))
            if (why.size > 40) out.add("…aur ${why.size - 40}")
        }
        log(c, "=== Nateeja ===")
        out.forEach { buf.append(it.take(200)).append('\n') }
        flush(c)
        return result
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
                    FavSync.log(applicationContext, "❌ Yahan ruka: $why")
                    FavSync.flush(applicationContext)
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
