package com.example.simplebrowser.phonelink

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.example.simplebrowser.antitheft.TheftSender
import com.example.simplebrowser.files.Dav
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * PC ki "offline file update hui / nahi hui" khabar: POST <server>/api/offline_alert -> Telegram.
 * Pehle phone me file banti hai; net na ho to WorkManager net aate hi bhejta hai.
 */
object OfflineAlert {
    private fun dir(c: Context) = File(c.applicationContext.filesDir, "offalert").apply { mkdirs() }

    fun add(c: Context, text: String) {
        File(dir(c), "${System.currentTimeMillis()}_${System.nanoTime()}.txt").writeText(text.take(4000))
        val req = OneTimeWorkRequestBuilder<OfflineAlertWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(c.applicationContext)
            .enqueueUniqueWork("offline_alert", ExistingWorkPolicy.APPEND_OR_REPLACE, req)
    }

    /** True = sab bhej diya. */
    fun send(c: Context): Boolean = synchronized(this) {
        val files = dir(c).listFiles()?.sortedBy { it.name } ?: return true
        if (files.isEmpty()) return true
        val root = TheftSender.origin(c) ?: return false   // server login nahi
        for (f in files) {
            val ok = try {
                val req = Request.Builder().url(root + "api/offline_alert")
                    .header("X-Caption", URLEncoder.encode(f.readText(), "UTF-8").replace("+", "%20"))
                    .post(ByteArray(0).toRequestBody(null)).build()
                Dav.client.newCall(req).execute().use { it.code == 200 }
            } catch (_: Exception) {
                false
            }
            if (!ok) return false
            f.delete()
        }
        true
    }
}

class OfflineAlertWorker(ctx: Context, p: WorkerParameters) : Worker(ctx, p) {
    override fun doWork(): Result =
        if (OfflineAlert.send(applicationContext)) Result.success() else Result.retry()
}
