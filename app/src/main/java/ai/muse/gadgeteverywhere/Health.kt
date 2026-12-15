package ai.muse.gadgeteverywhere

import android.content.Context
import org.json.JSONObject
import java.io.File

/** Round 3 hardening: one-screen health score + crash record +
 *  non-secret settings backup. Pure scoring is unit-tested. */
object Health {
    fun score(connected: Boolean, paired: Boolean, overlay: Boolean,
              accessibility: Boolean, usage: Boolean, mic: Boolean,
              freeStoragePct: Int, lastCrashRecent: Boolean): Int {
        var s = 0
        if (connected) s += 30
        if (paired) s += 20
        if (overlay) s += 10
        if (accessibility) s += 10
        if (usage) s += 10
        if (mic) s += 10
        s += when { freeStoragePct >= 20 -> 10; freeStoragePct >= 10 -> 6; freeStoragePct >= 5 -> 3; else -> 0 }
        if (lastCrashRecent) s -= 15
        return s.coerceIn(0, 100)
    }
    fun label(score: Int): String = when {
        score >= 90 -> "Excellent"; score >= 70 -> "Good"
        score >= 45 -> "Needs setup"; else -> "Needs attention"
    }
    private val SECRET_KEYS = setOf("ha_token", "mqtt_password", "developer", "sdk_token", "token")
    /** Pure secret filter (unit-tested without android org.json). */
    fun filterSecrets(keys: Collection<String>): List<String> =
        keys.filter { it !in SECRET_KEYS }
    fun backupJson(config: JSONObject): JSONObject {
        val out = JSONObject()
        val keys = mutableListOf<String>()
        config.keys().forEach { keys.add(it) }
        filterSecrets(keys).forEach { k -> out.put(k, config.get(k)) }
        return out
    }
    fun writeBackup(context: Context): File {
        val file = File(context.filesDir, "settings-backup.json")
        file.writeText(backupJson(AppSettings.read(context)).toString(2))
        return file
    }
    fun restoreBackup(context: Context): Boolean {
        val file = File(context.filesDir, "settings-backup.json")
        if (!file.exists()) return false
        val restored = backupJson(JSONObject(file.readText()))
        val current = AppSettings.read(context)
        restored.keys().forEach { k -> current.put(k, restored.get(k)) }
        AppSettings.write(context, current)
        return true
    }
    fun recordCrash(context: Context, errorClass: String) {
        try {
            context.getSharedPreferences("health", Context.MODE_PRIVATE).edit()
                .putString("last_crash_class", errorClass)
                .putLong("last_crash_ms", System.currentTimeMillis()).apply()
        } catch (_: Exception) {}
    }
    fun lastCrash(context: Context): Pair<String, Long> {
        val p = context.getSharedPreferences("health", Context.MODE_PRIVATE)
        return (p.getString("last_crash_class", "") ?: "") to p.getLong("last_crash_ms", 0L)
    }
}
