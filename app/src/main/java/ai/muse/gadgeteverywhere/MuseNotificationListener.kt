package ai.muse.gadgeteverywhere

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject

/**
 * Optional, user-enabled notification listener. Two jobs: (1) its grant is
 * what lets MediaSessionManager list other apps' sessions for tv.media_session,
 * (2) it keeps the last few notifications in memory for tv.notifications.
 * Nothing is persisted or sent anywhere by itself.
 */
class MuseNotificationListener : NotificationListenerService() {

    companion object {
        private val recent = ArrayDeque<JSONObject>()

        fun isEnabled(context: Context): Boolean {
            val enabled = Settings.Secure.getString(
                context.contentResolver, "enabled_notification_listeners",
            ) ?: return false
            val mine = ComponentName(context, MuseNotificationListener::class.java)
            return enabled.split(":").any {
                ComponentName.unflattenFromString(it) == mine
            }
        }

        fun recent(limit: Int): JSONArray {
            val out = JSONArray()
            synchronized(recent) {
                for (item in recent.take(limit)) out.put(JSONObject(item.toString()))
            }
            return out
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        val extras = sbn.notification?.extras ?: return
        val item = JSONObject()
            .put("package", sbn.packageName)
            .put("title", extras.getCharSequence("android.title")?.toString()?.take(200))
            .put("text", extras.getCharSequence("android.text")?.toString()?.take(500))
            .put("posted_ms", sbn.postTime)
        synchronized(recent) {
            recent.addFirst(item)
            while (recent.size > 30) recent.removeLast()
        }
    }
}
