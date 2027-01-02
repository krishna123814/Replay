package com.example.simplebrowser.phonelink

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import java.util.UUID

/** "Mera Phone" screen: code, toggles, PC ko file bhejna. Share menu se bhi yahi khulta hai. */
class PhoneLinkActivity : AppCompatActivity() {

    private lateinit var status: TextView
    private lateinit var codeView: TextView
    private lateinit var history: Button
    private val h = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            refresh()
            h.postDelayed(this, 2000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LinkHist.init(this)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(pad, pad, pad, pad)
        val scroll = ScrollView(this)
        scroll.fitsSystemWindows = true
        scroll.addView(box)

        fun label(t: String, size: Float): TextView {
            val v = TextView(this)
            v.text = t
            v.textSize = size
            v.setPadding(0, pad / 2, 0, pad / 2)
            box.addView(v)
            return v
        }
        fun button(t: String, action: () -> Unit) {
            val b = Button(this)
            b.text = t
            b.setOnClickListener { action() }
            box.addView(b)
        }
        fun toggle(t: String, key: String, after: (Boolean) -> Unit) {
            val s = SwitchCompat(this)
            s.text = t
            s.textSize = 16f
            s.isChecked = PhoneLink.flag(this, key)
            s.setPadding(0, pad / 2, 0, pad / 2)
            s.setOnCheckedChangeListener { _, on ->
                PhoneLink.setFlag(this, key, on)
                after(on)
            }
            box.addView(s)
        }

        label("📱 Mera Phone (PC link)", 20f)
        toggle("PC link chalu", PhoneLink.KEY_ON) { on ->
            if (on) startLink() else stopService(Intent(this, LinkService::class.java))
        }
        status = label("", 13f)
        codeView = label("", 22f)
        codeView.setTextIsSelectable(true)
        button("Naya code banao") {
            PhoneLink.newCode(this)
            refresh()
        }
        toggle("Notifications PC par", PhoneLink.KEY_NOTIF) { on -> if (on) askNotifAccess() }
        toggle("Clipboard / link / text (dono taraf)", PhoneLink.KEY_CLIP) { }
        toggle("File aur photo (dono taraf)", PhoneLink.KEY_FILES) { }
        toggle("Battery aur online status", PhoneLink.KEY_STATUS) { }
        toggle("PC se phone ki files dekhna", PhoneLink.KEY_BROWSE) { on -> if (on) askFileAccess() }
        button("📤 PC ko file / photo bhejo") {
            val i = Intent(Intent.ACTION_GET_CONTENT)
            i.type = "*/*"
            i.addCategory(Intent.CATEGORY_OPENABLE)
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            @Suppress("DEPRECATION")
            startActivityForResult(i, PICK)
        }
        history = Button(this)
        history.isAllCaps = false
        history.setOnClickListener { startActivity(Intent(this, LinkHistoryActivity::class.java)) }
        box.addView(history)
        button("📋 Phone ka clipboard PC ko bhejo") { sendClipboard() }
        button("▶ Copy kiya link PC par chalao (YouTube bhi)") {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val t = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
            val url = Regex("https?://\\S+").find(t)?.value
            if (url == null) Toast.makeText(this, "Pehle video ka link copy karein", Toast.LENGTH_SHORT).show()
            else sendText("lionplay:$url")
        }
        button("🖥 Phone ki screen PC par dikhao") {
            startLink()
            val mp = getSystemService(android.media.projection.MediaProjectionManager::class.java)
            @Suppress("DEPRECATION")
            startActivityForResult(mp.createScreenCaptureIntent(), CAST)
        }
        button("⏹ Screen dikhana band karo") { stopService(Intent(this, ScreenService::class.java)) }
        button("💻 PC ki screen yahan dekho") {
            startLink()
            startActivity(Intent(this, PcScreenActivity::class.java))
        }
        button("Notification access kholo") { openNotifSettings() }
        label(
            "1. Phone ka hotspot chalu karein aur PC ko usse jodein.\n" +
                "2. PC ki Lion me \"Mera Phone\" kholkar upar wala code daalein.",
            13f
        )
        setContentView(scroll)

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        if (savedInstanceState == null) handleShare(intent)
    }

    override fun onResume() {
        super.onResume()
        if (PhoneLink.flag(this, PhoneLink.KEY_ON)) startLink()
        h.post(tick)
    }

    override fun onPause() {
        h.removeCallbacks(tick)
        super.onPause()
    }

    private fun startLink() {
        try {
            ContextCompat.startForegroundService(this, Intent(this, LinkService::class.java))
        } catch (e: Exception) {
            Toast.makeText(this, "Link start nahi hua: " + e.message, Toast.LENGTH_LONG).show()
        }
    }

