package ai.muse.gadgeteverywhere

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.TextureView
import android.view.WindowManager
import android.widget.FrameLayout
import ai.muse.gadgeteverywhere.Ui.dp
import java.util.concurrent.LinkedBlockingQueue

/**
 * Avatar H.264 renderer shared by the full call screen and the corner
 * PiP overlay, so toggling corner mode never drops the call or the
 * decoder queue. Source is portrait (448x768 class): every surface is
 * sized to the decoded format's aspect ratio — fit-center, never
 * stretched (Phase 8 field bug: squatted avatar in a square box).
 */
object AvatarRenderer {
    private val unitQueue = LinkedBlockingQueue<ByteArray>(120)
    private var codec: MediaCodec? = null
    @Volatile private var running = false
    /** Decoded source size; portrait default until format arrives. */
    @Volatile var sourceWidth = 448; private set
    @Volatile var sourceHeight = 768; private set
    var onFormat: ((Int, Int) -> Unit)? = null
    /** Last decoded frame time; PiP never shows a hollow empty circle. */
    @Volatile var lastFrameMs: Long = 0; private set
    val hasLiveFrame: Boolean
        get() = System.currentTimeMillis() - lastFrameMs < 3000

    fun push(unit: ByteArray) { unitQueue.offer(unit) }

    /** End-of-call teardown: drop queued units + decoder so no frozen
     *  last frame survives (Phase 9 field bug). */
    @Synchronized
    fun clear() { unitQueue.clear(); detach() }

    @Synchronized
    fun attach(surfaceTexture: SurfaceTexture) {
        detach()
        try {
            val format = MediaFormat.createVideoFormat(
                MediaFormat.MIMETYPE_VIDEO_AVC, sourceWidth, sourceHeight)
            val created = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            created.configure(format, android.view.Surface(surfaceTexture), null, 0)
            created.start()
            codec = created; running = true
            Thread({ loop(created) }, "muse-avatar").apply { isDaemon = true; start() }
        } catch (_: Exception) { codec = null }
    }

    @Synchronized
    fun detach() {
        running = false
        try { codec?.stop() } catch (_: Exception) {}
        try { codec?.release() } catch (_: Exception) {}
        codec = null
    }

    private fun loop(codec: MediaCodec) {
        val info = MediaCodec.BufferInfo(); var pts = 0L
        while (running && this.codec === codec) {
            try {
                val unit = unitQueue.poll(100, java.util.concurrent.TimeUnit.MILLISECONDS)
                if (unit != null) {
                    val index = codec.dequeueInputBuffer(10_000)
                    if (index >= 0) {
                        val buffer = codec.getInputBuffer(index)
                        if (buffer != null && unit.size <= buffer.capacity()) {
                            buffer.clear(); buffer.put(unit); pts += 40_000
                            codec.queueInputBuffer(index, 0, unit.size, pts, 0)
                        } else codec.queueInputBuffer(index, 0, 0, pts, 0)
                    }
                }
                var out = codec.dequeueOutputBuffer(info, 10_000)
                while (out >= 0) {
                    // A/V sync: audio lags through its jitter queue, so
                    // hold the mouth back by the measured difference.
                    val delay = AvSync.compensationMs()
                    if (delay > 0) Thread.sleep(delay.coerceAtMost(120))
                    lastFrameMs = System.currentTimeMillis()
                    codec.releaseOutputBuffer(out, true)
                    out = codec.dequeueOutputBuffer(info, 0)
                }
                if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = codec.outputFormat
                    val w = f.getInteger(MediaFormat.KEY_WIDTH)
                    val h = f.getInteger(MediaFormat.KEY_HEIGHT)
                    if (w > 0 && h > 0) {
                        sourceWidth = w; sourceHeight = h
                        onFormat?.invoke(w, h)
                    }
                }
            } catch (_: Exception) { break }
        }
    }
}

/** Corner PiP: small portrait avatar overlay (bottom-end), visible over
 *  other apps during a call. Needs the overlay grant (already in
 *  onboarding). Tap returns to the full call screen. */
object AvatarPip {
    private var view: FrameLayout? = null
    val isShowing: Boolean get() = view != null

    fun show(context: Context): Boolean {
        if (view != null) return true
        // Never a hollow empty circle over other apps/controls: only
        // appear once real avatar frames are flowing.
        if (!AvatarRenderer.hasLiveFrame) return false
        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(context)) return false
        val app = context.applicationContext
        val wm = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val config = AppSettings.read(app)
        val sizeDp = config.optInt("avatar_corner_size_dp", 168).coerceIn(96, 260)
        val heightDp = sizeDp // circular PiP, portrait center-crop (AvatarCrop)
        val widthDp = sizeDp
        val texture = TextureView(app)
        texture.layoutParams = FrameLayout.LayoutParams(-1, -1)
        texture.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(s: SurfaceTexture, w: Int, h: Int) {
                    AvatarRenderer.attach(s)
                    texture.post { AvatarCrop.apply(texture, AvatarRenderer.sourceWidth,
                        AvatarRenderer.sourceHeight) }
                }
                override fun onSurfaceTextureSizeChanged(s: SurfaceTexture, w: Int, h: Int) {}
                override fun onSurfaceTextureDestroyed(s: SurfaceTexture): Boolean {
                    AvatarRenderer.detach(); return true
                }
                override fun onSurfaceTextureUpdated(s: SurfaceTexture) {}
            }
        val box = FrameLayout(app).apply {
            background = Ui.ringDrawable(app, R.color.accent)
            Ui.run { circularClip() }
            elevation = app.dp(8).toFloat()
            addView(texture)
            setOnClickListener { CallActivity.start(app) }
        }
        val type = if (Build.VERSION.SDK_INT >= 26)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
        val params = WindowManager.LayoutParams(
            app.dp(widthDp), app.dp(heightDp), type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            val corner = AppSettings.read(app).optString("avatar_corner", "bottom_right")
            gravity = when (corner) {
                "top_left" -> Gravity.TOP or Gravity.START
                "top_right" -> Gravity.TOP or Gravity.END
                "bottom_left" -> Gravity.BOTTOM or Gravity.START
                else -> Gravity.BOTTOM or Gravity.END
            }
            // Overscan-safe margin; never over in-app controls (overlay
            // is non-focusable, dpad stays with the app underneath).
            x = app.dp(28); y = app.dp(28)
        }
        return try {
            box.alpha = 0f
            wm.addView(box, params); view = box
            box.animate().alpha(1f).setDuration(300).start()
            true
        } catch (_: Exception) { false }
    }

    fun hide(context: Context) {
        val box = view ?: return
        view = null
        AvatarRenderer.detach()
        try {
            (context.applicationContext.getSystemService(Context.WINDOW_SERVICE)
                as WindowManager).removeView(box)
        } catch (_: Exception) {}
    }
}
