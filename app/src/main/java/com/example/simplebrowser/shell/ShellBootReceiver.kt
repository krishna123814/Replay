package com.example.simplebrowser.shell

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Phone restart / app update ke baad keep-alive dobara lagao aur server jagane ki koshish karo. */
class ShellBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        ShellKeepWorker.schedule(context)
        ShellKeepWorker.runNow(context)
    }
}
