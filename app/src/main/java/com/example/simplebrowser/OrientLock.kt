package com.example.simplebrowser

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import android.webkit.JavascriptInterface
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap

/**
 * Poori Lion app ko landscape me karna (chart.html ka landscape icon -> window.LionRot.setLandscape(true)).
 *
 * Do cheezein ek saath hoti hain:
 *  1) Floating mode: ek invisible, touch-na-lene wala overlay (screenOrientation = SENSOR_LANDSCAPE). Overlay window ka
 *     orientation poori screen par lagta hai, isliye floating windows bhi landscape me aa jaati hain.
 *  2) Normal activities: Application ke lifecycle callback se har resume par requestedOrientation = SENSOR_LANDSCAPE.
 * Setting yaad rehti hai (SharedPreferences). Band karne par sab pehle jaisa (UNSPECIFIED).
 *
 * Note: overlay wala tarika "Display over other apps" permission maangta hai (floating ke liye pehle se di hui hoti hai).
 */
object OrientLock {

    const val NAME = "LionRot"
    private const val PREF = "lion_orient"
    private const val KEY = "landscape"

    private val main = Handler(Looper.getMainLooper())
    private var overlay: View? = null
    private var fg: WeakReference<Activity>? = null
    private val forced: MutableSet<Activity> = Collections.newSetFromMap(WeakHashMap<Activity, Boolean>())
    private var inited = false

    fun isLandscape(ctx: Context): Boolean =
        ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE).getBoolean(KEY, false)

    /** Application.onCreate me ek baar. */
    fun init(app: Application) {
        if (inited) return
        inited = true
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) {
                fg = WeakReference(a)
                try {
                    if (isLandscape(a)) {
                        a.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                        forced.add(a)
                    } else if (forced.remove(a)) {
                        a.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                    }
                } catch (_: Throwable) { }
            }
            override fun onActivityCreated(a: Activity, b: Bundle?) { }
            override fun onActivityStarted(a: Activity) { }
            override fun onActivityPaused(a: Activity) { }
            override fun onActivityStopped(a: Activity) { }
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) { }
            override fun onActivityDestroyed(a: Activity) { forced.remove(a) }
        })
        // process restart ke baad bhi (setting ON ho to) overlay wapas lagao
        try { if (isLandscape(app)) main.post { showOverlay(app, true) } } catch (_: Throwable) { }
    }

    /** Landscape ON/OFF — kisi bhi thread se. */
    fun set(ctx: Context, on: Boolean) {
        val app = ctx.applicationContext
        app.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
        main.post {
            showOverlay(app, on)
            try {
                val a = fg?.get()
                if (a != null && !a.isFinishing) {
                    if (on) {
                        a.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                        forced.add(a)
                    } else {
                        a.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                        forced.remove(a)
                    }
                }
            } catch (_: Throwable) { }
        }
    }

    /** Floating service start hone par: setting ON ho to overlay (dobara) lagao. */
    fun restore(ctx: Context) {
        val app = ctx.applicationContext
        if (isLandscape(app)) main.post { showOverlay(app, true) }
    }

    private fun showOverlay(app: Context, on: Boolean) {
        val wm = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        try { overlay?.let { wm.removeView(it) } } catch (_: Throwable) { }
        overlay = null
        if (!on) return
        if (!Settings.canDrawOverlays(app)) return
        try {
            val v = View(app)
            v.setBackgroundColor(Color.TRANSPARENT)
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else
                @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            )
            lp.screenOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            wm.addView(v, lp)
            overlay = v
        } catch (_: Throwable) { }
    }

    /** JS side: window.LionRot.setLandscape(true/false), window.LionRot.isLandscape() */
    class Bridge(private val ctx: Context) {
        @JavascriptInterface
        fun setLandscape(on: Boolean) { set(ctx, on) }

        @JavascriptInterface
        fun isLandscape(): Boolean = OrientLock.isLandscape(ctx)
    }
}
