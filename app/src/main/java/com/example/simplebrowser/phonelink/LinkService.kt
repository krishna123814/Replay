package com.example.simplebrowser.phonelink

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.MediaStore
import android.util.Base64
import androidx.core.app.NotificationCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

/** Phone par chhota server: hotspot se juda PC isse baat karta hai. */
class LinkService : Service() {

    private var server: ServerSocket? = null
    private val pool = Executors.newFixedThreadPool(6)
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null
    private val seen = HashMap<String, Long>()
    private val main = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        LinkHist.init(this)
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(CH, "Mera Phone (PC link)", NotificationManager.IMPORTANCE_LOW)
            )
            nm.createNotificationChannel(
                NotificationChannel(CH_IN, "PC se aaya", NotificationManager.IMPORTANCE_HIGH)
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, PhoneLinkActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val n: Notification = NotificationCompat.Builder(this, CH)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Lion: PC link chalu hai")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(ID, n)
        }
        if (server == null) startServer()
        return START_STICKY
    }

    private fun startServer() {
        try {
            val s = ServerSocket(PhoneLink.PORT)
            server = s
            PhoneLink.running = true
            wake = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lion:phonelink")
            wake?.acquire()
            @Suppress("DEPRECATION")
            wifi = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "lion:phonelink")
            wifi?.acquire()
            Thread {
                while (!s.isClosed) {
                    try {
                        val sock = s.accept()
                        pool.execute { serve(sock) }
                    } catch (e: Exception) {
                        if (s.isClosed) break
                    }
                }
            }.start()
        } catch (e: Exception) {
            PhoneLink.running = false
            stopSelf()
        }
    }

    override fun onDestroy() {
        PhoneLink.running = false
        PhoneLink.clearNotes()
        try { server?.close() } catch (_: Exception) { }
        server = null
        pool.shutdownNow()
        try { wake?.release() } catch (_: Exception) { }
        try { wifi?.release() } catch (_: Exception) { }
        super.onDestroy()
    }

    // ── HTTP ───────────────────────────────────────────────────────
    private fun line(i: InputStream): String {
        val sb = StringBuilder()
        while (sb.length < 4000) {
            val b = i.read()
            if (b < 0 || b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
        }
        return sb.toString()
    }

    private fun serve(sock: Socket) {
        try {
            sock.use { s ->
                // sirf local network (hotspot) se
                val a = s.inetAddress
                if (!(a.isSiteLocalAddress || a.isLoopbackAddress || a.isLinkLocalAddress)) return
                s.soTimeout = 30000
                val input = BufferedInputStream(s.getInputStream())
                var len = 0
                while (true) {
                    val h = line(input)
                    if (h.isEmpty()) break
                    if (h.startsWith("content-length:", ignoreCase = true)) {
                        len = h.substringAfter(':').trim().toIntOrNull() ?: 0
                    }
                }
                if (len <= 0 || len > 2_000_000) return
                val body = ByteArray(len)
                var got = 0
                while (got < len) {
                    val r = input.read(body, got, len - got)
                    if (r < 0) return
                    got += r
                }
                val code = PhoneLink.code(this)
                var status = "200 OK"
                val out: ByteArray = try {
                    val req = JSONObject(String(PhoneLink.decrypt(code, body), Charsets.UTF_8))
                    PhoneLink.encrypt(code, handle(req).toString().toByteArray(Charsets.UTF_8))
                } catch (e: Exception) {
                    status = "403 Forbidden"
                    ByteArray(0)
                }
                val os = s.getOutputStream()
                os.write("HTTP/1.1 $status\r\nContent-Length: ${out.size}\r\nConnection: close\r\n\r\n".toByteArray())
                os.write(out)
                os.flush()
            }
        } catch (_: Exception) { }
    }

    private fun fresh(rid: String, ts: Long): Boolean = synchronized(seen) {
        val now = System.currentTimeMillis()
        seen.entries.removeAll { now - it.value > SKEW * 2 }
        if (Math.abs(now - ts) > SKEW || seen.containsKey(rid)) return@synchronized false
        seen[rid] = now
        true
    }

    private fun handle(q: JSONObject): JSONObject {
        val rid = q.getString("rid")
        val res = JSONObject().put("rid", rid)
        if (!fresh(rid, q.getLong("ts"))) return res.put("error", "PC ya phone ka time galat hai")
        PhoneLink.lastSeen = System.currentTimeMillis()
        try {
            when (q.getString("op")) {
                "poll" -> poll(q, res)
                "text" -> text(q)
                "put" -> put(q, res)
                "get" -> get(q, res)
                "done" -> LinkHist.get(q.getString("id"))?.let { LinkHist.set(it, "done") }
                "ctl" -> LinkHist.act(q.getString("id"), q.getString("act"))
                "ls", "read" -> browse(q, res)
                "screen" -> {
                    res.put("share", Screen.shareId)
                    val j = Screen.phoneJpeg
                    if (j != null) res.put("jpg", Base64.encodeToString(j, Base64.NO_WRAP))
                }
                "pcframe" -> {
                    val j = Base64.decode(q.getString("jpg"), Base64.DEFAULT)
                    android.graphics.BitmapFactory.decodeByteArray(j, 0, j.size)?.let { Screen.onPcFrame?.invoke(it) }
                    res.put("go", Screen.wantPc)
                    synchronized(Screen.input) {
                        res.put("input", JSONArray(Screen.input))
                        Screen.input.clear()
                    }
                }
                "textdone" -> PhoneLink.removeText(q.getLong("id"))
                "offalert" -> OfflineAlert.add(this, q.getString("text"))
                else -> res.put("error", "Phone par Lion update karein")
            }
        } catch (e: Exception) {
            res.put("error", e.message ?: "phone par error")
        }
        return res
    }

    private fun browse(q: JSONObject, res: JSONObject) {
        if (!PhoneLink.flag(this, PhoneLink.KEY_BROWSE)) {
            throw IllegalStateException("Phone par \"PC se phone ki files dekhna\" ON karein")
        }
        if (!PhoneBrowse.allowed(this)) throw IllegalStateException("Phone par Lion ko files ki permission dein")
        @Suppress("DEPRECATION")
        val root = Environment.getExternalStorageDirectory()
        val path = q.getString("path")
        if (q.getString("op") == "ls") PhoneBrowse.list(root, path, res)
        else PhoneBrowse.read(root, path, q.getLong("offset"), res)
    }

    private fun poll(q: JSONObject, res: JSONObject) {
        val after = if (q.optString("sess") == PhoneLink.session) q.optLong("after") else 0L
        val notif = q.optBoolean("notif") && PhoneLink.flag(this, PhoneLink.KEY_NOTIF)
        val files = q.optBoolean("files") && PhoneLink.flag(this, PhoneLink.KEY_FILES)
        val wantText = q.optBoolean("texts") && PhoneLink.flag(this, PhoneLink.KEY_CLIP)
        val end = System.currentTimeMillis() + if (q.optBoolean("quick")) 0 else 15000
        synchronized(PhoneLink.lock) {
            while (System.currentTimeMillis() < end) {
                if (Screen.wantPc && !q.optBoolean("pcbusy")) break
                if (Screen.shareId != 0L && q.optLong("shown") != Screen.shareId) break
                if (notif && PhoneLink.notesAfter(after).isNotEmpty()) break
                if (files && LinkHist.offers().isNotEmpty()) break
                if (q.has("xrev") && q.optLong("xrev") != LinkHist.rev) break
                if (wantText && PhoneLink.texts().isNotEmpty()) break
                val left = end - System.currentTimeMillis()
                if (left > 0) PhoneLink.lock.wait(left)
            }
        }
        val events = JSONArray()
        if (notif) {
            for (n in PhoneLink.notesAfter(after)) {
                events.put(
                    JSONObject().put("seq", n.seq).put("app", n.app)
                        .put("title", n.title).put("text", n.text)
                )
            }
        }
        val list = JSONArray()
        if (files) {
            for (o in LinkHist.offers()) list.put(JSONObject().put("id", o.id).put("name", o.name))
        }
        res.put("xrev", LinkHist.rev).put("xfers", LinkHist.forPc())
        res.put("sess", PhoneLink.session).put("events", events).put("files", list)
        val texts = JSONArray()
        if (wantText) {
            for (t in PhoneLink.texts()) texts.put(JSONObject().put("id", t.seq).put("text", t.text))
        }
        res.put("texts", texts)
        res.put("wantpc", Screen.wantPc)
        res.put("share", Screen.shareId)
        if (PhoneLink.flag(this, PhoneLink.KEY_STATUS)) {
            val b = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            if (b != null) {
                val level = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = b.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                val st = b.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                if (level >= 0 && scale > 0) res.put("battery", level * 100 / scale)
                res.put("charging", st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL)
            }
        }
    }

    private fun alert(title: String, body: String, intent: Intent?) {
        val b = NotificationCompat.Builder(this, CH_IN)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
        if (intent != null) {
            b.setContentIntent(
                PendingIntent.getActivity(
                    this, body.hashCode(), intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            )
        }
        getSystemService(NotificationManager::class.java).notify(ID + 1, b.build())
    }

    private fun text(q: JSONObject) {
        if (!PhoneLink.flag(this, PhoneLink.KEY_CLIP)) throw IllegalStateException("Phone par clipboard OFF hai")
        val t = q.getString("text")
        main.post {
            try {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("PC", t))
            } catch (_: Exception) { }
        }
        if (q.optBoolean("manual")) {
            val s = t.trim()
            val link = if ((s.startsWith("http://") || s.startsWith("https://")) && !s.contains(' ')) {
                Intent(Intent.ACTION_VIEW, Uri.parse(s))
            } else {
                null
            }
            alert(if (link != null) "PC se link (kholne ke liye dabayein)" else "PC se text (copy ho gaya)", s.take(200), link)
        }
    }

    private fun put(q: JSONObject, res: JSONObject) {
        if (!PhoneLink.flag(this, PhoneLink.KEY_FILES)) throw IllegalStateException("Phone par file transfer OFF hai")
        val id = q.getString("id").filter { it.isLetterOrDigit() }
        val name = q.getString("name").substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[:*?\"<>|]"), "_").ifBlank { "file" }
        val r = synchronized(LinkHist) { LinkHist.get(id) }
            ?: LinkHist.Rec(id, name, q.optLong("size"), false).also { LinkHist.add(it) }
        val data = Base64.decode(q.getString("data"), Base64.DEFAULT)
        val offset = q.getLong("offset")
        var finish = false
        synchronized(LinkHist) {
            if (r.state == "run") {
                val tmp = LinkHist.temp(r)
                if (tmp.length() < offset) {
                    res.put("have", tmp.length())   // PC yahin se dobara bheje
                } else {
                    RandomAccessFile(tmp, "rw").use {
                        it.setLength(offset)
                        it.seek(offset)
                        it.write(data)
                    }
                    LinkHist.progress(r, offset + data.size)
                    finish = q.optBoolean("last")
                    if (finish) r.state = "save"
                }
            }
        }
        if (finish) {
            LinkHist.set(r, "save")
            // badi file save hone me der lagti hai, isliye PC ko intezaar nahi karwate
            Thread {
                val tmp = LinkHist.temp(r)
                try {
                    r.uri = save(tmp, r.name)
                    LinkHist.set(r, "done")
                    alert("PC se file aayi", "Download/Lion/FromPC/${r.name}", null)
                } catch (e: Exception) {
                    LinkHist.set(r, "fail")
                }
            }.start()
        }
        res.put("state", r.state)
    }

    private fun save(tmp: File, name: String): String {
        if (Build.VERSION.SDK_INT >= 29) {
            val v = ContentValues()
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Lion/FromPC")
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)
                ?: throw IllegalStateException("file save nahi hui")
            val os = contentResolver.openOutputStream(uri) ?: throw IllegalStateException("file save nahi hui")
            try {
                os.use { o -> tmp.inputStream().use { it.copyTo(o) } }
            } catch (e: Exception) {
                contentResolver.delete(uri, null, null)
                throw e
            }
            return uri.toString()
        } else {
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Lion/FromPC")
            dir.mkdirs()
            var f = File(dir, name)
            if (f.exists()) f = File(dir, "${System.currentTimeMillis()}_$name")
            tmp.copyTo(f)
            return f.absolutePath
        }
    }

    private fun get(q: JSONObject, res: JSONObject) {
        val r = LinkHist.get(q.getString("id")) ?: throw IllegalStateException("file ab nahi hai")
        if (r.state != "run" || r.prep) {
            if (q.optInt("v") < 2) throw IllegalStateException("file ab nahi hai")
            res.put("state", r.state).put("data", "").put("last", false)
            return
        }
        val file = LinkHist.temp(r)
        if (!file.isFile) throw IllegalStateException("file ab nahi hai")
        val offset = q.getLong("offset")
        RandomAccessFile(file, "r").use {
            it.seek(offset)
            val buf = ByteArray(512 * 1024)
            val n = it.read(buf).coerceAtLeast(0)
            res.put("data", Base64.encodeToString(buf, 0, n, Base64.NO_WRAP))
            res.put("last", offset + n >= it.length())
            res.put("state", r.state)
            LinkHist.progress(r, offset + n)
        }
    }

    companion object {
        /** Phone restart / app update ke baad: "PC link chalu" ON ho to link apne aap chalu. */
        fun startIfOn(c: Context) {
            if (PhoneLink.flag(c, PhoneLink.KEY_ON)) {
                androidx.core.content.ContextCompat.startForegroundService(c, Intent(c, LinkService::class.java))
            }
        }

        private const val CH = "phone_link"
        private const val CH_IN = "phone_link_in"
        private const val ID = 7421
        private const val SKEW = 10L * 60L * 1000L
    }
}
