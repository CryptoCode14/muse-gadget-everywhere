package ai.muse.gadgeteverywhere

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.TextureView
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import ai.muse.gadgeteverywhere.Ui.dp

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
    private lateinit var startButton: android.widget.Button
    private lateinit var endButton: android.widget.Button
    private lateinit var pipButton: android.widget.Button
    private lateinit var avatarBox: android.widget.FrameLayout
    private lateinit var transcriptView: TextView
    private var live = false
    private val handler = Handler(Looper.getMainLooper())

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
            AvatarRenderer.push(unit)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = this
        val root = LinearLayout(this).apply { Ui.run { noClip() };
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_halo)
            setPadding(dp(40), dp(24), dp(40), dp(24))
        }
        root.addView(Ui.twoToneTitle(this, getString(R.string.call_title), "", 28f))
        status = Ui.bodyText(this, 17f).apply {
            text = getString(R.string.call_idle)
            accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        root.addView(status)
        avatarBox = android.widget.FrameLayout(this).apply { Ui.run { noClip() };
            // DESIGN.md v2: circular avatar, state ring, no rectangular box.
            background = Ui.ringDrawable(this@CallActivity, R.color.accent, 4)
            layoutParams = avatarParams()
        }
        // Resize to the decoded format's true aspect when it arrives:
        // fit-center portrait, never stretched into a square box.
        AvatarRenderer.onFormat = { w, h ->
            runOnUiThread {
                avatarBox.layoutParams = avatarParams()
                texture.post { AvatarCrop.apply(texture, w, h) }
            }
        }
        avatarBox.addView(Ui.bodyText(this, 15f).apply {
            text = getString(R.string.call_avatar_waiting)
            setTextColor(getColor(R.color.ink_dim))
            gravity = android.view.Gravity.CENTER
            layoutParams = android.widget.FrameLayout.LayoutParams(-1, -1)
        })
        texture = TextureView(this).apply {
            layoutParams = android.widget.FrameLayout.LayoutParams(-1, -1)
            Ui.run { circularClip() }
            surfaceTextureListener = this@CallActivity
        }
        avatarBox.addView(texture)
        root.addView(avatarBox)
        levelBar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.accent))
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.line))
            layoutParams = LinearLayout.LayoutParams(dp(300), dp(8)).apply {
                gravity = android.view.Gravity.CENTER_HORIZONTAL
                topMargin = dp(14)
            }
        }
        root.addView(levelBar)
        // DESIGN v5 stage: live transcript ticker under the avatar.
        transcriptView = Ui.bodyText(this, 17f).apply {
            text = getString(R.string.call_transcript_hint)
            setTextColor(getColor(R.color.ink))
            gravity = android.view.Gravity.CENTER_HORIZONTAL
            maxLines = 3
            ellipsize = android.text.TextUtils.TruncateAt.START
            setPadding(dp(24), dp(10), dp(24), dp(10))
            accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        root.addView(transcriptView)
        startButton = Ui.primaryButton(this, getString(R.string.call_start)).apply {
            setOnClickListener { beginCall() }
        }
        muteButton = Ui.secondaryButton(this, getString(R.string.call_mute)).apply {
            setOnClickListener {
                CallAudio.muted = !CallAudio.muted
                text = getString(if (CallAudio.muted) R.string.call_unmute else R.string.call_mute)
                status.text = getString(if (CallAudio.muted) R.string.call_muted else R.string.call_listening)
            }
        }
        pipButton = Ui.secondaryButton(this, getString(R.string.call_pip)).apply {
            setOnClickListener { togglePip() }
        }
        endButton = Ui.secondaryButton(this, getString(R.string.call_end)).apply {
            setOnClickListener {
                LocalClient.execute(this@CallActivity, "voice.call",
                    JSONObject().put("action", "stop")) { show(it) }
            }
        }
        root.addView(Ui.actions(this, startButton, muteButton, pipButton, endButton))
        updateButtons()
        startButton.requestFocus()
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

    private fun avatarParams(): LinearLayout.LayoutParams {
        // Circle diameter; portrait source fills the circle (center crop
        // by the oval mask), aspect of the face itself is preserved
        // because the texture view is square and source is portrait.
        val d = minOf(320, (resources.configuration.screenHeightDp * 0.46).toInt())
        return LinearLayout.LayoutParams(dp(d), dp(d)).apply {
            gravity = android.view.Gravity.CENTER_HORIZONTAL
            topMargin = dp(12)
        }
    }

    /** Start only when idle; Mute/Corner/End only while live. */
    private fun updateButtons() {
        startButton.visibility = if (live) android.view.View.GONE else android.view.View.VISIBLE
        val liveVis = if (live) android.view.View.VISIBLE else android.view.View.GONE
        muteButton.visibility = liveVis; pipButton.visibility = liveVis
        endButton.visibility = liveVis
        pipButton.text = getString(
            if (AvatarPip.isShowing) R.string.call_pip_off else R.string.call_pip)
    }

    private fun togglePip() {
        if (AvatarPip.isShowing) {
            AvatarPip.hide(this)
            texture.surfaceTexture?.let { AvatarRenderer.attach(it) }
        } else if (AvatarPip.show(this)) {
            status.text = getString(R.string.call_pip_on)
        } else {
            status.text = getString(R.string.call_pip_needs_overlay)
        }
        updateButtons()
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
                if (payload != null) {
                    val state = payload.optString("state")
                    val nowLive = state in setOf("active", "connected", "in_call", "connecting", "starting", "live")
                    avatarBox.background = Ui.ringDrawable(this@CallActivity, when {
                        CallAudio.muted -> R.color.line
                        state in setOf("connecting", "starting") -> R.color.accent
                        nowLive && payload.optInt("level_rms") > 800 -> R.color.ok
                        nowLive -> R.color.accent
                        else -> R.color.line
                    })
                    if (nowLive != live) {
                        live = nowLive; updateButtons()
                        if (!live) { // clean idle: no frozen avatar frame
                            AvatarRenderer.clear(); AvatarPip.hide(this@CallActivity)
                            texture.visibility = android.view.View.INVISIBLE
                        } else texture.visibility = android.view.View.VISIBLE
                    }
                }
                val transcript = payload?.optString("transcript").orEmpty()
                if (transcript.isNotEmpty()) transcriptView.text = transcript
                if (payload != null && !CallAudio.muted) {
                    status.text = friendlyState(payload.optString("state"), payload.optString("detail"))
                    levelBar.progress = (payload.optInt("level_rms") * 100 / 6000).coerceIn(0, 100)
                }
            }
            pollStatus()
        }, 700)
    }

    private fun friendlyState(state: String, detail: String): String = when (state) {
        "active", "connected", "in_call", "live" -> getString(R.string.call_listening)
        "connecting", "starting" -> getString(R.string.call_connecting)
        "idle", "stopped", "" -> getString(R.string.call_idle)
        "error", "failed" -> getString(R.string.call_error, detail)
        else -> "● $state" + if (detail.isNotEmpty()) " · $detail" else ""
    }

    // ---- avatar H.264 (AvatarRenderer owns codec + queue) -------------
    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        if (!AvatarPip.isShowing) AvatarRenderer.attach(surface)
        texture.post { AvatarCrop.apply(texture,
            AvatarRenderer.sourceWidth, AvatarRenderer.sourceHeight) }
    }
    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        texture.post { AvatarCrop.apply(texture,
            AvatarRenderer.sourceWidth, AvatarRenderer.sourceHeight) }
    }
    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        if (!AvatarPip.isShowing) AvatarRenderer.detach()
        return true
    }
    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        LocalClient.execute(this, "voice.call", JSONObject().put("action", "stop")) { }
        super.onBackPressed()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (current === this) current = null
        if (!AvatarPip.isShowing) AvatarRenderer.detach()
        super.onDestroy()
    }
}
