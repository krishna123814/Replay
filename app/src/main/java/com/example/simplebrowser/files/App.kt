package com.example.simplebrowser.files

import android.app.Application
import android.util.Log
import java.io.File

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // Crash ka poora error file me save karo; agli baar Lion kholne par screen par dikhega
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                File(filesDir, "last_crash.txt").writeText(
                    "Thread: ${t.name}\n" + Log.getStackTraceString(e)
                )
            } catch (_: Throwable) { }
            prev?.uncaughtException(t, e)
        }
        try { com.example.simplebrowser.OrientLock.init(this) } catch (_: Throwable) { }   // landscape icon (chart.html) ka setting + lifecycle
        Session.load(this)
        Thumbs.init(this)
        VolumeWatcher.start(this)
        com.example.simplebrowser.ServerSync.startAuto(this)
        try { com.example.simplebrowser.deploy.AutoDeploy.scheduleWatchdogIfOn(this) } catch (_: Throwable) { }
        try { com.example.simplebrowser.antitheft.TheftEngine.scheduleIfOn(this) } catch (_: Throwable) { }
    }
}
