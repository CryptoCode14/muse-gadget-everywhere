package ai.muse.gadgeteverywhere

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.TextureView
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import ai.muse.gadgeteverywhere.Ui.dp
import java.util.concurrent.LinkedBlockingQueue

/**
 * Realtime voice/video call screen. Visible mic indicator the whole call,
 * avatar H.264 (when the video path is active) decoded with MediaCodec to a
 * TextureView, End button always reachable with the remote.
 */
class CallActivity : Activity(), TextureView.SurfaceTextureListener {

    private lateinit var status: TextView
    private lateinit var texture: TextureView
    private lateinit var levelBar: android.widget.ProgressBar
    private lateinit var muteButton: android.widget.Button
    private val handler = Handler(Looper.getMainLooper())
    private var codec: MediaCodec? = null
    private var codecThread: Thread? = null
    @Volatile private var codecRunning = false
    private val unitQueue = LinkedBlockingQueue<ByteArray>(120)

    companion object {
        @Volatile var current: CallActivity? = null
            private set

        fun start(context: Context, autoStart: Boolean = false, video: Boolean = true) {
            context.startActivity(
                Intent(context, CallActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra("auto_start", autoStart)
                    .putExtra("video", video),
            )
        }

        /** Called from Python (video_output.write_unit) via DeviceBridge. */
        fun pushVideoUnit(unit: ByteArray) {
            current?.unitQueue?.offer(unit)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = this
        val root = LinearLayout(this).apply { Ui.run { noClip() };
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.bg))
            setPadding(dp(48), dp(32), dp(48), dp(32))
        }
        root.addView(Ui.twoToneTitle(this, getString(R.string.call_title), "", 34f))
        status = Ui.bodyText(this, 20f).apply {
            text = getString(R.string.call_idle)
            accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        root.addView(status)
        val avatarBox = android.widget.FrameLayout(this).apply { Ui.run { noClip() };
            setBackgroundResource(R.drawable.card)
            val avatarDp = minOf(420, (resources.configuration.screenHeightDp * 0.42).toInt())
            layoutParams = LinearLayout.LayoutParams(dp(avatarDp), dp(avatarDp)).apply {
                gravity = android.view.Gravity.CENTER_HORIZONTAL
                topMargin = dp(16)
            }
        }
        avatarBox.addView(Ui.bodyText(this, 18f).apply {
            text = getString(R.string.call_avatar_waiting)
            setTextColor(getColor(R.color.ink_dim))
            gravity = android.view.Gravity.CENTER
            layoutParams = android.widget.FrameLayout.LayoutParams(-1, -1)
        })
        texture = TextureView(this).apply {
            layoutParams = android.widget.FrameLayout.LayoutParams(-1, -1)
            surfaceTextureListener = this@CallActivity
        }
        avatarBox.addView(texture)
        root.addView(avatarBox)
        levelBar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.accent))
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.line))
            layoutParams = LinearLayout.LayoutParams(dp(360), dp(10)).apply {
                gravity = android.view.Gravity.CENTER_HORIZONTAL
                topMargin = dp(14)
            }
        }
        root.addView(levelBar)
        root.addView(Ui.bodyText(this, 14f).apply {
            text = getString(R.string.call_captions_unavailable)
            setTextColor(getColor(R.color.ink_dim))
            gravity = android.view.Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(8), 0, dp(8))
        })
        val start = Ui.primaryButton(this, getString(R.string.call_start)).apply {
            setOnClickListener { beginCall() }
        }
        muteButton = Ui.secondaryButton(this, getString(R.string.call_mute)).apply {
            setOnClickListener {
                CallAudio.muted = !CallAudio.muted
                text = getString(if (CallAudio.muted) R.string.call_unmute else R.string.call_mute)
                status.text = getString(if (CallAudio.muted) R.string.call_muted else R.string.call_listening)
            }
        }
        val end = Ui.secondaryButton(this, getString(R.string.call_end)).apply {
            setOnClickListener {
                LocalClient.execute(this@CallActivity, "voice.call",
                    JSONObject().put("action", "stop")) { show(it) }
            }
        }
        root.addView(Ui.actions(this, start, muteButton, end))
        start.requestFocus()
        setContentView(root)
        // Mic permission is requested on Start, not on open.
        if (intent.getBooleanExtra("auto_start", false)) beginCall()
        pollStatus()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra("auto_start", false)) beginCall()
    }

    private fun beginCall() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 41)
            status.text = getString(R.string.call_needs_mic)
            return
        }
        status.text = getString(R.string.call_connecting)
        LocalClient.execute(
            this, "voice.call",
            JSONObject().put("action", "start")
                .put("video", intent.getBooleanExtra("video", true)),
        ) { show(it) }
    }

    private fun show(result: JSONObject) {
        val payload = result.optJSONObject("payload")
        status.text = when {
            !result.optBoolean("ok") -> getString(R.string.call_error, result.optString("error"))
            payload != null -> friendlyState(payload.optString("state"), payload.optString("detail"))
            else -> getString(R.string.call_idle)
        }
    }

    private fun pollStatus() {
        handler.postDelayed({
            if (isDestroyed) return@postDelayed
            LocalClient.execute(this, "voice.call", JSONObject().put("action", "status")) { result ->
                val payload = result.optJSONObject("payload")
                if (payload != null && !CallAudio.muted) {
                    status.text = friendlyState(payload.optString("state"), payload.optString("detail"))
                    levelBar.progress = (payload.optInt("level_rms") * 100 / 6000).coerceIn(0, 100)
                }
            }
            pollStatus()
        }, 2000)
    }

    private fun friendlyState(state: String, detail: String): String = when (state) {
        "active", "connected", "in_call" -> getString(R.string.call_listening)
        "connecting", "starting" -> getString(R.string.call_connecting)
        "idle", "stopped", "" -> getString(R.string.call_idle)
        "error", "failed" -> getString(R.string.call_error, detail)
        else -> "● $state" + if (detail.isNotEmpty()) " · $detail" else ""
    }

    // ---- avatar H.264 -------------------------------------------------------
    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        startCodec(surface)
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {}

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        stopCodec()
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}

    private fun startCodec(surfaceTexture: SurfaceTexture) {
        stopCodec()
        try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 720, 720)
            val created = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            created.configure(format, android.view.Surface(surfaceTexture), null, 0)
            created.start()
            codec = created
            codecRunning = true
            val thread = Thread({ codecLoop(created) }, "muse-avatar")
            thread.isDaemon = true
            codecThread = thread
            thread.start()
        } catch (_: Exception) {
            codec = null // audio-only call still works
        }
    }

    private fun codecLoop(codec: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        var pts = 0L
        while (codecRunning && this.codec === codec) {
            try {
                val unit = unitQueue.poll(100, java.util.concurrent.TimeUnit.MILLISECONDS)
                if (unit != null) {
                    val index = codec.dequeueInputBuffer(10_000)
                    if (index >= 0) {
                        val buffer = codec.getInputBuffer(index)
                        if (buffer != null && unit.size <= buffer.capacity()) {
                            buffer.clear()
                            buffer.put(unit)
                            pts += 40_000 // ~25 fps
                            codec.queueInputBuffer(index, 0, unit.size, pts, 0)
                        } else {
                            codec.queueInputBuffer(index, 0, 0, pts, 0)
                        }
                    }
                }
                var outIndex = codec.dequeueOutputBuffer(info, 10_000)
                while (outIndex >= 0) {
                    codec.releaseOutputBuffer(outIndex, true)
                    outIndex = codec.dequeueOutputBuffer(info, 0)
                }
            } catch (_: Exception) {
                break
            }
        }
    }

    private fun stopCodec() {
        codecRunning = false
        codecThread = null
        try { codec?.stop() } catch (_: Exception) {}
        try { codec?.release() } catch (_: Exception) {}
        codec = null
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        LocalClient.execute(this, "voice.call", JSONObject().put("action", "stop")) { }
        super.onBackPressed()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (current === this) current = null
        stopCodec()
        super.onDestroy()
    }
}
