package com.example.simplebrowser.shell

import android.content.Context
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.Settings
import androidx.core.location.LocationManagerCompat

/**
 * Anti-theft madad: location band ho ya net/airplane mode ON ho to app khud usse ON kar leti hai
 * (mini-Shizuku server ke zariye). Blocking hai, background thread se hi bulao.
 */
object TheftBoost {
    private const val P = "shell_prefs"
    private const val K = "theft_boost"

    fun enabled(ctx: Context): Boolean =
        ctx.applicationContext.getSharedPreferences(P, Context.MODE_PRIVATE).getBoolean(K, true)

    fun setEnabled(ctx: Context, on: Boolean) {
        ctx.applicationContext.getSharedPreferences(P, Context.MODE_PRIVATE).edit().putBoolean(K, on).apply()
    }

    fun locationOn(ctx: Context): Boolean = try {
        LocationManagerCompat.isLocationEnabled(ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
    } catch (_: Throwable) { true }

    fun netOn(ctx: Context): Boolean = try {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val nc = cm.getNetworkCapabilities(cm.activeNetwork)
        nc != null && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    } catch (_: Throwable) { false }

    private fun airplane(ctx: Context): Boolean = try {
        Settings.Global.getInt(ctx.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
    } catch (_: Throwable) { false }

    /** true = kuch badalna pada. */
    fun needed(ctx: Context): Boolean = enabled(ctx) && (!locationOn(ctx) || !netOn(ctx) || airplane(ctx))

    /** Location / airplane / data ON karne ki koshish. Result text return karta hai. */
    fun ensure(ctx: Context): String {
        val app = ctx.applicationContext
        if (!enabled(app)) return "boost OFF"
        val log = StringBuilder()
        val needLoc = !locationOn(app)
        val needNet = !netOn(app) || airplane(app)
        if (!needLoc && !needNet) return "sab theek"

        // Server mara hua ho (restart) to adb se wapas jagane ki koshish (wireless debugging ON ho tab)
        if (!ShellCore.serverAlive(app)) {
            try {
                if (ShellCore.isConnected(app) || ShellCore.connect(app).contains("✅")) {
                    log.append(ShellCore.startServer(app)).append("; ")
                }
            } catch (_: Throwable) { }
        }
        val srv = ShellCore.serverAlive(app)

        if (needLoc) {
            if (srv) log.append("loc:").append(ShellCore.exec(app, "cmd location set-location-enabled true")).append("; ")
            if (!locationOn(app)) {
                // Server na ho to WRITE_SECURE_SETTINGS (pm grant se mili ho) ka tareeka
                try {
                    Settings.Secure.putInt(app.contentResolver, Settings.Secure.LOCATION_MODE, 3)
                    log.append("loc(secure) ")
                } catch (_: Throwable) { }
            }
        }
        if (needNet && srv) {
            if (airplane(app)) log.append("air:").append(ShellCore.exec(app, "cmd connectivity airplane-mode disable")).append("; ")
            if (!netOn(app)) log.append("data:").append(ShellCore.exec(app, "svc data enable")).append("; ")
        }
        try { Thread.sleep(2500) } catch (_: Throwable) { }
        val res = "location=${if (locationOn(app)) "ON" else "OFF"} net=${if (netOn(app)) "ON" else "OFF"} server=${if (srv) "haan" else "nahi"}"
        return (log.toString() + res).trim()
    }
}
