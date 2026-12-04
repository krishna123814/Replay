package com.example.simplebrowser.shell

import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * Keep-alive: har ~15 min server check karta hai. Mara hua mile (restart / kill) to Wireless debugging
 * se connect karke dobara start kar deta hai (agar debugging ON aur Wi-Fi juda ho).
 */
class ShellKeepWorker(ctx: Context, p: WorkerParameters) : Worker(ctx, p) {
    override fun doWork(): Result {
        val app = applicationContext
        try {
            if (!TheftBoost.enabled(app)) return Result.success()
            if (!ShellCore.serverAlive(app)) {
                val ok = ShellCore.isConnected(app) || ShellCore.connect(app).contains("✅")
                if (ok) ShellCore.startServer(app)
            }
        } catch (_: Throwable) { }
        return Result.success()
    }

    companion object {
        fun schedule(ctx: Context) {
            try {
                val wm = WorkManager.getInstance(ctx.applicationContext)
                wm.enqueueUniquePeriodicWork(
                    "shell_keep", ExistingPeriodicWorkPolicy.KEEP,
                    PeriodicWorkRequestBuilder<ShellKeepWorker>(15, TimeUnit.MINUTES).build()
                )
            } catch (_: Throwable) { }
        }

        /** Abhi ek baar turant check. */
        fun runNow(ctx: Context) {
            try {
                WorkManager.getInstance(ctx.applicationContext).enqueueUniqueWork(
                    "shell_keep_now", ExistingWorkPolicy.REPLACE,
                    OneTimeWorkRequestBuilder<ShellKeepWorker>().build()
                )
            } catch (_: Throwable) { }
        }
    }
}
