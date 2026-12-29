package com.example.simplebrowser.phonelink

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.*
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.view.WindowManager
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ImageView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationCompat
import java.io.ByteArrayOutputStream

object Screen {
    @Volatile var phoneJpeg: ByteArray? = null
    @Volatile var wantPc = false
    @Volatile var shareId = 0L
    val input = ArrayList<org.json.JSONObject>()
    @Volatile var onPcFrame: ((Bitmap) -> Unit)? = null
}

/** Phone ki screen capture; PC "screen" op se taaza frame leta hai. */
class ScreenService : Service() {
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private val thread = HandlerThread("lion-screen").apply { start() }
    private var last = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action == "stop") { stopSelf(); return START_NOT_STICKY }
        if (Build.VERSION.SDK_INT >= 26) getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("screen", "Screen share", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 1, Intent(this, ScreenService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(this, "screen")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("Screen PC par dikh rahi hai")
            .addAction(0, "Band karo", stop).setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(8766, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        else startForeground(8766, n)
        if (projection != null) return START_NOT_STICKY
        try {
            @Suppress("DEPRECATION")
            val data = intent.getParcelableExtra<Intent>("data")!!
            val p = getSystemService(MediaProjectionManager::class.java)
                .getMediaProjection(intent.getIntExtra("code", 0), data)!!
            projection = p
            val h = Handler(thread.looper)
            p.registerCallback(object : MediaProjection.Callback() { override fun onStop() { stopSelf() } }, h)
            val m = resources.displayMetrics
            val scale = minOf(1f, 1280f / maxOf(m.widthPixels, m.heightPixels))
            val w = (m.widthPixels * scale).toInt()
            val ht = (m.heightPixels * scale).toInt()
            val r = ImageReader.newInstance(w, ht, PixelFormat.RGBA_8888, 2)
            reader = r
            r.setOnImageAvailableListener({ grab(it) }, h)
            display = p.createVirtualDisplay("lion", w, ht, m.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, h)
            Screen.shareId = System.currentTimeMillis()
            synchronized(PhoneLink.lock) { PhoneLink.lock.notifyAll() }
        } catch (e: Exception) { stopSelf() }
        return START_NOT_STICKY
    }

    private fun grab(r: ImageReader) {
        val img = r.acquireLatestImage() ?: return
        try {
            val now = SystemClock.elapsedRealtime()
            if (now - last < 120) return
            last = now
            val pl = img.planes[0]
            val full = Bitmap.createBitmap(pl.rowStride / pl.pixelStride, img.height, Bitmap.Config.ARGB_8888)
            full.copyPixelsFromBuffer(pl.buffer)
            val out = ByteArrayOutputStream()
            Bitmap.createBitmap(full, 0, 0, img.width, img.height).compress(Bitmap.CompressFormat.JPEG, 55, out)
            Screen.phoneJpeg = out.toByteArray()
        } catch (_: Exception) {
        } finally { img.close() }
    }

    override fun onDestroy() {
        display?.release()
        reader?.close()
        projection?.stop()
        thread.quitSafely()
        Screen.phoneJpeg = null
        Screen.shareId = 0L
        super.onDestroy()
    }
}

/** PC ki screen phone par; touch / touchpad / keyboard se PC chalana. */
class PcScreenActivity : AppCompatActivity() {
    private lateinit var view: ImageView
    private var pad = false
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var downAt = 0L
    private var moved = false
    private var two = false

    private fun send(type: String, x: Double = 0.0, y: Double = 0.0, text: String = "") {
        val o = org.json.JSONObject().put("t", type).put("x", x).put("y", y).put("s", text)
        synchronized(Screen.input) { if (Screen.input.size < 500) Screen.input.add(o) }
    }

    // ungli ki jagah ko PC screen ke 0..1 hisse me badalna
    private fun moveTo(x: Float, y: Float) {
        val d = view.drawable ?: return
        val inv = Matrix()
        view.imageMatrix.invert(inv)
        val p = floatArrayOf(x, y)
        inv.mapPoints(p)
        send("m", (p[0] / d.intrinsicWidth).toDouble().coerceIn(0.0, 1.0), (p[1] / d.intrinsicHeight).toDouble().coerceIn(0.0, 1.0))
    }

    private fun touch(e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; lastX = e.x; lastY = e.y
                downAt = e.eventTime; moved = false; two = false
            }
            MotionEvent.ACTION_POINTER_DOWN -> { two = true; lastY = e.getY(0) }
            MotionEvent.ACTION_MOVE -> {
                if (Math.hypot((e.x - downX).toDouble(), (e.y - downY).toDouble()) > 20) moved = true
                if (two) {
                    val dy = e.getY(0) - lastY
                    if (Math.abs(dy) > 30) { send("s", y = if (dy > 0) 120.0 else -120.0); lastY = e.getY(0) }
                } else if (moved) {
                    if (pad) send("r", (e.x - lastX) * 1.5, (e.y - lastY) * 1.5) else moveTo(e.x, e.y)
                    lastX = e.x; lastY = e.y
                }
            }
            MotionEvent.ACTION_UP -> if (!moved && !two) {
                if (!pad) moveTo(e.x, e.y)
                send(if (e.eventTime - downAt >= 500) "rc" else "lc")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        @Suppress("DEPRECATION")
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.fitsSystemWindows = true
        root.setBackgroundColor(Color.BLACK)
        val bar = LinearLayout(this)
        val mode = Button(this)
        mode.text = "Mode: Touch"
        mode.setOnClickListener { pad = !pad; mode.text = if (pad) "Mode: Mouse pad" else "Mode: Touch" }
        val keys = EditText(this)
        keys.hint = "PC me likhne ke liye"
        keys.setTextColor(Color.WHITE)
        keys.setHintTextColor(Color.GRAY)
        keys.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        keys.maxLines = 1
        keys.setText(" ")
        var busy = false
        var old = " "
        keys.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable) {
                if (busy) return
                val now = s.toString()
                var i = 0
                while (i < old.length && i < now.length && old[i] == now[i]) i++
                repeat(old.length - i) { send("bs") }
                if (now.length > i) send("k", text = now.substring(i))
                old = now
                if (now.isEmpty() || now.length > 200) {
                    busy = true; s.replace(0, s.length, " "); old = " "; busy = false
                }
            }
        })
        val kb = Button(this)
        kb.text = "⌨"
        kb.setOnClickListener {
            keys.requestFocus()
            keys.setSelection(keys.length())
            getSystemService(InputMethodManager::class.java).showSoftInput(keys, 0)
        }
        bar.addView(mode)
        bar.addView(kb)
        bar.addView(keys, LinearLayout.LayoutParams(0, -2, 1f))
        view = ImageView(this)
        view.setOnTouchListener { _, e -> touch(e); true }
        root.addView(bar)
        root.addView(view, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        Screen.onPcFrame = { b -> runOnUiThread { view.setImageBitmap(b) } }
    }

    override fun onStart() {
        super.onStart()
        synchronized(Screen.input) { Screen.input.clear() }
        Screen.wantPc = true
        synchronized(PhoneLink.lock) { PhoneLink.lock.notifyAll() }
    }

    override fun onStop() {
        Screen.wantPc = false
        super.onStop()
    }

    override fun onDestroy() {
        Screen.onPcFrame = null
        super.onDestroy()
    }
}
