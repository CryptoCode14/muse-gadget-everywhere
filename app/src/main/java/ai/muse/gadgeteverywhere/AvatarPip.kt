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
    // Phase 16 lag fix. Field bug tv.12: loop fed ONE unit/iteration,
    // slept up to 120ms PER OUTPUT FRAME (A/V sync), queue 120 deep,
    // offer() silently dropped arbitrary P-frames -> 30s slow-motion
    // mouth + macroblock distortion. New policy: bounded timestamped
    // queue, drain-feed codec as fast as it accepts, render only the
    // newest decoded frame (older outputs released unrendered — safe,
    // already decoded), input drops only to the next keyframe (never
    // arbitrary P-frames), no per-frame sleep ever.
    private data class FrameUnit(val bytes: ByteArray, val atMs: Long, val key: Boolean)
    private val unitQueue = java.util.concurrent.ArrayBlockingQueue<FrameUnit>(45)
    private var codec: MediaCodec? = null
    @Volatile private var attachedSurface: SurfaceTexture? = null
    @Volatile private var running = false
    @Volatile var sourceWidth = 448; private set
    @Volatile var sourceHeight = 768; private set
    var onFormat: ((Int, Int) -> Unit)? = null
    @Volatile var lastFrameMs: Long = 0; private set
    val hasLiveFrame: Boolean get() = System.currentTimeMillis() - lastFrameMs < 3000
    // Diagnostics (voice.call status / tv.health): source quality is
    // server-capped (JOIN has no resolution negotiation; ~448x768
    // ~1Mbit/s) — report it honestly, maximize decode/render quality.
    @Volatile var codecName = ""; private set
    @Volatile var hardwareCodec = false; private set
    @Volatile var renderedFrames = 0L; private set
    @Volatile var droppedStale = 0L; private set
    @Volatile var droppedOutputs = 0L; private set
    @Volatile var bytesIn = 0L; private set
    @Volatile var needsKeyframe = false; private set
    @Volatile private var awaitingKey = false
    val queueDepth: Int get() = unitQueue.size

    fun stats(): org.json.JSONObject = org.json.JSONObject()
        .put("source", "${sourceWidth}x$sourceHeight")
        .put("codec", codecName).put("hardware", hardwareCodec)
        .put("queue", queueDepth).put("rendered", renderedFrames)
        .put("dropped_stale", droppedStale).put("dropped_outputs", droppedOutputs)
        .put("bytes_in", bytesIn).put("needs_keyframe", needsKeyframe)

    /** IDR (NAL 5) or SPS (7) in Annex-B or length-prefixed unit. */
    internal fun isKeyUnit(b: ByteArray): Boolean {
        var i = 0
        while (i + 4 < b.size) {
            if (b[i].toInt() == 0 && b[i+1].toInt() == 0 &&
                ((b[i+2].toInt() == 1) || (b[i+2].toInt() == 0 && b[i+3].toInt() == 1))) {
                val nal = b[i + if (b[i+2].toInt() == 1) 3 else 4].toInt() and 0x1F
                if (nal == 5 || nal == 7) return true
                i += 3
            } else i++
            if (i > 64) break
        }
        return false
    }

    private val pushLock = Any()
    @Volatile private var flushPending = false
    fun push(unit: ByteArray) { synchronized(pushLock) { pushLocked(unit) } }
    private fun pushLocked(unit: ByteArray) {
        bytesIn += unit.size
        val key = isKeyUnit(unit)
        if (awaitingKey && !key) { droppedStale++; return }
        if (key) { awaitingKey = false; needsKeyframe = false }
        val item = FrameUnit(unit, System.currentTimeMillis(), key)
        if (!unitQueue.offer(item)) {
            // Overflow: drop everything queued, resync at next keyframe
            // (clean slate) instead of corrupting reference frames.
            droppedStale += unitQueue.size; unitQueue.clear()
            if (key) unitQueue.offer(item)
            else { awaitingKey = true; needsKeyframe = true
                flushPending = true }
        }
    }

    @Synchronized fun clear() { unitQueue.clear(); detach() }

    @Synchronized
    fun attach(surfaceTexture: SurfaceTexture) {
        detach(); attachedSurface = surfaceTexture
        try {
            surfaceTexture.setDefaultBufferSize(sourceWidth, sourceHeight)
            val format = MediaFormat.createVideoFormat(
                MediaFormat.MIMETYPE_VIDEO_AVC, sourceWidth, sourceHeight)
            if (Build.VERSION.SDK_INT >= 30) {
                format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                format.setInteger(MediaFormat.KEY_PRIORITY, 0)
            }
            format.setInteger(MediaFormat.KEY_OPERATING_RATE, 30)
            // Prefer a hardware decoder explicitly; report what we got.
            val created = try {
                val list = android.media.MediaCodecList(
                    android.media.MediaCodecList.REGULAR_CODECS)
                val name = list.findDecoderForFormat(format)
                if (name != null) MediaCodec.createByCodecName(name)
                else MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            } catch (_: Exception) {
                MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            }
            codecName = created.name
            hardwareCodec = !codecName.startsWith("c2.android") &&
                !codecName.startsWith("OMX.google")
            created.configure(format, android.view.Surface(surfaceTexture), null, 0)
            created.start()
            codec = created; running = true
            Thread({ loop(created) }, "muse-avatar").apply {
                isDaemon = true
                priority = Thread.MAX_PRIORITY - 1
                start()
            }
        } catch (_: Exception) { codec = null }
    }

    /** Detach only if [surface] still owns the codec: home stage and
     *  corner overlay must not kill each other's decoder. */
    @Synchronized
    fun detach(surface: SurfaceTexture? = null) {
        if (surface != null && attachedSurface !== surface) return
        attachedSurface = null
        running = false
        try { codec?.stop() } catch (_: Exception) {}
        try { codec?.release() } catch (_: Exception) {}
        codec = null
    }

    private fun loop(codec: MediaCodec) {
        val info = MediaCodec.BufferInfo(); var pts = 0L
        while (running && this.codec === codec) {
            try {
                // Resync decoder references after a drop-to-keyframe;
                // clearing the queue alone leaves stale references.
                if (flushPending) { flushPending = false
                    try { codec.flush() } catch (_: Exception) {} }
                // Feed: drain queue into every free input buffer.
                var fed = false
                while (true) {
                    val head = unitQueue.peek() ?: break
                    // Stale backlog (>600ms old): drop to keyframe.
                    if (System.currentTimeMillis() - head.atMs > 600 && !head.key) {
                        unitQueue.poll(); droppedStale++
                        if (unitQueue.none { it.key }) {
                            droppedStale += unitQueue.size; unitQueue.clear()
                            awaitingKey = true; needsKeyframe = true
                            flushPending = true
                        }
                        continue
                    }
                    val index = codec.dequeueInputBuffer(0)
                    if (index < 0) break
                    val unit = unitQueue.poll() ?: break
                    val buffer = codec.getInputBuffer(index)
                    if (buffer != null && unit.bytes.size <= buffer.capacity()) {
                        buffer.clear(); buffer.put(unit.bytes); pts += 40_000
                        codec.queueInputBuffer(index, 0, unit.bytes.size, pts, 0)
                    } else codec.queueInputBuffer(index, 0, 0, pts, 0)
                    fed = true
                }
                // Render latest only: collect outputs, render newest,
                // release older unrendered. NO sleep — A/V offset is
                // bounded by dropping, never by delaying into backlog.
                var newest = -1
                var out = codec.dequeueOutputBuffer(info, if (fed) 0 else 5_000)
                while (out >= 0) {
                    if (newest >= 0) {
                        codec.releaseOutputBuffer(newest, false); droppedOutputs++
                    }
                    newest = out
                    out = codec.dequeueOutputBuffer(info, 0)
                }
                if (newest >= 0) {
                    lastFrameMs = System.currentTimeMillis(); renderedFrames++
                    codec.releaseOutputBuffer(newest, true)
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

    private var badge: android.widget.TextView? = null
    private var fading: FrameLayout? = null
    private var ownSurface: SurfaceTexture? = null
    private val badgeHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /** Corner modal (Phase 18): avatar fades in TOP-LEFT over the
     *  show, acts, confirms, fades out. Presence orb shows while the
     *  call joins; live frames replace it. Never an activity, never
     *  pauses the app underneath. */
    fun show(context: Context): Boolean {
        if (view != null) return true
        fading?.let { old ->
            old.animate().cancel(); fading = null
            try { (context.applicationContext.getSystemService(Context.WINDOW_SERVICE)
                as WindowManager).removeView(old) } catch (_: Exception) {}
        }
        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(context)) return false
        val app = context.applicationContext
        val wm = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val config = AppSettings.read(app)
        val sizeDp = config.optInt("avatar_corner_size_dp", 150).coerceIn(96, 260)
        val heightDp = sizeDp // circular PiP, portrait center-crop (AvatarCrop)
        val widthDp = sizeDp
        val texture = TextureView(app)
        texture.layoutParams = FrameLayout.LayoutParams(-1, -1)
        texture.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(s: SurfaceTexture, w: Int, h: Int) {
                    ownSurface = s
                    AvatarRenderer.attach(s)
                    texture.post { AvatarCrop.apply(texture, AvatarRenderer.sourceWidth,
                        AvatarRenderer.sourceHeight) }
                }
                override fun onSurfaceTextureSizeChanged(s: SurfaceTexture, w: Int, h: Int) {}
                override fun onSurfaceTextureDestroyed(s: SurfaceTexture): Boolean {
                    AvatarRenderer.detach(s); return true
                }
                override fun onSurfaceTextureUpdated(s: SurfaceTexture) {}
            }
        val orb = android.view.View(app).apply {
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(app.getColor(R.color.accent), 0xFF7C8CFF.toInt())
            ).apply { shape = android.graphics.drawable.GradientDrawable.OVAL }
            alpha = 0.92f
        }
        val circle = FrameLayout(app).apply {
            background = Ui.ringDrawable(app, R.color.accent, 4)
            Ui.run { circularClip() }
            addView(orb, FrameLayout.LayoutParams(-1, -1))
            addView(texture)
        }
        // Outer wrapper NOT clipped: thumbs-up badge sits on the rim
        // and must not be cut by the circular outline.
        val box = FrameLayout(app).apply {
            elevation = app.dp(8).toFloat()
            clipChildren = false; clipToPadding = false
            addView(circle, FrameLayout.LayoutParams(-1, -1))
        }
        // Orb breathes until frames land, then video covers it.
        orb.animate().scaleX(1.06f).scaleY(1.06f).setDuration(900)
            .withEndAction { orb.animate().scaleX(1f).scaleY(1f).setDuration(900).start() }
            .start()
        val type = if (Build.VERSION.SDK_INT >= 26)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
        val params = WindowManager.LayoutParams(
            app.dp(widthDp), app.dp(heightDp), type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            val corner = AppSettings.read(app).optString("avatar_corner", "top_left")
            gravity = when (corner) {
                "top_left" -> Gravity.TOP or Gravity.START
                "top_right" -> Gravity.TOP or Gravity.END
                "bottom_left" -> Gravity.BOTTOM or Gravity.START
                else -> Gravity.BOTTOM or Gravity.END
            }
            // Overscan-safe margin; never over in-app controls (overlay
            // is non-focusable, dpad stays with the app underneath).
            x = app.dp(36); y = app.dp(36)
        }
        return try {
            box.alpha = 0f
            wm.addView(box, params); view = box
            box.animate().alpha(1f).setDuration(300).start()
            true
        } catch (_: Exception) { false }
    }

    private var strip: android.widget.TextView? = null
    private val stripHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /** HALO hybrid (BROADCAST graft): single bottom confirmation strip
     *  over the show — "Volume 14 → 9" — show never taken over.
     *  Non-focusable, auto-hides, honest readback values only. */
    fun showVolumeStrip(context: Context, from: Int, to: Int) {
        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(context)) return
        val app = context.applicationContext
        stripHandler.removeCallbacksAndMessages(null)
        stripHandler.post {
            val wm = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            strip?.let { try { wm.removeView(it) } catch (_: Exception) {} }
            val view = android.widget.TextView(app).apply {
                text = "Volume $from \u2192 $to"
                textSize = 17f
                setTextColor(app.getColor(R.color.ink))
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.card_solid)
                setPadding(app.dp(24), app.dp(12), app.dp(24), app.dp(12))
            }
            val type = if (Build.VERSION.SDK_INT >= 26)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT, type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT,
            ).apply { gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL; y = app.dp(48) }
            try {
                wm.addView(view, params); strip = view
                stripHandler.postDelayed({
                    if (strip === view) { strip = null
                        try { wm.removeView(view) } catch (_: Exception) {} }
                }, 2600)
            } catch (_: Exception) {}
        }
    }

    /** Thumbs-up confirmation badge on the corner avatar: scale-pop,
     *  hold, fade. The avatar's "done" without a word spoken. */
    fun showThumbsUp(context: Context) {
        val app = context.applicationContext
        val box = view ?: return
        badgeHandler.post {
            badge?.let { box.removeView(it) }
            val size = app.dp(46)
            val b = android.widget.TextView(app).apply {
                text = "\uD83D\uDC4D"; textSize = 22f
                gravity = Gravity.CENTER
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(app.getColor(R.color.ok))
                }
                layoutParams = FrameLayout.LayoutParams(size, size,
                    Gravity.BOTTOM or Gravity.END).apply {
                    marginEnd = app.dp(6); bottomMargin = app.dp(6)
                }
                scaleX = 0.4f; scaleY = 0.4f; alpha = 0f
            }
            badge = b; box.addView(b)
            b.animate().alpha(1f).scaleX(1.15f).scaleY(1.15f).setDuration(220)
                .withEndAction {
                    b.animate().scaleX(1f).scaleY(1f).setDuration(140)
                        .withEndAction {
                            badgeHandler.postDelayed({
                                b.animate().alpha(0f).setDuration(300)
                                    .withEndAction { box.removeView(b) }.start()
                            }, 1800)
                        }.start()
                }.start()
        }
    }

    fun hide(context: Context) {
        val box = view ?: return
        view = null; badge = null; fading = box
        badgeHandler.removeCallbacksAndMessages(null)
        AvatarRenderer.detach(ownSurface); ownSurface = null
        val wm = context.applicationContext
            .getSystemService(Context.WINDOW_SERVICE) as WindowManager
        box.animate().alpha(0f).setDuration(350)
            .withEndAction {
                if (fading === box) fading = null
                try { wm.removeView(box) } catch (_: Exception) {}
            }
            .start()
    }
}
