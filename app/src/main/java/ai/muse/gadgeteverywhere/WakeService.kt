package ai.muse.gadgeteverywhere

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import ai.muse.gadgeteverywhere.Ui.dp
import kotlin.math.sqrt

/**
 * "Hey Muse anywhere" wake listener (Phase 10). Opt-in foreground
 * service, visible indicator overlay the whole time it listens,
 * works while other apps are foreground; on trigger it opens the
 * call screen (avatar PiP if overlay granted).
 *
 * Detector: the true SDK Hey Muse runner (ExecuTorch ESP-NN int8
 * model + TFLite Micro microfrontend, Apache-2.0) compiled unmodified
 * into libmusewake.so — see WakeDetector. A custom phrase uses the
 * trained model in filesDir/wake/model.pte. Only if the native library
 * or model is unavailable does this fall back to the speech-energy VAD
 * trigger (sustained speech starts a call; nearby speech/TV dialogue
 * can trigger it), and tv.wake then reports detector=vad_trigger,
 * never faked as true wake-word recognition. Live state: WakeState.
 */
@android.annotation.SuppressLint("MissingPermission", "ForegroundServiceType")
class WakeService : Service() {
    @Volatile private var running = false
    @Volatile private var reloadRequested = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        if (intent?.action == ACTION_RELOAD) { reloadRequested = true
            return START_STICKY }
        // Never fight a live call for the mic (system restart race).
        if (AssistantSession.mode != SessionLogic.Mode.IDLE) {
            stopSelf(); return START_NOT_STICKY }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED) { stopSelf(); return START_NOT_STICKY }
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(
                "wake", "Wake listening", NotificationManager.IMPORTANCE_LOW)
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(channel)
        }
        @Suppress("DEPRECATION")
        val notification = (if (Build.VERSION.SDK_INT >= 26)
            Notification.Builder(this, "wake") else Notification.Builder(this))
            .setContentTitle("Muse is listening for the wake phrase")
            .setContentText("Tap the TV app to stop. Mic is on while this shows.")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(77, notification,
                if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                else 0)
        } else startForeground(77, notification)
        // No listening dot/text overlay (Phase 18): the corner
        // avatar appearing IS the indicator.
        if (!running) {
            running = true
            Thread({ listenLoop() }, "muse-wake").apply { isDaemon = true; start() }
        }
        return START_STICKY
    }

    private fun listenLoop() {
        val rate = 16000
        val min = AudioRecord.getMinBufferSize(
            rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        // Mic source chain: VOICE_COMMUNICATION is the proven built-in
        // mic path on the TCL panel (call audio works); VOICE_RECOGNITION
        // can bind the silent remote mic. Try proven first, fall back.
        var rec: AudioRecord? = null
        for ((source, name) in listOf(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION to "voice_communication",
            MediaRecorder.AudioSource.MIC to "mic",
            MediaRecorder.AudioSource.VOICE_RECOGNITION to "voice_recognition")) {
            val candidate = try {
                AudioRecord(source, rate, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, maxOf(min, rate))
            } catch (_: Exception) { null }
            if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                rec = candidate; WakeState.micSource = name; break
            }
            candidate?.release()
        }
        if (rec == null) {
            WakeState.lastError = "no mic source initialized"
            WakeState.listening = false; return
        }
        try { rec.startRecording() } catch (e: Exception) {
            WakeState.lastError = "mic start failed: $e"
            WakeState.listening = false; rec.release(); return }
        // True detector first: embedded Hey Muse model, or the custom
        // phrase model slot. VAD only if native/model unavailable.
        val config = AppSettings.read(this)
        val phrase = config.optString("wake_phrase", "Hey Muse")
        val sensitivity = config.optInt(
            "wake_sensitivity", WakeDetector.SENSITIVITY_DEFAULT)
        val modelFile = java.io.File(filesDir, "wake/model.pte")
        val custom = !phrase.equals("Hey Muse", ignoreCase = true)
        val detectorReady = WakeDetector.create(
            sensitivity, if (custom && modelFile.isFile) modelFile.absolutePath else null)
        WakeState.listening = true
        WakeState.startedMs = System.currentTimeMillis()
        WakeState.sensitivity = sensitivity
        WakeState.detector = when {
            detectorReady && custom -> "custom_model"
            detectorReady -> "sdk_hey_muse"
            else -> "vad_trigger"
        }
        val buffer = ShortArray(320) // 20 ms, the runner's native chunk
        var activeSensitivity = sensitivity
        var loudFrames = 0
        var cooldownUntil = 0L
        while (running) {
            val read = rec.read(buffer, 0, buffer.size)
            if (read <= 0) { Thread.sleep(20); continue }
            run { var sum = 0.0
                for (i in 0 until read) sum += buffer[i].toDouble() * buffer[i]
                WakeState.micRms = sqrt(sum / read).toInt() }
            val now = System.currentTimeMillis()
            if (reloadRequested) { // sensitivity/phrase changed in place
                reloadRequested = false
                val cfg = AppSettings.read(this)
                val s = cfg.optInt("wake_sensitivity",
                    WakeDetector.SENSITIVITY_DEFAULT)
                if (s != activeSensitivity) { activeSensitivity = s
                    WakeDetector.create(s,
                        if (custom && modelFile.isFile)
                            modelFile.absolutePath else null)
                    WakeState.sensitivity = s }
            }
            val woke = if (detectorReady) {
                WakeDetector.feed(buffer, read).also {
                    WakeState.lastScore = WakeDetector.lastScore()
                    WakeState.peakScore = WakeDetector.peakScore()
                }
            } else {
                var sum = 0.0
                for (i in 0 until read) sum += buffer[i].toDouble() * buffer[i]
                if (sqrt(sum / read) > 2500 && now > cooldownUntil) {
                    ++loudFrames >= 20 // ~400 ms sustained speech
                } else {
                    loudFrames = 0
                    false
                }
            }
            if (woke && now > cooldownUntil) {
                cooldownUntil = now + 30_000
                WakeState.onTrigger(WakeDetector.lastScore())
                // Hand the mic to the call: stop listening first.
                running = false
                WakeState.listening = false
                WakeState.detector = "off"
                WakeDetector.destroy()
                try { rec.stop() } catch (_: Exception) {}
                rec.release()
                // Corner modal session: avatar fades in top-left,
                // acts, fades out. No activity, show never pauses.
                AssistantSession.startFromWake(this)
                stopSelf()
                return
            }
        }
        WakeState.listening = false
        WakeState.detector = "off"
        WakeDetector.destroy()
        try { rec.stop() } catch (_: Exception) {}
        rec.release()
    }

    override fun onDestroy() {
        running = false
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "ai.muse.gadgeteverywhere.WAKE_STOP"
        const val ACTION_RELOAD = "ai.muse.gadgeteverywhere.WAKE_RELOAD"
        fun reload(context: Context) {
            try { context.startService(Intent(context, WakeService::class.java)
                .setAction(ACTION_RELOAD)) } catch (_: Exception) {}
        }
        fun start(context: Context) {
            val intent = Intent(context, WakeService::class.java)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent)
            else context.startService(intent)
        }
        /** Start if the user opted in (boot, service start, call end). */
        fun startIfEnabled(context: Context) {
            try {
                if (AppSettings.read(context).optBoolean("wake_enabled", false) &&
                    !WakeState.listening) start(context)
            } catch (_: Exception) {}
        }
        fun stop(context: Context) {
            context.startService(
                Intent(context, WakeService::class.java).setAction(ACTION_STOP))
        }
    }
}
