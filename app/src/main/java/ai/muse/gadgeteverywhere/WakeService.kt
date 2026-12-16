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
import android.graphics.PixelFormat
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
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
    private var indicator: TextView? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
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
        showIndicator()
        if (!running) {
            running = true
            Thread({ listenLoop() }, "muse-wake").apply { isDaemon = true; start() }
        }
        return START_STICKY
    }

    private fun showIndicator() {
        if (indicator != null || !Settings.canDrawOverlays(this)) return
        val view = TextView(this).apply {
            text = "● Muse listening"
            textSize = 15f
            setTextColor(getColor(R.color.accent))
            setBackgroundResource(R.drawable.card_solid)
            setPadding(dp(18), dp(10), dp(18), dp(10))
        }
        val type = if (Build.VERSION.SDK_INT >= 26)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.END; x = dp(20); y = dp(16) }
        try {
            (getSystemService(WINDOW_SERVICE) as WindowManager).addView(view, params)
            indicator = view
        } catch (_: Exception) {}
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
        rec.startRecording()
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
        var loudFrames = 0
        var cooldownUntil = 0L
        while (running) {
            val read = rec.read(buffer, 0, buffer.size)
            if (read <= 0) { Thread.sleep(20); continue }
            run { var sum = 0.0
                for (i in 0 until read) sum += buffer[i].toDouble() * buffer[i]
                WakeState.micRms = sqrt(sum / read).toInt() }
            val now = System.currentTimeMillis()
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
                AvatarPip.show(this)
                CallActivity.start(this, autoStart = true)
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
        indicator?.let {
            try { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(it) }
            catch (_: Exception) {}
        }
        indicator = null
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "ai.muse.gadgeteverywhere.WAKE_STOP"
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
