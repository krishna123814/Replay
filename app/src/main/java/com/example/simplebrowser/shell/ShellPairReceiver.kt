package com.example.simplebrowser.shell

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput

/** Notification ke andar likha pairing code yahan aata hai. */
class ShellPairReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val code = RemoteInput.getResultsFromIntent(intent)
            ?.getCharSequence(ShellCore.KEY_CODE)?.toString()?.trim().orEmpty()
        if (code.isEmpty()) return
        val app = context.applicationContext
        val pr = goAsync()
        Thread {
            try {
                val r = ShellCore.pair(app, code)
                ShellCore.notifyResult(app, r)
            } finally {
                pr.finish()
            }
        }.start()
    }
}
