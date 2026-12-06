package com.example.simplebrowser.launcher

import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.example.simplebrowser.shell.ShellCore

/**
 * Third-party launcher lagte hi Xiaomi/HyperOS gesture navigation band karke 3 buttons wapas la deta hai.
 * Yahan `force_fsg_nav_bar=1` (Xiaomi full-screen gestures) aur AOSP gestural overlay dobara lagaya jata hai.
 * Pehle WRITE_SECURE_SETTINGS se seedha, na ho to mini-Shizuku server se. Best-effort.
 */
object GestureFix {
    const val KEY = "force_fsg_nav_bar"

    fun currentValue(ctx: Context): Int =
        try { Settings.Global.getInt(ctx.contentResolver, KEY, -1) } catch (_: Throwable) { -1 }

    private fun canWriteSecure(ctx: Context) =
        ContextCompat.checkSelfPermission(ctx, "android.permission.WRITE_SECURE_SETTINGS") == PackageManager.PERMISSION_GRANTED

    /** Background me chalta hai; natija callback me (main thread nahi). */
    fun apply(ctx: Context, done: ((String) -> Unit)? = null) {
        val app = ctx.applicationContext
        Thread {
            var msg = ""
            try {
                if (canWriteSecure(app)) {
                    Settings.Global.putInt(app.contentResolver, KEY, 1)
                    msg = "direct"
                }
            } catch (e: Throwable) { msg = "direct fail: ${e.javaClass.simpleName}" }
            try {
                if (ShellCore.serverAlive(app)) {
                    val a = ShellCore.exec(app, "settings put global $KEY 1")
                    val b = ShellCore.exec(app, "cmd overlay enable com.android.internal.systemui.navbar.gestural")
                    msg += " server:${a.take(40)}|${b.take(40)}"
                } else if (msg.isEmpty() || msg.startsWith("direct fail")) {
                    msg += " (shell server band — Shell screen se connect karo)"
                }
            } catch (e: Throwable) { msg += " err:${e.javaClass.simpleName}" }
            done?.invoke(msg.trim() + " · ab value=" + currentValue(app))
        }.start()
    }
}
