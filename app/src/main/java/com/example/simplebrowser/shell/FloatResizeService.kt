package com.example.simplebrowser.shell

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.example.simplebrowser.R
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

private class ResizeHandle(val view: View, val mask: Int, val lp: WindowManager.LayoutParams)

/**
 * Any App Floating (freeform) windows ke liye browser jaisa dot:
 *  - tap = window show/hide
 *  - long-press = pill menu (back, show/hide, maximize, resize mode, settings, close)
 *  - dot ko drag karo = neeche ❌ zone, wahan chhodo to app band
 *  - resize mode ON = 4 kinare + 4 kone se kahin se bhi resize
 * Dot size/opacity browser wali settings (FloatingAppPrefs: dot_size, theme_opacity) se judi hain; rang alag.
 * Best-effort: task id / bounds `dumpsys activity activities` se, resize `am task resize` se (shell server).
 */
class FloatResizeService : Service() {

    private val ui = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var wm: WindowManager
    private val sessions = LinkedHashMap<String, Session>()
    private var screenW = 0
    private var screenH = 0
    private val prefs by lazy { getSharedPreferences("FloatingAppPrefs", Context.MODE_PRIVATE) }
    private val density by lazy { resources.displayMetrics.density }

    private fun dp(v: Int) = (v * density + 0.5f).toInt()
    private fun toast(m: String) { ui.post { try { Toast.makeText(applicationContext, m, Toast.LENGTH_LONG).show() } catch (_: Throwable) { } } }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground()
        val p = intent?.getStringExtra("pkg")
        if (p == null) { if (sessions.isEmpty()) stopSelf(); return START_NOT_STICKY }
        if (!Settings.canDrawOverlays(this)) { toast("Overlay permission chahiye"); if (sessions.isEmpty()) stopSelf(); return START_NOT_STICKY }
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val dm = resources.displayMetrics
        screenW = dm.widthPixels; screenH = dm.heightPixels
        sessions.remove(p)?.destroy()
        val s = Session(p, sessions.size)
        sessions[p] = s
        s.start()
        return START_NOT_STICKY
    }

    private fun removeSession(pkg: String) {
        sessions.remove(pkg)?.destroy()
        if (sessions.isEmpty()) stopSelf()
    }

    override fun onDestroy() {
        for (s in sessions.values) s.destroy()
        sessions.clear()
        ui.removeCallbacksAndMessages(null)
        io.shutdown()
        super.onDestroy()
    }

    private fun overlayType() =
        if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

    private fun newLp(w: Int, h: Int, focusable: Boolean = false) = WindowManager.LayoutParams(
        w, h, overlayType(),
        (if (focusable) 0 else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.START }

    // ───────────── task discovery (service level) ─────────────

    private fun parseTask(pkg: String): Pair<Int, Rect?>? {
        val out = try { ShellCore.exec(this, "dumpsys activity activities") } catch (_: Throwable) { return null }
        if (out.isBlank() || out.startsWith("ERR") || out.startsWith("DENIED")) return null
        val re = Regex("""Task\{[0-9a-f]+ #(\d+)[^}]*A=\d+:${Regex.escape(pkg)}[^}]*\}""")
        var best: Pair<Int, Rect?>? = null
        for (m in re.findAll(out)) {
            val id = m.groupValues[1].toInt()
            val tail = out.substring(m.range.last, minOf(out.length, m.range.last + 4000))
            var r: Rect? = null
            Regex("""mBounds=Rect\((-?\d+), (-?\d+) - (-?\d+), (-?\d+)\)""").find(tail)?.let {
                r = Rect(it.groupValues[1].toInt(), it.groupValues[2].toInt(), it.groupValues[3].toInt(), it.groupValues[4].toInt())
            }
            if (r == null) Regex("""bounds=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]""").find(tail)?.let {
                r = Rect(it.groupValues[1].toInt(), it.groupValues[2].toInt(), it.groupValues[3].toInt(), it.groupValues[4].toInt())
            }
            val cand = Pair(id, r)
            if (m.value.contains("freeform")) return cand
            best = cand
        }
        return best
    }

    // ───────────── ek floating app ka session ─────────────

    private inner class Session(val pkg: String, val index: Int) {
        private var taskId = -1
        private var bounds = Rect()
        private var saved: Rect? = null
        private var hidden = false
        private var maximized = false
        private var resizeMode = false
        private var missing = 0
        private var polling = false
        private val inFlight = AtomicBoolean(false)
        private val minPx = dp(110)
        @Volatile private var dragging = false

        // dot + pill
        private lateinit var dotRoot: LinearLayout
        private lateinit var dotWrapper: FrameLayout
        private lateinit var dotView: View
        private lateinit var pill: LinearLayout
        private lateinit var dotParams: WindowManager.LayoutParams
        private var dotAdded = false
        private var isPillOpen = false
        private var pillOnLeft = false
        private var dotCX = 0
        private var dotCY = 0
        private var btnHide: TextView? = null
        private var btnResize: TextView? = null
        private var btnMax: TextView? = null

        // close zone
        private lateinit var closeZone: FrameLayout
        private lateinit var closeParams: WindowManager.LayoutParams
        private var closeShown = false

        // resize handles
        private val handles = ArrayList<ResizeHandle>()
        private var settingsPanel: View? = null

        private val collapse = Runnable { closePill() }
        private var longPressed = false
        private val longPress = Runnable {
            longPressed = true
            dotWrapper.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            if (isPillOpen) scheduleCollapse() else openPill()
        }
        private val dotKeyX get() = "fx_${pkg}_dot_x"
        private val dotKeyY get() = "fx_${pkg}_dot_y"

        fun start() {
            buildDot()
            io.execute { discover(6) }
        }

        private fun discover(retries: Int) {
            var res: Pair<Int, Rect?>? = null
            for (i in 0 until retries) {
                res = parseTask(pkg)
                if (res != null) break
                try { Thread.sleep(700) } catch (_: Throwable) { }
            }
            val found = res
            ui.post {
                if (found == null) { toast("Floating window ka task nahi mila"); removeSession(pkg); return@post }
                taskId = found.first
                val r = found.second
                bounds = if (r != null && r.width() > 50 && r.height() > 50) Rect(r)
                else Rect((screenW * 0.05f).toInt(), (screenH * 0.08f).toInt(), (screenW * 0.95f).toInt(), (screenH * 0.58f).toInt())
                if (r == null) toast("Window ka size parse nahi hua — andaza lagaya")
                startPolling()
            }
        }

        private fun startPolling() {
            if (polling) return
            polling = true
            ui.postDelayed(object : Runnable {
                override fun run() {
                    if (!polling) return
                    io.execute {
                        val t = parseTask(pkg)
                        ui.post {
                            if (!polling) return@post
                            if (t == null || t.first != taskId) {
                                missing++
                                if (missing >= 3) { removeSession(pkg); return@post }
                            } else {
                                missing = 0
                                val r = t.second
                                if (!hidden && !dragging && r != null && r.width() > 50 && r != bounds) { bounds = Rect(r); layoutHandles() }
                            }
                        }
                    }
                    ui.postDelayed(this, 3000)
                }
            }, 3000)
        }

        // ── dot ──
        private fun dotColor(): Int {
            val c = arrayOf("#AB47BC", "#EC407A", "#26A69A", "#FF7043")
            return Color.parseColor(c[index % c.size])
        }

        private fun buildDot() {
            val m = resources.displayMetrics
            dotCX = prefs.getInt(dotKeyX, m.widthPixels - dp(24)).coerceIn(0, m.widthPixels)
            dotCY = prefs.getInt(dotKeyY, m.heightPixels / 3 + index * dp(64)).coerceIn(0, m.heightPixels)

            dotRoot = LinearLayout(applicationContext)
            dotRoot.orientation = LinearLayout.HORIZONTAL
            dotRoot.gravity = Gravity.CENTER_VERTICAL
            dotWrapper = FrameLayout(applicationContext)
            dotView = View(applicationContext)
            val shape = GradientDrawable()
            shape.shape = GradientDrawable.OVAL
            shape.setColor(dotColor())
            shape.setStroke(maxOf(1, (1.5f * density).toInt()), Color.parseColor("#B3FFFFFF"))
            dotView.background = shape
            val ds = dp(prefs.getInt("dot_size", 16).coerceIn(10, 28))
            dotWrapper.addView(dotView, FrameLayout.LayoutParams(ds, ds, Gravity.CENTER))
            dotView.alpha = maxOf(prefs.getInt("theme_opacity", 75), 25) / 100f
            dotRoot.addView(dotWrapper, LinearLayout.LayoutParams(dp(40), dp(40)))

            pill = LinearLayout(applicationContext)
            pill.orientation = LinearLayout.HORIZONTAL
            pill.gravity = Gravity.CENTER
            pill.setPadding(dp(4), dp(4), dp(4), dp(4))
            val ps = GradientDrawable()
            ps.shape = GradientDrawable.RECTANGLE
            ps.cornerRadius = dp(20).toFloat()
            ps.setColor(Color.parseColor("#F21e222d"))
            pill.background = ps
            fun pb(label: String, a: () -> Unit): TextView = TextView(applicationContext).apply {
                text = label; setTextColor(Color.WHITE); gravity = Gravity.CENTER; textSize = 14f
                layoutParams = LinearLayout.LayoutParams(dp(32), dp(32))
                setOnClickListener { scheduleCollapse(); a() }
                pill.addView(this)
            }
            pb("◀") { back() }
            btnHide = pb("—") { toggleHide() }
            btnMax = pb("⛶") { toggleMax() }
            btnResize = pb("◢") { toggleResizeMode() }
            pb("⚙") { toggleSettings() }
            pb("✕") { closeApp() }

            closeZone = FrameLayout(applicationContext)
            val cross = TextView(applicationContext)
            cross.text = "❌"; cross.textSize = 26f; cross.gravity = Gravity.CENTER
            val bg = GradientDrawable(); bg.shape = GradientDrawable.OVAL; bg.setColor(Color.parseColor("#CCFF3333"))
            closeZone.background = bg
            closeZone.addView(cross, FrameLayout.LayoutParams(dp(65), dp(65), Gravity.CENTER))
            closeParams = WindowManager.LayoutParams(dp(65), dp(65), overlayType(), WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT)
            closeParams.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            closeParams.y = dp(40)

            dotParams = newLp(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT)
            placeDot()
            try { wm.addView(dotRoot, dotParams); dotAdded = true } catch (_: Throwable) { }
            setupDotTouch()
        }

        private fun pillW() = dp(32) * 6 + dp(8)

        private fun placeDot() {
            val half = dp(20)
            dotParams.x = if (isPillOpen && pillOnLeft) dotCX + half - (pillW() + dp(40)) else dotCX - half
            dotParams.y = dotCY - half
            if (dotAdded) try { wm.updateViewLayout(dotRoot, dotParams) } catch (_: Throwable) { }
        }

        private fun scheduleCollapse() { ui.removeCallbacks(collapse); ui.postDelayed(collapse, 4000L) }

        private fun openPill() {
            if (isPillOpen) return
            val sw = resources.displayMetrics.widthPixels
            val pw = pillW()
            val fitsLeft = dotCX - dp(20) - pw >= 0
            val fitsRight = dotCX + dp(20) + pw <= sw
            val preferLeft = dotCX > sw / 2
            pillOnLeft = when {
                preferLeft && fitsLeft -> true
                !preferLeft && fitsRight -> false
                fitsLeft -> true
                fitsRight -> false
                else -> preferLeft
            }
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            if (pillOnLeft) dotRoot.addView(pill, 0, lp) else dotRoot.addView(pill, lp)
            isPillOpen = true
            placeDot()
            scheduleCollapse()
        }

        private fun closePill() {
            ui.removeCallbacks(collapse)
            if (!isPillOpen) return
            try { dotRoot.removeView(pill) } catch (_: Throwable) { }
            isPillOpen = false
            placeDot()
        }

        private fun overCloseZone(x: Float, y: Float): Boolean {
            val m = resources.displayMetrics
            return y > m.heightPixels - dp(140) && x > m.widthPixels / 3 && x < (m.widthPixels * 2) / 3
        }

        private fun setupDotTouch() {
            var sX = 0; var sY = 0; var sTX = 0f; var sTY = 0f
            dotWrapper.setOnTouchListener { _, e ->
                val m = resources.displayMetrics
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> {
                        sX = dotCX; sY = dotCY; sTX = e.rawX; sTY = e.rawY
                        dragging = false; longPressed = false
                        ui.removeCallbacks(longPress)
                        ui.postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val slop = if (longPressed) 30 else 10
                        if (dragging || abs(e.rawX - sTX) > slop || abs(e.rawY - sTY) > slop) {
                            if (!dragging) {
                                dragging = true
                                ui.removeCallbacks(longPress)
                                if (isPillOpen) closePill()
                                if (!closeShown) { try { wm.addView(closeZone, closeParams); closeShown = true } catch (_: Throwable) { } }
                            }
                            dotCX = (sX + (e.rawX - sTX).toInt()).coerceIn(0, m.widthPixels)
                            dotCY = (sY + (e.rawY - sTY).toInt()).coerceIn(0, m.heightPixels)
                            placeDot()
                            val over = overCloseZone(e.rawX, e.rawY)
                            closeZone.scaleX = if (over) 1.3f else 1f
                            closeZone.scaleY = if (over) 1.3f else 1f
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        ui.removeCallbacks(longPress)
                        if (dragging) {
                            hideCloseZone()
                            if (overCloseZone(e.rawX, e.rawY)) closeApp()
                            else prefs.edit().putInt(dotKeyX, dotCX).putInt(dotKeyY, dotCY).apply()
                            dragging = false
                        } else if (!longPressed) {
                            if (isPillOpen) closePill() else toggleHide()
                        }
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        ui.removeCallbacks(longPress)
                        if (dragging) { hideCloseZone(); dragging = false }
                        true
                    }
                    else -> false
                }
            }
        }

        private fun hideCloseZone() {
            if (!closeShown) return
            try { wm.removeView(closeZone) } catch (_: Throwable) { }
            closeShown = false
        }

        // ── actions ──
        private fun sh(cmd: String) { io.execute { try { ShellCore.exec(this@FloatResizeService, cmd) } catch (_: Throwable) { } } }

        private fun applyBounds(r: Rect) {
            if (taskId < 0) return
            sh("am task resize $taskId ${r.left},${r.top},${r.right},${r.bottom}")
        }

        private fun back() { sh("input keyevent 4") }

        private fun toggleHide() {
            if (taskId < 0) return
            if (!hidden) {
                saved = Rect(bounds)
                hidden = true
                setResizeMode(false)
                applyBounds(Rect(screenW + 30, bounds.top, screenW + 30 + bounds.width(), bounds.bottom))
                btnHide?.text = "🪟"
            } else {
                hidden = false
                val b = saved ?: bounds
                bounds = Rect(b)
                applyBounds(b)
                btnHide?.text = "—"
            }
        }

        private fun toggleMax() {
            if (taskId < 0 || hidden) return
            if (!maximized) {
                saved = Rect(bounds)
                maximized = true
                bounds = Rect(0, 0, screenW, screenH)
                setResizeMode(false)
            } else {
                maximized = false
                bounds = Rect(saved ?: bounds)
            }
            applyBounds(bounds)
        }

        private fun toggleResizeMode() { if (taskId >= 0 && !hidden && !maximized) setResizeMode(!resizeMode) }

        private fun setResizeMode(on: Boolean) {
            resizeMode = on
            btnResize?.setTextColor(if (on) Color.parseColor("#FFB300") else Color.WHITE)
            for (h in handles) try { wm.removeView(h.view) } catch (_: Throwable) { }
            handles.clear()
            if (on) { for (m in intArrayOf(1, 2, 4, 8, 3, 6, 9, 12)) addHandle(m); layoutHandles() }
        }

        private var closing = false

        // Safe close: window turant hata do, app ko bacha hua data bhejne ke liye 5 second do, phir band karo.
        private fun closeApp() {
            if (closing) return
            closing = true
            toast("Safe band ho raha hai (5 second)...")
            if (!hidden) toggleHide()
            ui.postDelayed({
                if (sessions[pkg] === this@Session) {   // beech me dobara khola ho to band mat karo
                    sh("am force-stop $pkg")
                    removeSession(pkg)
                }
            }, 5000L)
        }

        private fun toggleSettings() {
            if (settingsPanel != null) { removeSettings(); return }
            val col = LinearLayout(applicationContext)
            col.orientation = LinearLayout.VERTICAL
            col.setPadding(dp(14), dp(10), dp(14), dp(10))
            val bg = GradientDrawable(); bg.cornerRadius = dp(14).toFloat(); bg.setColor(Color.parseColor("#F21e222d"))
            col.background = bg
            fun label(t: String) = TextView(applicationContext).apply { text = t; setTextColor(Color.WHITE); textSize = 12f }
            col.addView(label("Dot size"))
            val sbSize = SeekBar(applicationContext).apply {
                max = 18; progress = prefs.getInt("dot_size", 16).coerceIn(10, 28) - 10
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) {
                        val sz = dp(p + 10)
                        val lp = dotView.layoutParams as FrameLayout.LayoutParams
                        lp.width = sz; lp.height = sz; dotView.layoutParams = lp
                        prefs.edit().putInt("dot_size", p + 10).apply()
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) {}
                })
            }
            col.addView(sbSize)
            col.addView(label("Dot opacity"))
            val sbOp = SeekBar(applicationContext).apply {
                max = 100; progress = prefs.getInt("theme_opacity", 75)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) {
                        dotView.alpha = maxOf(p, 25) / 100f
                        prefs.edit().putInt("theme_opacity", p).apply()
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) {}
                })
            }
            col.addView(sbOp)
            col.addView(TextView(applicationContext).apply {
                text = "Done"; setTextColor(Color.parseColor("#FFB300")); gravity = Gravity.CENTER; setPadding(0, dp(8), 0, 0)
                setOnClickListener { removeSettings() }
            })
            val w = minOf(dp(240), screenW - dp(24))
            val lp = newLp(w, WindowManager.LayoutParams.WRAP_CONTENT)
            lp.x = (dotCX - w / 2).coerceIn(dp(8), maxOf(dp(8), screenW - w - dp(8)))
            lp.y = (dotCY + dp(30)).coerceIn(dp(40), maxOf(dp(40), screenH - dp(220)))
            try { wm.addView(col, lp); settingsPanel = col } catch (_: Throwable) { }
        }

        private fun removeSettings() {
            settingsPanel?.let { try { wm.removeView(it) } catch (_: Throwable) { } }
            settingsPanel = null
        }

        // ── resize handles (mask: 1=left 2=top 4=right 8=bottom) ──
        private var startRect = Rect()
        private var downX = 0f
        private var downY = 0f

        private fun addHandle(mask: Int) {
            val v = View(applicationContext)
            val corner = mask == 3 || mask == 6 || mask == 9 || mask == 12
            v.background = GradientDrawable().apply {
                setColor(if (corner) Color.argb(160, 255, 170, 0) else Color.argb(80, 255, 255, 255))
                cornerRadius = dp(6).toFloat()
            }
            val lp = newLp(dp(10), dp(10))
            v.setOnTouchListener { _, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { dragging = true; startRect = Rect(bounds); downX = e.rawX; downY = e.rawY; true }
                    MotionEvent.ACTION_MOVE -> { drag(mask, e.rawX - downX, e.rawY - downY, false); true }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { drag(mask, e.rawX - downX, e.rawY - downY, true); dragging = false; true }
                    else -> false
                }
            }
            handles.add(ResizeHandle(v, mask, lp))
            try { wm.addView(v, lp) } catch (_: Throwable) { }
        }

        private fun layoutHandles() {
            if (handles.isEmpty()) return
            val t = dp(16); val c = dp(28); val r = bounds
            for (h in handles) {
                val lp = h.lp
                when (h.mask) {
                    1 -> { lp.x = r.left - t / 2; lp.y = r.top + c; lp.width = t; lp.height = maxOf(r.height() - 2 * c, dp(10)) }
                    4 -> { lp.x = r.right - t / 2; lp.y = r.top + c; lp.width = t; lp.height = maxOf(r.height() - 2 * c, dp(10)) }
                    2 -> { lp.x = r.left + c; lp.y = r.top - t / 2; lp.width = maxOf(r.width() - 2 * c, dp(10)); lp.height = t }
                    8 -> { lp.x = r.left + c; lp.y = r.bottom - t / 2; lp.width = maxOf(r.width() - 2 * c, dp(10)); lp.height = t }
                    3 -> { lp.x = r.left - c / 2; lp.y = r.top - c / 2; lp.width = c; lp.height = c }
                    6 -> { lp.x = r.right - c / 2; lp.y = r.top - c / 2; lp.width = c; lp.height = c }
                    9 -> { lp.x = r.left - c / 2; lp.y = r.bottom - c / 2; lp.width = c; lp.height = c }
                    12 -> { lp.x = r.right - c / 2; lp.y = r.bottom - c / 2; lp.width = c; lp.height = c }
                }
                try { wm.updateViewLayout(h.view, lp) } catch (_: Throwable) { }
            }
        }

        private fun drag(mask: Int, dx: Float, dy: Float, last: Boolean) {
            val s = startRect
            var l = s.left; var t = s.top; var r = s.right; var b = s.bottom
            if ((mask and 1) != 0) l = (s.left + dx).toInt().coerceIn(0, s.right - minPx)
            if ((mask and 4) != 0) r = (s.right + dx).toInt().coerceIn(s.left + minPx, screenW)
            if ((mask and 2) != 0) t = (s.top + dy).toInt().coerceIn(0, s.bottom - minPx)
            if ((mask and 8) != 0) b = (s.bottom + dy).toInt().coerceIn(s.top + minPx, screenH)
            bounds = Rect(l, t, r, b)
            layoutHandles()
            if (taskId < 0) return
            if (last) { inFlight.set(true) } else if (!inFlight.compareAndSet(false, true)) return
            val rr = Rect(bounds)
            io.execute {
                try { ShellCore.exec(this@FloatResizeService, "am task resize $taskId ${rr.left},${rr.top},${rr.right},${rr.bottom}") } catch (_: Throwable) { }
                inFlight.set(false)
            }
        }

        fun destroy() {
            polling = false
            ui.removeCallbacks(collapse); ui.removeCallbacks(longPress)
            hideCloseZone()
            removeSettings()
            for (h in handles) try { wm.removeView(h.view) } catch (_: Throwable) { }
            handles.clear()
            if (dotAdded) try { wm.removeView(dotRoot) } catch (_: Throwable) { }
            dotAdded = false
        }
    }

    private fun goForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("float_resize", "Floating dot", NotificationManager.IMPORTANCE_LOW))
        val n: Notification = NotificationCompat.Builder(this, "float_resize")
            .setSmallIcon(R.drawable.ic_notif_lion)
            .setContentTitle("Floating dot chalu")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(7733, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(7733, n)
    }

    companion object {
        fun start(ctx: Context, pkg: String) {
            try {
                androidx.core.content.ContextCompat.startForegroundService(
                    ctx.applicationContext, Intent(ctx.applicationContext, FloatResizeService::class.java).putExtra("pkg", pkg)
                )
            } catch (_: Throwable) { }
        }
    }
}