    private fun hasNotifAccess() = NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)

    private fun askNotifAccess() {
        if (!hasNotifAccess()) openNotifSettings()
    }

    private fun askFileAccess() {
        if (PhoneBrowse.allowed(this)) return
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))
                )
            } else {
                requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE), PICK)
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Settings me Lion ko files ki permission dein", Toast.LENGTH_LONG).show()
        }
    }

    private fun openNotifSettings() {
        try {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        } catch (e: Exception) {
            Toast.makeText(this, "Settings me \"Notification access\" kholein", Toast.LENGTH_LONG).show()
        }
    }

    private fun refresh() {
        codeView.text = "Code: " + PhoneLink.code(this)
        val link = when {
            !PhoneLink.running -> "Link band hai"
            System.currentTimeMillis() - PhoneLink.lastSeen < 40000 -> "PC juda hua hai ✅"
            else -> "PC ka intezaar..."
        }
        val access = if (hasNotifAccess()) "" else "\nNotification access abhi nahi diya"
        status.text = link + access
        val list = LinkHist.visible()
        val now = list.lastOrNull { !it.finished && it.state != "pause" && it.state != "fail" } ?: list.firstOrNull()
        history.text = if (now == null) "📜 Transfer history"
        else "📜 History: ${now.name}\n${LinkHist.percent(now)}% • ${LinkHist.status(now)}"
    }

    private fun handleShare(i: Intent?) {
        if (i == null) return
        val list = ArrayList<Uri>()
        @Suppress("DEPRECATION")
        when (i.action) {
            Intent.ACTION_SEND -> (i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))?.let { list.add(it) }
            Intent.ACTION_SEND_MULTIPLE -> i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let { list.addAll(it) }
        }
        if (list.isNotEmpty()) offer(list)
        else if (i.action == Intent.ACTION_SEND) i.getCharSequenceExtra(Intent.EXTRA_TEXT)?.let {
            val url = Regex("https?://\\S+").find(it.toString())?.value
            if (url == null) sendText(it.toString())
            else {
                PhoneLink.setFlag(this, PhoneLink.KEY_ON, true)
                startLink()
                sendText("lionplay:$url")
                finish()
            }
        }
    }

    private fun sendClipboard() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val t = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        if (t.isNullOrBlank()) Toast.makeText(this, "Clipboard khali hai", Toast.LENGTH_SHORT).show()
        else sendText(t)
    }

    private fun sendText(t: String) {
        if (!PhoneLink.flag(this, PhoneLink.KEY_CLIP)) {
            Toast.makeText(this, "Clipboard / link / text OFF hai", Toast.LENGTH_SHORT).show()
            return
        }
        PhoneLink.addText(t)
        Toast.makeText(this, "PC ko jayega (PC par Lion chalu ho)", Toast.LENGTH_SHORT).show()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == CAST) {
            if (resultCode == RESULT_OK && data != null) ContextCompat.startForegroundService(this,
                Intent(this, ScreenService::class.java).putExtra("code", resultCode).putExtra("data", data))
            return
        }
        if (requestCode != PICK || resultCode != RESULT_OK || data == null) return
        val list = ArrayList<Uri>()
        val clip = data.clipData
        if (clip != null) {
            for (n in 0 until clip.itemCount) list.add(clip.getItemAt(n).uri)
        } else {
            data.data?.let { list.add(it) }
        }
        offer(list)
    }

    private fun offer(uris: List<Uri>) {
        val app = applicationContext
        if (!PhoneLink.flag(app, PhoneLink.KEY_FILES)) {
            Toast.makeText(app, "File transfer OFF hai", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(app, "PC ke liye taiyaar ho rahi hai (History me dekhein)", Toast.LENGTH_SHORT).show()
        Thread {
            // pehle sab history me dikhao, phir ek ek copy karo
            val todo = uris.map { u ->
                var name = u.lastPathSegment ?: "file"
                var size = 0L
                try {
                    app.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                        if (c.moveToFirst()) {
                            c.getString(0)?.let { name = it }
                            size = c.getLong(1)
                        }
                    }
                } catch (_: Exception) { }
                val r = LinkHist.Rec(UUID.randomUUID().toString().replace("-", ""), name, size, true, prep = true)
                LinkHist.add(r)
                u to r
            }
            for ((u, r) in todo) {
                if (r.state == "cancel") continue
                try {
                    val f = LinkHist.temp(r)
                    var copied = 0L
                    app.contentResolver.openInputStream(u)!!.use { i ->
                        f.outputStream().use { o ->
                            val buf = ByteArray(1024 * 1024)
                            while (r.state != "cancel") {
                                val n = i.read(buf)
                                if (n < 0) break
                                o.write(buf, 0, n)
                                copied += n
                                LinkHist.progress(r, copied)
                            }
                        }
                    }
                    LinkHist.ready(r, copied)
                } catch (_: Exception) {
                    r.prep = false
                    LinkHist.temp(r).delete()
                    LinkHist.set(r, "fail")
                }
            }
        }.start()
    }

    companion object {
        private const val PICK = 41
        private const val CAST = 42
    }
}
