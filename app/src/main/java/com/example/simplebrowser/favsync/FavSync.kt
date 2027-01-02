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

    fun start(c: Context, preview: Boolean, full: Boolean = false) {
        try {
            val i = Intent(c, FavSyncService::class.java).putExtra("preview", preview).putExtra("full", full)
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
        } catch (e: Throwable) {
            alert(c, "Background me shuru nahi hua, app ki battery restriction hatao")
            Toast.makeText(c, "Auto save shuru nahi hua: app ki battery restriction hatao", Toast.LENGTH_LONG).show()
        }
    }

    fun dialog(t: Context, overlay: Boolean) {
        val c = t.applicationContext
        val items = arrayOf(if (on(c)) "Auto save: ON (band karo)" else "Auto save: OFF (chalu karo)",
            "Sirf jaanch (kuch download nahi)", "Abhi save karo",
            "Poora scan (sab page dobara, sirf jaanch)")
        val d = AlertDialog.Builder(t).setTitle("⭐ Favourites → HF " + folder(c))
            .setItems(items) { _, i ->
                if (i == 0) {
                    DlSettings.setBool(c, K_ON, !on(c)); arm(c)
                    Toast.makeText(c, if (on(c)) "Har 12 ghante me check hoga" else "Band", Toast.LENGTH_SHORT).show()
                } else start(c, i != 2, i == 3)
            }.create()
        if (overlay && Build.VERSION.SDK_INT >= 26) d.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        d.show()
    }

    // title se quality / [id] / (2) hata ke milaan
    private fun key(n: String): String = n.replace(Regex("\\.(mp4|ts|mkv|webm)$", RegexOption.IGNORE_CASE), "")
        .replace(Regex("\\s*\\(\\d+\\)$"), "").replace(Regex("_\\d{3,4}p$"), "")
        .lowercase().filter { it.isLetterOrDigit() }

    /** Link me English naam hota hai (title Hindi me aaye tab bhi): .../videos/<naam>-<id> */
    private fun slug(link: String) = key(link.trimEnd('/').substringAfterLast('/').substringBeforeLast('-'))

    private fun sameSlug(file: String, s: String) =
        s.isNotEmpty() && (file == s || (minOf(file.length, s.length) >= 30 && (file.startsWith(s) || s.startsWith(file))))

    /** Poora naam same, ya lamba naam beech se kata hua (kam se kam 40 akshar same). */
    private fun same(a: String, b: String) =
        a == b || (minOf(a.length, b.length) >= 40 && (a.startsWith(b) || b.startsWith(a)))

    @Volatile var progress: (String) -> Unit = {}

    private val durs = HashMap<String, Int>()          // video id -> second

    /** MP4 ke header (moov/mvhd) se lambai, second me. Pata na chale to 0. Ek baar padh ke yaad rakhta hai. */
    private fun mp4Seconds(c: Context, path: String, deadline: Long): Int {
        val cache = c.getSharedPreferences("favdur", Context.MODE_PRIVATE)
        val old = cache.getInt(path, 0)
        if (old > 0) return old
        if (System.currentTimeMillis() > deadline) return 0      // time khatam: agli baar
        fun num(b: ByteArray, at: Int, n: Int): Long {
            var v = 0L
            for (i in at until at + n) v = (v shl 8) or (b[i].toLong() and 255)
            return v
        }
        try {
            var off = 0L
            for (step in 0 until 12) {
                if (System.currentTimeMillis() > deadline) return 0
                val h = ServerSync.readRange(c, "hf", path, off, 16) ?: return 0
                if (h.size < 16) return 0
                var size = num(h, 0, 4)
                if (size == 1L) size = num(h, 8, 8)
                if (String(h, 4, 4, Charsets.ISO_8859_1) == "moov") {
                    val b = ServerSync.readRange(c, "hf", path, off, 256) ?: return 0
                    val i = String(b, Charsets.ISO_8859_1).indexOf("mvhd")
                    if (i < 0) return 0
                    val v1 = b[i + 4].toInt() == 1
                    val scale = num(b, i + if (v1) 24 else 16, 4)
                    val dur = num(b, i + if (v1) 28 else 20, if (v1) 8 else 4)
                    val sec = if (scale > 0) (dur / scale).toInt() else 0
                    if (sec > 0) cache.edit().putInt(path, sec).apply()
                    return sec
                }
                if (size < 8) return 0
                off += size
            }
        } catch (_: Throwable) { }
        return 0
    }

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
        if(!a){ if(!seen[id]) seen[id]={x:1}; return }
        var i=c.querySelector('img[alt]'), t=i?i.alt.trim():'';
        c.querySelectorAll('a[href*="/videos/"]').forEach(function(l){var s=l.textContent.trim(); if(!t&&!/^Watched/.test(s))t=s});
        var d=0; c.querySelectorAll('a[href*=\"/videos/\"]').forEach(function(l){var x=l.querySelector('img')&&l.textContent.match(/(?:(\d+):)?(\d{1,2}):(\d{2})\s*$/); if(x)d=(+(x[1]||0))*3600+(+x[2])*60+(+x[3])});
        var u=new URL(a.href); seen[id]={u:u.origin+u.pathname,t:t,d:d}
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
    private fun scan(c: Context, full: Boolean): Scan {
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
            val store = c.getSharedPreferences("favlist", Context.MODE_PRIVATE)
            for ((li, base) in lists.withIndex()) {
                var name = base.substringAfterLast('/').substringAfter('-')
                val saved = if (full) null else store.getString(base, null)?.let { JSONObject(it) }
                val items = saved?.getJSONObject("items") ?: JSONObject()
                val oldTotal = saved?.optInt("total") ?: 0
                var page = 1; var max = 1; var total = 0; var locked = 0; var fresh = 0; var read = 0
                val bad = ArrayList<Int>()
                while (page <= max && page <= 100) {
                    progress("Playlist ${li + 1}/${lists.size}, page $page" + if (page > 1) "/$max" else "")
                    val o = load(c, main, w, if (page == 1) base else "$base/$page")
                    if (o == null) { bad.add(page); page++; continue }
                    read++
                    max = maxOf(max, o.getInt("max"))
                    locked += o.getInt("locked")
                    if (page == 1) { total = o.getInt("total"); if (o.getString("name").isNotEmpty()) name = o.getString("name") }
                    val v = o.getJSONArray("v")
                    var added = 0
                    for (i in 0 until v.length()) {
                        val x = v.getJSONObject(i)
                        val link = x.getString("u")
                        val id = link.substringAfterLast('-')
                        if (!items.has(id)) added++
                        val title = x.optString("t").replace(Regex("[\\\\/:*?\"<>|\\s]+"), " ").trim().take(80)
                        items.put(id, JSONObject().put("u", link).put("t", title).put("d", x.optInt("d")))
                    }
                    fresh += added
                    log(c, "$name page $page: $added nayi")
                    // saved list hai aur is page par kuch naya nahi (total ka badhav bhi mil chuka) to ruko
                    if (saved != null && added == 0 && fresh >= total - oldTotal) break
                    page++
                }
                for (id in items.keys()) {
                    val x = items.getJSONObject(id)
                    found[id] = x.getString("u") to x.getString("t")
                    if (x.optInt("d") > 0) durs[id] = x.getInt("d")
                }
                // adhoora scan "saved" nahi mana jata, agli baar poora hoga
                if (bad.isEmpty()) store.edit().putString(base, JSONObject().put("total", total).put("items", items).toString()).apply()
                var line = "$name: ${items.length()}" + (if (total > 0) "/$total" else "") +
                    " (nayi $fresh, $read page padhe)"
                if (saved == null && locked > 0) line += "\n  • $locked: locked / link nahi"
                if (bad.isNotEmpty()) line += "\n  • page ${bad.joinToString()} load nahi hua"
                lines.add(line)
            }
        } finally {
            main.post { web?.destroy() }
        }
        if (found.isEmpty()) throw Exception("koi video nahi mili\n" + lines.joinToString("\n"))
        return Scan(found, lines)
    }

    /** Blocking. Notification ke liye ek line lautata hai. */
    fun run(c: Context, preview: Boolean, full: Boolean = false): String {
        if (DlSettings.getStr(c, ServerSync.K_USER, "").isEmpty()) return "Server settings me login daalo".also { alert(c, it) }
        log(c, "=== Shuru: " + (if (preview) "sirf jaanch" else "save") + " ===")
        val scan = scan(c, full)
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
        val dup = found.values.groupingBy { key(it.second) }.eachCount()
        fun nameOf(id: String, title: String) = when {
            title.isEmpty() -> "video $id"
            (dup[key(title)] ?: 0) > 1 -> "[$id] $title"
            else -> title
        }
        fun vid(u: String) = u.trimEnd('/').substringAfterLast('-')
        val saved = hist.filter { it.state == "done" }.map { vid(it.url) }.toHashSet()
        var byName = 0
        var byHist = 0
        var fresh = found.entries.filter {
            val k = key(nameOf(it.key, it.value.second))
            val s = slug(it.value.first)
            val hit = have.any { h -> same(h, k) || sameSlug(h, s) }
            if (hit) byName++
            else if (vid(it.value.first) in saved) byHist++
            !hit && vid(it.value.first) !in saved && it.value.first !in busy
        }
        val out = ArrayList(scan.lines)
        out.add("Pehle se saved: naam se $byName, server history se $byHist")
        out.add("Kul alag videos: ${found.size}")
        // Lambai se milaan: sirf wahi HF files jo naam se kisi se nahi mili
        val favKeys = found.entries.map { key(nameOf(it.key, it.value.second)) }
        val slugs = found.values.map { slug(it.first) }
        val loose = ServerSync.filePaths(c, "hf", dir)
            .filter { p -> val h = key(p.substringAfterLast('/')); favKeys.none { same(h, it) } && slugs.none { sameSlug(h, it) } }
        log(c, "${loose.size} na-mili HF files ki lambai padh raha")
        val deadline = System.currentTimeMillis() + 5 * 60 * 1000L
        val pool = java.util.concurrent.Executors.newFixedThreadPool(6)
        val count = java.util.concurrent.atomic.AtomicInteger()
        val secs = java.util.concurrent.ConcurrentHashMap<String, Int>()
        pool.invokeAll(loose.map { path ->
            java.util.concurrent.Callable {
                secs[path] = mp4Seconds(c, path, deadline)
                progress("Lambai ${count.incrementAndGet()}/${loose.size}")
            }
        })
        pool.shutdown()
        val len = loose.associateWith { secs[it] ?: 0 }.filterValues { it > 0 }
        if (System.currentTimeMillis() > deadline)
            out.add("Lambai milaan 5 minute par roka: ${len.size}/${loose.size} files padhi, baaki agli jaanch me")
        val used = HashSet<String>()
        val sure = HashSet<String>()
        val maybe = ArrayList<String>()
        val maybeIds = HashSet<String>()
        fun near(id: String, sec: Int, tol: Int) = durs[id]?.let { kotlin.math.abs(it - sec) <= tol } == true
        // 1) lambai + naam ki shuruaat same = pakka
        for (e in fresh) {
            val k = key(e.value.second)
            val f = len.keys.firstOrNull { p ->
                p !in used && near(e.key, len.getValue(p), 2) && key(p.substringAfterLast('/')).let { h -> h.commonPrefixWith(k).length >= 12 || h.commonPrefixWith(slug(e.value.first)).length >= 12 }
            } ?: continue
            used.add(f); sure.add(e.key)
        }
        // 2) sirf lambai, aur dono taraf ek hi jodidaar = shayad
        for (e in fresh.filter { it.key !in sure }) {
            val f = len.keys.filter { it !in used && near(e.key, len.getValue(it), 1) }.singleOrNull() ?: continue
            if (fresh.count { it.key !in sure && near(it.key, len.getValue(f), 1) } != 1) continue
            used.add(f); maybeIds.add(e.key)
            maybe.add("${e.value.second}  <=>  ${f.substringAfterLast('/')}")
        }
        fresh = fresh.filter { it.key !in sure && it.key !in maybeIds }
        out.add("Lambai se: pakka ${sure.size}, shayad ${maybe.size} (dono download nahi honge). Lambai padhi: ${len.size}/${loose.size}")
        // Saboot ke liye poori list phone ke Download folder me
        try {
            val keys = found.entries.map { key(nameOf(it.key, it.value.second)) }
            val unused = files.filter { f -> val h = key(f); keys.none { same(h, it) } && found.values.none { sameSlug(h, slug(it.first)) } }
            java.io.File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "favourites_milaan.txt")
                .writeText("== HF par NAHI maani gayi favourites (${fresh.size}) ==\n" +
                    fresh.joinToString("\n") { "${it.value.second}  |  ${it.value.first}" } +
                    "\n\n== HF ki files jo kisi favourite se nahi mili (${unused.size}) ==\n" +
                    unused.joinToString("\n") +
                    "\n\n== SHAYAD wahi video (sirf lambai same), jaanch lein (${maybe.size}) ==\n" + maybe.joinToString("\n"))
            out.add("Poori list: Download/favourites_milaan.txt (HF ki ${unused.size} file kisi se nahi mili)")
        } catch (e: Throwable) { out.add("List file nahi bani: ${e.message}") }
        val why = ArrayList<String>()
        for (e in fresh) {
            val last = hist.firstOrNull { it.url == e.value.first } ?: continue
            if (last.state in listOf("error", "lost", "cancelled"))
                why.add("• ${nameOf(e.key, e.value.second).take(50)}: ${last.error.ifEmpty { last.state }.take(150)}")
        }
        out.add("HF par nahi: ${fresh.size}")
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
        val full = intent?.getBooleanExtra("full", false) ?: false
        FavSync.progress = { text ->
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(7302, note(text, true))
        }
        Thread {
            val msg = try { FavSync.run(applicationContext, preview, full) }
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
