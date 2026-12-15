package com.example.simplebrowser.phonelink

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** Phone ki notifications PC ke liye queue me daalta hai (sirf link chalu ho tab). */
class LinkNotifListener : NotificationListenerService() {

    private val last = HashMap<String, String>()

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val s = sbn ?: return
        try {
            if (!PhoneLink.running || !PhoneLink.flag(this, PhoneLink.KEY_NOTIF)) return
            if (s.packageName == packageName) return
            val n = s.notification
            if (n.flags and (Notification.FLAG_ONGOING_EVENT or Notification.FLAG_GROUP_SUMMARY) != 0) return
            val title = n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
            val text = (n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
                ?: n.extras.getCharSequence(Notification.EXTRA_TEXT))?.toString() ?: ""
            if (title.isBlank() && text.isBlank()) return
            val sig = "$title\n$text"
            if (last[s.key] == sig) return
            if (last.size > 200) last.clear()
            last[s.key] = sig
            val app = try {
                packageManager.getApplicationLabel(packageManager.getApplicationInfo(s.packageName, 0)).toString()
            } catch (e: Exception) {
                s.packageName
            }
            PhoneLink.addNote(app, title.take(200), text.take(1000))
        } catch (_: Exception) { }
    }
}
