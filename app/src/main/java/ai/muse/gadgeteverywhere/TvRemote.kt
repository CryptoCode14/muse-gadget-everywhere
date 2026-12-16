package ai.muse.gadgeteverywhere

import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.StatFs
import android.provider.Settings
import android.view.Display
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/**
 * TV-control surface for the fork. Every method returns a JSONObject with an
 * honest `status`: confirmed (read back), dispatched (sent, unverified),
 * needs_grant (user/ADB grant missing, with instructions), or unsupported
 * (no public API on stock Android TV). Nothing here needs root; privileged
 * paths are reported, never faked.
 */
class TvRemote(private val context: Context) {
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var sleepTimerAtMs: Long = 0
    private var sleepRunnable: Runnable? = null
    @Volatile private var timerAtMs: Long = 0
    private var volumeFade: Runnable? = null

    /** Smooth ramp to [targetRaw], one raw step per 60ms (Phase 9:
     *  abrupt jumps replaced with fades, mute included). Cancels any
     *  fade already running. */
    private fun fadeVolumeTo(targetRaw: Int, thenMute: Boolean = false) {
        // Settings consolidation (Round 2): volume_fade=false = instant.
        if (!AppSettings.read(context).optBoolean("volume_fade", true)) {
            val audio = context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
            audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, targetRaw, 0)
            if (thenMute) audio.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC,
                android.media.AudioManager.ADJUST_MUTE, 0)
            return
        }
        volumeFade?.let { handler.removeCallbacks(it) }
        val step = object : Runnable {
            override fun run() {
                val cur = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                if (cur == targetRaw) {
                    if (thenMute && Build.VERSION.SDK_INT >= 23) {
                        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                            AudioManager.ADJUST_MUTE, 0)
                    }
                    volumeFade = null; return
                }
                val next = if (targetRaw > cur) cur + 1 else cur - 1
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, next,
                    0)
                volumeFade = this
                handler.postDelayed(this, 60)
            }
        }
        volumeFade = step
        handler.post(step)
    }
    private var timerRunnable: Runnable? = null

    private fun result(status: String, vararg pairs: Pair<String, Any?>): JSONObject {
        val out = JSONObject().put("status", status)
        for ((k, v) in pairs) if (v != null) out.put(k, v)
        return out
    }

    // ---- volume -----------------------------------------------------------
    private fun volumeState(): JSONObject {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val cur = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        return JSONObject()
            .put("level", Math.round(cur * 100.0 / max).toInt())
            .put("raw", cur).put("max_raw", max)
            .put("muted", audio.isStreamMute(AudioManager.STREAM_MUSIC))
            .put("stream", "music")
    }

    fun volume(params: JSONObject): JSONObject {
        val beforeRaw = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        val action = params.optString("action", "get")
        when (action) {
            "get" -> return result("confirmed", "volume" to volumeState())
            "up", "down" -> {
                val steps = params.optInt("steps", 1).coerceIn(1, 20)
                val dir = if (action == "up") AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
                repeat(steps) {
                    audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, 0)
                }
            }
            "set" -> {
                if (!params.has("level")) throw IllegalArgumentException("level 0..100 is required")
                val level = params.getInt("level").coerceIn(0, 100)
                val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                val raw = Math.round(level * max / 100.0).toInt().coerceIn(0, max)
                if (params.optBoolean("instant", false)) {
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, raw, 0)
                } else fadeVolumeTo(raw)
            }
            "mute" -> fadeVolumeTo(0, thenMute = true)
            "unmute" -> {
                if (Build.VERSION.SDK_INT >= 23) {
                    audio.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                        AudioManager.ADJUST_UNMUTE, 0)
                }
                val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                fadeVolumeTo((max * 0.3).toInt().coerceAtLeast(1))
            }
            else -> throw IllegalArgumentException("unknown volume action: $action")
        }
        val after = volumeState()
        if (after.optInt("raw", beforeRaw) != beforeRaw) AvatarPip.showVolumeStrip(context, beforeRaw, after.optInt("raw", beforeRaw))
        return result("confirmed", "action" to action, "volume" to after)
    }

    // ---- power ------------------------------------------------------------
    fun power(params: JSONObject): JSONObject {
        return when (val action = params.optString("action", "status")) {
            "status" -> result(
                "confirmed",
                "screen_on" to power.isInteractive,
                "cec_feature" to context.packageManager.hasSystemFeature("android.hardware.hdmi.cec"),
                "note" to "power-on from cold standby cannot be done by an app on the TV itself; " +
                    "wake works from light sleep, CEC/WoL depend on the panel",
            )
            "sleep" -> {
                val svc = MuseAccessibilityService.instance
                    ?: return result(
                        "needs_grant",
                        "grant" to "accessibility",
                        "how" to "Settings > Accessibility > Muse Gadget Everywhere > On",
                    )
                if (Build.VERSION.SDK_INT < 28) {
                    return result("unsupported", "action" to "sleep",
                        "reason" to "lock-screen global action needs API 28+")
                }
                val ok = svc.globalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
                if (ok) result("dispatched", "action" to "sleep", "mechanism" to "accessibility_lock_screen")
                else result("unsupported", "action" to "sleep", "reason" to "lock-screen global action refused")
            }
            "wake" -> {
                @Suppress("DEPRECATION")
                val lock = power.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                    "muse:tv-wake",
                )
                lock.acquire(3000)
                try {
                    context.startActivity(
                        Intent(context, HomeActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    )
                } catch (_: Exception) {
                }
                result(
                    if (power.isInteractive) "confirmed" else "dispatched",
                    "action" to "wake", "screen_on" to power.isInteractive,
                )
            }
            else -> throw IllegalArgumentException("unknown power action: $action")
        }
    }

    fun sleepTimer(params: JSONObject): JSONObject {
        return when (val action = params.optString("action", "status")) {
            "status" -> result(
                "confirmed",
                "armed" to (sleepRunnable != null),
                "fires_in_s" to if (sleepRunnable != null)
                    ((sleepTimerAtMs - System.currentTimeMillis()) / 1000).coerceAtLeast(0) else JSONObject.NULL,
            )
            "cancel" -> {
                sleepRunnable?.let { handler.removeCallbacks(it) }
                sleepRunnable = null
                result("confirmed", "action" to "cancel")
            }
            "set" -> {
                val minutes = params.optInt("minutes", 0)
                require(minutes in 1..720) { "minutes must be 1..720" }
                sleepRunnable?.let { handler.removeCallbacks(it) }
                val runnable = Runnable {
                    sleepRunnable = null
                    try { power(JSONObject().put("action", "sleep")) } catch (_: Exception) {}
                }
                sleepRunnable = runnable
                sleepTimerAtMs = System.currentTimeMillis() + minutes * 60_000L
                handler.postDelayed(runnable, minutes * 60_000L)
                result("confirmed", "action" to "set", "minutes" to minutes,
                    "note" to "sleep needs the accessibility grant at fire time; timer dies if the app is killed")
            }
            else -> throw IllegalArgumentException("unknown sleep_timer action: $action")
        }
    }

    // ---- foreground / verified launch ------------------------------------
    fun usageAccessGranted(): Boolean {
        val ops = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= 29) {
            ops.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), context.packageName,
            )
        } else {
            @Suppress("DEPRECATION")
            ops.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), context.packageName,
            )
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun foreground(): JSONObject {
        // Accessibility window tracking is grant-light and instant; usage
        // stats is the fallback. Report the source honestly.
        MuseAccessibilityService.instance?.foregroundPackage?.let { pkg ->
            return result("confirmed", "package" to pkg, "source" to "accessibility")
        }
        if (!usageAccessGranted()) {
            return result(
                "needs_grant", "grant" to "usage_access",
                "how" to "Settings > Apps > Special app access > Usage access > Muse Gadget Everywhere",
            )
        }
        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val now = System.currentTimeMillis()
        val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, now - 60_000, now)
        val recent = stats?.filter { it.lastTimeUsed > 0 }?.maxByOrNull { it.lastTimeUsed }
            ?: return result("unsupported", "reason" to "no recent usage stats")
        return result(
            "confirmed", "package" to recent.packageName, "source" to "usage_stats",
            "last_used_ms_ago" to (now - recent.lastTimeUsed),
        )
    }

    // ---- keys / text (accessibility) --------------------------------------
    fun key(params: JSONObject): JSONObject {
        val key = params.optString("key")
        val repeat = params.optInt("repeat", 1).coerceIn(1, 30)
        // Volume/media keys have non-accessibility paths.
        when (key) {
            "volume_up" -> return volume(JSONObject().put("action", "up").put("steps", repeat))
            "volume_down" -> return volume(JSONObject().put("action", "down").put("steps", repeat))
            "mute" -> return volume(JSONObject().put("action", "mute"))
            "media_play_pause", "media_play", "media_pause", "media_next", "media_prev", "media_stop" ->
                return mediaSession(JSONObject().put("action", key.removePrefix("media_")))
        }
        val svc = MuseAccessibilityService.instance
            ?: return result(
                "needs_grant", "grant" to "accessibility",
                "how" to "Settings > Accessibility > Muse Gadget Everywhere > On",
            )
        var sent = 0
        repeat(repeat) { if (svc.sendKey(key)) sent++ }
        if (sent == 0) return result("unsupported", "key" to key, "reason" to "global action refused or API too old")
        return result("dispatched", "key" to key, "sent" to sent, "mechanism" to "accessibility")
    }

    fun text(params: JSONObject): JSONObject {
        val svc = MuseAccessibilityService.instance
            ?: return result(
                "needs_grant", "grant" to "accessibility",
                "how" to "Settings > Accessibility > Muse Gadget Everywhere > On",
            )
        val text = params.optString("text")
        require(text.isNotEmpty() && text.length <= 2000) { "text must be 1..2000 chars" }
        val ok = svc.setFocusedText(text, params.optBoolean("submit", false))
        return if (ok) result("dispatched", "chars" to text.length)
        else result("unsupported", "reason" to "no editable focused field found")
    }

    fun screenshot(params: JSONObject): JSONObject {
        val svc = MuseAccessibilityService.instance
            ?: return result(
                "needs_grant", "grant" to "accessibility",
                "how" to "Settings > Accessibility > Muse Gadget Everywhere > On",
            )
        if (Build.VERSION.SDK_INT < 30) return result("unsupported", "reason" to "takeScreenshot needs API 30+")
        val shot = svc.captureScreenshot() // base64 jpeg or null, blocks briefly
            ?: return result("unsupported", "reason" to "screenshot failed (DRM/protected content renders black or refuses)")
        return result(
            "confirmed", "format" to "jpeg_base64", "image" to shot,
            "note" to "DRM video (Netflix etc.) may be black in screenshots",
        )
    }

    // ---- bluetooth ----------------------------------------------------------
    private fun adapter(): BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private fun btPermission(): Boolean =
        Build.VERSION.SDK_INT < 31 ||
            context.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED

    // Guarded by btPermission() check in bluetooth(); lint cannot see it.
    @android.annotation.SuppressLint("MissingPermission")
    fun bluetooth(params: JSONObject): JSONObject {
        val adapter = adapter() ?: return result("unsupported", "reason" to "no Bluetooth adapter")
        if (!btPermission()) {
            return result("needs_grant", "grant" to "bluetooth_connect",
                "how" to "grant Nearby devices permission to the app")
        }
        return when (val action = params.optString("action", "list")) {
            "adapter" -> result("confirmed", "enabled" to adapter.isEnabled, "state" to adapter.state)
            "list" -> {
                val devices = JSONArray()
                val connected = connectedAddresses()
                for (device in adapter.bondedDevices ?: emptySet()) {
                    devices.put(
                        JSONObject()
                            .put("name", safeName(device))
                            .put("address", device.address)
                            .put("bonded", device.bondState == BluetoothDevice.BOND_BONDED)
                            .put("connected", connected.contains(device.address)),
                    )
                }
                result("confirmed", "adapter_enabled" to adapter.isEnabled, "devices" to devices)
            }
            "connect", "disconnect" -> {
                val address = params.optString("address")
                require(address.matches(Regex("(?i)[0-9a-f]{2}(:[0-9a-f]{2}){5}"))) { "address must be a MAC" }
                val device = adapter.getRemoteDevice(address.uppercase())
                val ok = profileConnect(device, connect = action == "connect")
                if (ok) result("dispatched", "action" to action, "address" to address,
                    "note" to "A2DP connect is a hidden API on stock Android; verify with tv.bluetooth list")
                else result(
                    "unsupported", "action" to action, "address" to address,
                    "reason" to "profile connect refused by Android (hidden API); pair/connect in TV Settings > Remotes & accessories",
                )
            }
            "settings" -> {
                context.startActivity(
                    Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
                result("dispatched", "action" to "settings")
            }
            else -> throw IllegalArgumentException("unknown bluetooth action: $action")
        }
    }

    // Guarded by btPermission() check in bluetooth(); lint cannot see it.
    @android.annotation.SuppressLint("MissingPermission")
    private fun safeName(device: BluetoothDevice): String =
        try { device.name ?: device.address } catch (_: SecurityException) { device.address }

    // Guarded by btPermission() check in bluetooth(); lint cannot see it.
    @android.annotation.SuppressLint("MissingPermission")
    private fun connectedAddresses(): Set<String> {
        val out = mutableSetOf<String>()
        try {
            val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
            for (profile in listOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET)) {
                for (device in manager.getConnectedDevices(profile)) out.add(device.address)
            }
        } catch (_: Exception) {
        }
        return out
    }

    /** Best-effort hidden-API profile connect. Returns false when Android refuses. */
    // Guarded by btPermission() check in bluetooth(); lint cannot see it.
    @android.annotation.SuppressLint("MissingPermission")
    private fun profileConnect(device: BluetoothDevice, connect: Boolean): Boolean {
        val adapter = adapter() ?: return false
        var done = false
        for (profile in listOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET)) {
            val latch = java.util.concurrent.CountDownLatch(1)
            var ok = false
            val listener = object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(p: Int, proxy: BluetoothProfile) {
                    try {
                        val method = proxy.javaClass.getMethod(
                            if (connect) "connect" else "disconnect", BluetoothDevice::class.java,
                        )
                        ok = method.invoke(proxy, device) as? Boolean ?: false
                    } catch (_: Exception) {
                        ok = false
                    } finally {
                        try { adapter.closeProfileProxy(p, proxy) } catch (_: Exception) {}
                        latch.countDown()
                    }
                }
                override fun onServiceDisconnected(p: Int) { latch.countDown() }
            }
            try {
                if (adapter.getProfileProxy(context, listener, profile)) {
                    latch.await(3, java.util.concurrent.TimeUnit.SECONDS)
                    if (ok) done = true
                }
            } catch (_: Exception) {
            }
            if (done) break
        }
        return done
    }

    // ---- settings allowlist -------------------------------------------------
    private val systemKeys = mapOf(
        "brightness" to Settings.System.SCREEN_BRIGHTNESS,
        "brightness_mode" to Settings.System.SCREEN_BRIGHTNESS_MODE,
        "screen_timeout_ms" to Settings.System.SCREEN_OFF_TIMEOUT,
    )
    private val secureReadKeys = mapOf(
        "screensaver_enabled" to "screensaver_enabled",
        "screensaver_timeout_ms" to "screensaver_activate_on_sleep",
        "display_color_mode" to "display_color_mode",
        "night_display_activated" to "night_display_activated",
        "night_display_auto_mode" to "night_display_auto_mode",
    )

    fun settings(params: JSONObject): JSONObject {
        val action = params.optString("action", "get")
        val key = params.optString("key")
        if (action == "grants") {
            return result(
                "confirmed",
                "write_settings" to Settings.System.canWrite(context),
                "write_secure_settings" to (
                    context.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") ==
                        PackageManager.PERMISSION_GRANTED
                    ),
                "usage_access" to usageAccessGranted(),
                "accessibility" to (MuseAccessibilityService.instance != null),
                "overlay" to Settings.canDrawOverlays(context),
                "notification_listener" to MuseNotificationListener.isEnabled(context),
                "how_write_settings" to "Settings > Apps > Special app access > Modify system settings",
                "how_write_secure" to "adb shell pm grant ai.muse.gadgeteverywhere android.permission.WRITE_SECURE_SETTINGS",
            )
        }
        if (key in secureReadKeys) {
            if (action != "get") {
                return result("unsupported", "key" to key,
                    "reason" to "secure settings are read-only here; write needs ADB-granted WRITE_SECURE_SETTINGS")
            }
            val value = try {
                Settings.Secure.getInt(context.contentResolver, secureReadKeys[key])
            } catch (_: Exception) { null }
            return if (value != null) result("confirmed", "key" to key, "value" to value)
            else result("unsupported", "key" to key, "reason" to "not set on this device")
        }
        val systemKey = systemKeys[key]
            ?: throw IllegalArgumentException(
                "key not allowlisted: $key (allowed: ${systemKeys.keys + secureReadKeys.keys})",
            )
        return when (action) {
            "get" -> {
                val value = try {
                    Settings.System.getInt(context.contentResolver, systemKey)
                } catch (_: Exception) { null }
                if (value != null) result("confirmed", "key" to key, "value" to value)
                else result("unsupported", "key" to key, "reason" to "not set on this device")
            }
            "set" -> {
                if (!Settings.System.canWrite(context)) {
                    return result("needs_grant", "grant" to "write_settings",
                        "how" to "Settings > Apps > Special app access > Modify system settings > Muse Gadget Everywhere")
                }
                require(params.has("value")) { "value is required for settings set" }
                val value = params.optInt("value", -1)
                val range = when (key) {
                    "brightness" -> 1..255
                    "brightness_mode" -> 0..1
                    "screen_timeout_ms" -> 5_000..86_400_000
                    else -> 0..Int.MAX_VALUE
                }
                require(value in range) { "value for $key must be in $range" }
                if (key == "brightness") {
                    // Manual mode first, or auto-brightness overrides the value.
                    Settings.System.putInt(
                        context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE,
                        Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
                    )
                }
                val ok = Settings.System.putInt(context.contentResolver, systemKey, value)
                val readback = try {
                    Settings.System.getInt(context.contentResolver, systemKey)
                } catch (_: Exception) { null }
                if (ok && readback == value) result("confirmed", "key" to key, "value" to value)
                else result("dispatched", "key" to key, "value" to value, "readback" to readback)
            }
            else -> throw IllegalArgumentException("unknown settings action: $action")
        }
    }

    // ---- media session (other apps) ----------------------------------------
    fun mediaSession(params: JSONObject): JSONObject {
        val action = params.optString("action", "status")
        val manager = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
        val sessions = try {
            manager.getActiveSessions(
                android.content.ComponentName(context, MuseNotificationListener::class.java),
            )
        } catch (_: SecurityException) {
            return result("needs_grant", "grant" to "notification_listener",
                "how" to "Settings > Apps > Special app access > Notification access > Muse Gadget Everywhere")
        }
        val controller = sessions.firstOrNull { it.packageName != context.packageName }
            ?: sessions.firstOrNull()
            ?: return result("unsupported", "reason" to "no active media session (nothing playing)")
        val transport = controller.transportControls
        when (action) {
            "status" -> Unit
            "play" -> transport.play()
            "pause" -> transport.pause()
            "play_pause" -> {
                val state = controller.playbackState?.state
                if (state == PlaybackState.STATE_PLAYING) transport.pause() else transport.play()
            }
            "next" -> transport.skipToNext()
            "prev", "previous" -> transport.skipToPrevious()
            "stop" -> transport.stop()
            "seek" -> transport.seekTo(params.optLong("position_ms", 0).coerceAtLeast(0))
            else -> throw IllegalArgumentException("unknown media_session action: $action")
        }
        val state = controller.playbackState
        val meta = controller.metadata
        return result(
            if (action == "status") "confirmed" else "dispatched",
            "action" to action,
            "package" to controller.packageName,
            "state" to stateName(state?.state),
            "position_ms" to (state?.position ?: 0),
            "title" to meta?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE),
            "artist" to meta?.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST),
        )
    }

    private fun stateName(state: Int?): String = when (state) {
        PlaybackState.STATE_PLAYING -> "playing"
        PlaybackState.STATE_PAUSED -> "paused"
        PlaybackState.STATE_BUFFERING -> "buffering"
        PlaybackState.STATE_STOPPED -> "stopped"
        PlaybackState.STATE_NONE, null -> "none"
        else -> "other_$state"
    }

    // ---- misc extras ---------------------------------------------------------
    fun appClose(params: JSONObject): JSONObject {
        val pkg = params.optString("package")
        require(pkg.matches(Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+"))) { "package required" }
        require(pkg != context.packageName) { "refusing to close ourselves" }
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        am.killBackgroundProcesses(pkg)
        return result("dispatched", "package" to pkg,
            "note" to "killBackgroundProcesses only; foreground apps survive until you go Home first")
    }

    fun search(params: JSONObject): JSONObject {
        val query = params.optString("query")
        require(query.isNotBlank() && query.length <= 500) { "query required" }
        val intents = listOf(
            Intent(Intent.ACTION_WEB_SEARCH).putExtra(android.app.SearchManager.QUERY, query),
            Intent("android.intent.action.GLOBAL_SEARCH").putExtra(android.app.SearchManager.QUERY, query),
            Intent(Intent.ACTION_VIEW, android.net.Uri.parse(
                "https://www.youtube.com/results?search_query=" + android.net.Uri.encode(query))),
        )
        for (intent in intents) {
            try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                return result("dispatched", "query" to query, "via" to intent.action)
            } catch (_: Exception) {
            }
        }
        return result("unsupported", "reason" to "no search handler on this TV")
    }

    fun inputs(params: JSONObject = JSONObject()): JSONObject {
        if (params.optString("action") == "switch") return switchInput(params)
        val list = JSONArray()
        try {
            val manager = context.getSystemService(Context.TV_INPUT_SERVICE)
                as? android.media.tv.TvInputManager
            for (info in manager?.tvInputList ?: emptyList()) {
                list.put(JSONObject()
                    .put("id", info.id)
                    .put("type", info.type)
                    .put("label", info.loadLabel(context)?.toString()))
            }
        } catch (_: Exception) {
        }
        return result(
            if (list.length() > 0) "confirmed" else "unsupported",
            "inputs" to list,
            "note" to "action=switch with input_id or label (e.g. HDMI1) attempts the tv:// passthrough intent",
        )
    }

    /** HDMI switch: no public API; best public path is ACTION_VIEW on
     *  the TvContract passthrough URI for the input. Some TCL builds
     *  honor it, some ignore it — dispatched, never claimed confirmed. */
    fun switchInput(params: JSONObject): JSONObject {
        val manager = context.getSystemService(Context.TV_INPUT_SERVICE)
            as? android.media.tv.TvInputManager
        val wanted = params.optString("input_id").ifEmpty { params.optString("label") }
        val info = manager?.tvInputList?.firstOrNull {
            it.id == wanted ||
                it.loadLabel(context)?.toString()?.contains(wanted, true) == true ||
                (wanted.contains("HDMI", true) && it.type ==
                    android.media.tv.TvInputInfo.TYPE_HDMI &&
                    it.loadLabel(context)?.toString()?.contains(
                        wanted.filter { c -> c.isDigit() }) == true)
        } ?: return result("unsupported", "reason" to "input not found: $wanted",
            "inputs" to inputs().optJSONArray("inputs"))
        val uri = android.media.tv.TvContract.buildChannelUriForPassthroughInput(info.id)
        return try {
            context.startActivity(Intent(Intent.ACTION_VIEW, uri)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            result("dispatched", "input_id" to info.id,
                "label" to info.loadLabel(context)?.toString(),
                "note" to "passthrough intent sent; TCL may ignore it — check the screen")
        } catch (e: Exception) {
            result("unsupported", "input_id" to info.id,
                "reason" to "no handler for passthrough intent: ${e.javaClass.simpleName}")
        }
    }

    fun record(params: JSONObject): JSONObject {
        return when (val action = params.optString("action", "status")) {
            "status" -> result("confirmed", "recording" to RecordActivity.recording,
                "last_file" to RecordActivity.lastFile,
                "note" to "DRM/HDMI content records black")
            "start" -> {
                RecordActivity.start(context)
                result("dispatched",
                    "note" to "consent prompt opened on TV; recording starts after Allow. DRM/HDMI black.")
            }
            "stop" -> {
                val file = RecordActivity.lastFile
                RecordActivity.stop()
                result("confirmed", "recording" to false, "file" to file)
            }
            else -> throw IllegalArgumentException("unknown record action: $action")
        }
    }

    fun displayInfo(): JSONObject {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager
        @Suppress("DEPRECATION")
        val display: Display = wm.defaultDisplay
        val metrics = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        display.getRealMetrics(metrics)
        val mode = display.mode
        return result(
            "confirmed",
            "width_px" to metrics.widthPixels, "height_px" to metrics.heightPixels,
            "density_dpi" to metrics.densityDpi,
            "refresh_hz" to mode.refreshRate.toDouble(),
            "hdr_types" to JSONArray(display.hdrCapabilities?.supportedHdrTypes?.toList() ?: emptyList<Int>()),
        )
    }

    fun audioRoute(params: JSONObject): JSONObject {
        val action = params.optString("action", "get")
        val outputs = JSONArray()
        for (device in audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            outputs.put(JSONObject()
                .put("id", device.id).put("type", device.type)
                .put("name", device.productName?.toString()))
        }
        if (action == "get") {
            return result("confirmed", "outputs" to outputs,
                "bluetooth_a2dp_on" to @Suppress("DEPRECATION") audio.isBluetoothA2dpOn)
        }
        if (action == "set") {
            if (Build.VERSION.SDK_INT < 31) {
                return result("unsupported", "reason" to "setCommunicationDevice needs API 31+")
            }
            val id = params.optInt("device_id", -1)
            val target = audio.availableCommunicationDevices.firstOrNull { it.id == id }
                ?: return result("unsupported", "reason" to "device_id not an available communication device",
                    "outputs" to outputs)
            val ok = audio.setCommunicationDevice(target)
            return result(if (ok) "confirmed" else "unsupported", "device_id" to id)
        }
        throw IllegalArgumentException("unknown audio_route action: $action")
    }

    /** Wake phrase config. The phrase is data, never hardcoded: "Hey Muse"
     *  maps to the SDK detector; any other phrase needs a trained model in
     *  filesDir/wake/model.pte (docs/WAKE-PHRASE.md). Enabling here only
     *  records the opt-in; the detector service shows a visible indicator. */
    fun wake(params: JSONObject): JSONObject {
        val config = AppSettings.read(context)
        if (params.optString("action", "get") == "set") {
            params.optString("phrase").trim().takeIf { it.isNotEmpty() }?.let {
                require(it.length in 3..60) { "phrase must be 3..60 chars" }
                config.put("wake_phrase", it)
            }
            params.optString("sensitivity").trim().lowercase().takeIf { it.isNotEmpty() }?.let {
                config.put("wake_sensitivity", when (it) {
                    "low" -> WakeDetector.SENSITIVITY_LOW
                    "high" -> WakeDetector.SENSITIVITY_HIGH
                    "default" -> WakeDetector.SENSITIVITY_DEFAULT
                    else -> throw IllegalArgumentException("sensitivity must be low, default or high")
                })
            }
            if (params.has("enabled")) {
                val on = params.optBoolean("enabled")
                config.put("wake_enabled", on)
                if (on) WakeService.start(context) else WakeService.stop(context)
            }
            AppSettings.write(context, config)
        }
        val phrase = config.optString("wake_phrase", "Hey Muse")
        val modelFile = java.io.File(context.filesDir, "wake/model.pte")
        val custom = !phrase.equals("Hey Muse", ignoreCase = true)
        val sensitivity = config.optInt("wake_sensitivity", WakeDetector.SENSITIVITY_DEFAULT)
        val detector = when {
            WakeState.listening -> WakeState.detector
            custom && !modelFile.isFile -> "needs_model"
            !WakeDetector.available -> "vad_trigger"
            custom -> "custom_model"
            else -> "sdk_hey_muse"
        }
        return result(
            if (detector == "needs_model") "needs_grant" else "confirmed",
            "phrase" to phrase,
            "enabled" to config.optBoolean("wake_enabled", false),
            "listening" to WakeState.listening,
            "detector" to detector,
            "detector_note" to when (detector) {
                "sdk_hey_muse" -> "true SDK Hey Muse detector (ExecuTorch ESP-NN, embedded model)"
                "custom_model" -> "true SDK detector with custom phrase model from the model slot"
                "vad_trigger" -> "native wake library unavailable on this build/ABI; " +
                    "sustained-speech VAD fallback"
                else -> "train a model for this phrase (docs/WAKE-PHRASE.md) and place it in the model slot"
            },
            "sensitivity" to WakeDetector.sensitivityName(sensitivity),
            "cutoff" to WakeDetector.cutoff(sensitivity),
            "native_available" to WakeDetector.available,
            "last_trigger_ms" to WakeState.lastTriggerMs.takeIf { it > 0 },
            "last_score" to WakeState.lastScore.toDouble(),
            "peak_score" to WakeState.peakScore.toDouble(),
            "triggers" to WakeState.triggers,
            "mic_source" to WakeState.micSource,
            "mic_rms" to WakeState.micRms,
            "last_error" to WakeState.lastError,
            "model_slot" to "files/wake/model.pte",
            "note" to "always-listening runs only with the on-TV opt-in; corner avatar is the indicator",
            "session" to AssistantSession.status(),
        )
    }

    fun health(): JSONObject {
        val stat = StatFs(context.filesDir.absolutePath)
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork
        val caps = network?.let { cm.getNetworkCapabilities(it) }
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        @Suppress("DEPRECATION")
        val wifiInfo = wifi?.connectionInfo
        return result(
            "confirmed",
            "storage_free_mb" to stat.availableBytes / (1024 * 1024),
            "storage_total_mb" to stat.totalBytes / (1024 * 1024),
            "network" to when {
                caps == null -> "none"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
                else -> "other"
            },
            "wifi_rssi_dbm" to wifiInfo?.rssi,
            "wifi_link_mbps" to wifiInfo?.linkSpeed,
            "screen_on" to power.isInteractive,
            "audio_inputs" to CallAudio.inputDevices(context),
            "ble_peripheral" to (
                (context.getSystemService(Context.BLUETOOTH_SERVICE)
                    as? android.bluetooth.BluetoothManager)?.adapter
                    ?.bluetoothLeAdvertiser != null
                ),
            "grants" to settings(JSONObject().put("action", "grants")),
            "app_version" to Ui.appVersion(context),
            "session" to AssistantSession.status(),
            "android_release" to Build.VERSION.RELEASE,
            "device_model" to Build.MODEL,
        )
    }

    fun wol(params: JSONObject): JSONObject {
        val mac = params.optString("mac")
        require(mac.matches(Regex("(?i)[0-9a-f]{2}([:-][0-9a-f]{2}){5}"))) { "mac required" }
        val bytes = mac.split(":", "-").map { it.toInt(16).toByte() }
        val packet = ByteArray(102) { i -> if (i < 6) 0xFF.toByte() else bytes[(i - 6) % 6] }
        val broadcast = params.optString("broadcast", "255.255.255.255")
        Thread {
            try {
                DatagramSocket().use { socket ->
                    socket.broadcast = true
                    socket.send(DatagramPacket(packet, packet.size, InetAddress.getByName(broadcast), 9))
                }
            } catch (_: Exception) {
            }
        }.start()
        return result("dispatched", "mac" to mac, "broadcast" to broadcast)
    }

    fun timer(params: JSONObject, onFire: (String) -> Unit): JSONObject {
        return when (val action = params.optString("action", "status")) {
            "status" -> result("confirmed", "armed" to (timerRunnable != null),
                "fires_in_s" to if (timerRunnable != null)
                    ((timerAtMs - System.currentTimeMillis()) / 1000).coerceAtLeast(0) else JSONObject.NULL)
            "cancel" -> {
                timerRunnable?.let { handler.removeCallbacks(it) }
                timerRunnable = null
                result("confirmed", "action" to "cancel")
            }
            "set" -> {
                val minutes = params.optInt("minutes", 0)
                require(minutes in 1..1440) { "minutes must be 1..1440" }
                val label = params.optString("label", "Timer done").take(200)
                timerRunnable?.let { handler.removeCallbacks(it) }
                val runnable = Runnable { timerRunnable = null; onFire(label) }
                timerRunnable = runnable
                timerAtMs = System.currentTimeMillis() + minutes * 60_000L
                handler.postDelayed(runnable, minutes * 60_000L)
                result("confirmed", "action" to "set", "minutes" to minutes, "label" to label)
            }
            else -> throw IllegalArgumentException("unknown timer action: $action")
        }
    }

    fun notifications(params: JSONObject): JSONObject {
        if (!MuseNotificationListener.isEnabled(context)) {
            return result("needs_grant", "grant" to "notification_listener",
                "how" to "Settings > Apps > Special app access > Notification access > Muse Gadget Everywhere")
        }
        val limit = params.optInt("limit", 10).coerceIn(1, 30)
        return result("confirmed", "notifications" to MuseNotificationListener.recent(limit))
    }

    fun nativeLibraryDir(): String = context.applicationInfo.nativeLibraryDir ?: ""
}
