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
 * Honest detector status: the SDK Hey Muse native detector
 * (libmuse_wakeword.so, ExecuTorch ESP-NN) is not bundled for Android
 * yet, and a custom phrase needs its trained model. Until that lands
 * this uses a speech-energy VAD trigger: sustained speech above
 * threshold starts a call. That means nearby speech/TV dialogue can
 * trigger it — the indicator + opt-in + easy stop are the guardrails,
 * and tv.wake status reports detector=vad_trigger, never faked as
 * true wake-word recognition.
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
            textSize = 12f
            setTextColor(getColor(R.color.accent))
            setBackgroundResource(R.drawable.card)
            setPadding(dp(12), dp(6), dp(12), dp(6))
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
        val rec = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                maxOf(min, rate))
        } catch (_: Exception) { null } ?: return
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); return }
        rec.startRecording()
        val buffer = ShortArray(rate / 10) // 100 ms
        var loudFrames = 0
        var cooldownUntil = 0L
        while (running) {
            val read = rec.read(buffer, 0, buffer.size)
            if (read <= 0) { Thread.sleep(50); continue }
            var sum = 0.0
            for (i in 0 until read) sum += buffer[i].toDouble() * buffer[i]
            val rms = sqrt(sum / read)
            val now = System.currentTimeMillis()
            if (rms > 2500 && now > cooldownUntil) {
                loudFrames++
                if (loudFrames >= 4) { // ~400ms sustained speech
                    loudFrames = 0
                    cooldownUntil = now + 30_000
                    // Hand the mic to the call: stop listening first.
                    running = false
                    try { rec.stop() } catch (_: Exception) {}
                    rec.release()
                    AvatarPip.show(this)
                    CallActivity.start(this, autoStart = true)
                    stopSelf()
                    return
                }
            } else loudFrames = 0
        }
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
        fun stop(context: Context) {
            context.startService(
                Intent(context, WakeService::class.java).setAction(ACTION_STOP))
        }
    }
}
