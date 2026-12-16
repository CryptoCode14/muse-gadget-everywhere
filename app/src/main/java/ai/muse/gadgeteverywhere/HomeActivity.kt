package ai.muse.gadgeteverywhere

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.TextureView
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import ai.muse.gadgeteverywhere.Ui.dp
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Phase 18 scrap-and-rebuild home. NOT a control panel:
 *
 *  - Avatar is the main centerpiece, always on screen (left stage),
 *    live video during a session, presence orb at rest.
 *  - Dashboard around it: clock, volume, watching, wake, health.
 *  - Tabs: Home | Settings (pairing + settings live in Settings).
 *  - Talk = say "Hey Muse" or one OK press on Talk. It answers in
 *    place. No live-call click, no second click, no transcript.
 */
@android.annotation.SuppressLint("HardcodedText", "SetTextI18n")
class HomeActivity : Activity(), TextureView.SurfaceTextureListener {
    private lateinit var headline: TextView
    private lateinit var subline: TextView
    private lateinit var talkButton: Button
    private lateinit var avatarBox: FrameLayout
    private lateinit var texture: TextureView
    private lateinit var orb: View
    private lateinit var clock: TextView
    private lateinit var connectionChip: TextView
    private lateinit var homePanel: LinearLayout
    private lateinit var settingsPanel: LinearLayout
    private lateinit var tabHome: Button
    private lateinit var tabSettings: Button
    private val statValues = mutableMapOf<String, TextView>()
    private val handler = Handler(Looper.getMainLooper())
    private var tab = 0
    private var tickCount = 0

    private val tick = object : Runnable {
        override fun run() { refresh(); handler.postDelayed(this, 2000) }
    }
    private val clockFormat = SimpleDateFormat("h:mm a", Locale.US)
    private var ringColorRes = 0
    private var settingsFirst: Button? = null
    private lateinit var lastAction: TextView
    private val settingsButtons = mutableMapOf<String, Button>()

    fun isHomeTabVisible(): Boolean = tab == 0

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (!AppSettings.read(this).optBoolean("onboarding_done", false)) {
            startActivity(Intent(this, OnboardingActivity::class.java)); finish(); return
        }
        GadgetService.start(this)
        WakeService.startIfEnabled(this)
        // Pre-warm Python so talk-to-act never pays cold start.
        Thread { try { Startup.ensurePython(applicationContext) } catch (_: Exception) {} }
            .apply { isDaemon = true; start() }
        setContentView(buildRoot())
        selectTab(0)
        talkButton.post { talkButton.requestFocus() }
    }

    override fun onResume() { super.onResume(); handler.post(tick) }
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (tab == 1) { selectTab(0); talkButton.post { talkButton.requestFocus() } }
        else super.onBackPressed()
    }
    override fun onPause() { super.onPause(); handler.removeCallbacks(tick); orb.animate().cancel() }

    private fun buildRoot(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; Ui.run { noClip() }
            setPadding(dp(40), dp(26), dp(40), dp(26))
        }
        // ---- top bar: brand, tabs, clock, connection -------------------
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            Ui.run { noClip() }
        }
        top.addView(TextView(this).apply {
            text = "Muse"; textSize = 32f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(getColor(R.color.ink))
        })
        tabHome = tabButton("Home") { selectTab(0) }.apply { tag = "tab_home" }
        tabSettings = tabButton("Settings") { selectTab(1) }.apply { tag = "tab_settings" }
        top.addView(tabHome, LinearLayout.LayoutParams(-2, dp(46)).apply { marginStart = dp(36) })
        top.addView(tabSettings, LinearLayout.LayoutParams(-2, dp(46)).apply { marginStart = dp(12) })
        top.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        clock = TextView(this).apply {
            textSize = 24f; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(getColor(R.color.ink))
        }
        top.addView(clock)
        connectionChip = TextView(this).apply {
            textSize = 14f; maxLines = 1
            setTextColor(getColor(R.color.ink_dim))
            setBackgroundResource(R.drawable.chip)
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        top.addView(connectionChip, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(20) })
        root.addView(top)

        // ---- body: avatar stage + dashboard ----------------------------
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; Ui.run { noClip() }
        }
        body.addView(buildStage(), LinearLayout.LayoutParams(dp(350), -1))
        val right = FrameLayout(this).apply { Ui.run { noClip() } }
        homePanel = buildDashboard()
        settingsPanel = buildSettings()
        right.addView(homePanel, FrameLayout.LayoutParams(-1, -1))
        right.addView(settingsPanel, FrameLayout.LayoutParams(-1, -1))
        body.addView(right, LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = dp(36) })
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(18) })

        return FrameLayout(this).apply {
            Ui.run { noClip() }; setBackgroundResource(R.drawable.bg_halo); addView(root)
        }
    }

    private fun tabButton(label: String, onClick: () -> Unit): Button =
        Ui.secondaryButton(this, label).apply {
            textSize = 15f; setPadding(dp(26), 0, dp(26), 0)
            setOnClickListener { onClick() }
        }

    private fun buildStage(): LinearLayout {
        val stage = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            Ui.run { noClip() }
        }
        orb = View(this).apply {
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(getColor(R.color.accent), 0xFF7C8CFF.toInt())
            ).apply { shape = android.graphics.drawable.GradientDrawable.OVAL }
        }
        texture = TextureView(this).apply {
            surfaceTextureListener = this@HomeActivity
            visibility = View.INVISIBLE
        }
        avatarBox = FrameLayout(this).apply {
            background = Ui.ringDrawable(this@HomeActivity, R.color.line, 4)
            Ui.run { circularClip() }; elevation = dp(10).toFloat()
            addView(orb, FrameLayout.LayoutParams(-1, -1))
            addView(texture, FrameLayout.LayoutParams(-1, -1))
        }
        // Idle presence: slow breathing orb, stops being visible
        // under live video. One cheap animator, no blur.
        orb.animate().scaleX(1.05f).scaleY(1.05f).setDuration(2400)
            .withEndAction { orb.animate().scaleX(1f).scaleY(1f)
                .setDuration(2400).withEndAction {
                    if (!isFinishing) orb.animate().scaleX(1.05f)
                        .scaleY(1.05f).setDuration(2400).start()
                }.start() }.start()
        stage.addView(avatarBox, LinearLayout.LayoutParams(dp(232), dp(232)).apply {
            topMargin = dp(8)
        })
        headline = TextView(this).apply {
            text = "Just talk."; textSize = 40f; gravity = Gravity.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(getColor(R.color.ink))
        }
        stage.addView(headline, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18) })
        subline = TextView(this).apply {
            text = "Say “Hey Muse”, or press OK and talk."
            textSize = 18f; gravity = Gravity.CENTER
            setTextColor(getColor(R.color.ink_dim))
        }
        stage.addView(subline, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        talkButton = Ui.primaryButton(this, "Talk").apply {
            tag = "talk"
            textSize = 20f
            setOnClickListener {
                if (AssistantSession.mode == SessionLogic.Mode.IDLE)
                    AssistantSession.startTalk(this@HomeActivity)
                else AssistantSession.stop(this@HomeActivity)
            }
        }
        stage.addView(talkButton, LinearLayout.LayoutParams(dp(240), dp(56)).apply {
            topMargin = dp(18)
        })
        return stage
    }

    private fun statCard(key: String, label: String): LinearLayout {
        val card = Ui.card(this)
        card.addView(TextView(this).apply {
            text = label.uppercase(Locale.US); textSize = 12f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(getColor(R.color.ink_dim)); letterSpacing = 0.12f
        })
        val value = TextView(this).apply {
            text = "—"; textSize = 24f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(getColor(R.color.ink)); setPadding(0, dp(6), 0, 0)
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        }
        statValues[key] = value
        card.addView(value)
        return card
    }

    private fun buildDashboard(): LinearLayout {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; Ui.run { noClip() }
        }
        panel.addView(TextView(this).apply {
            text = greeting(); textSize = 32f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(getColor(R.color.ink))
        })
        panel.addView(TextView(this).apply {
            text = SimpleDateFormat("EEEE, MMMM d", Locale.US).format(Date())
            textSize = 18f; setTextColor(getColor(R.color.ink_dim))
            setPadding(0, dp(4), 0, dp(16))
        })
        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; Ui.run { noClip() } }
        row1.addView(statCard("volume", "Volume"), LinearLayout.LayoutParams(0, dp(100), 1f))
        row1.addView(statCard("watching", "Watching"),
            LinearLayout.LayoutParams(0, dp(100), 1f).apply { marginStart = dp(16) })
        panel.addView(row1)
        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; Ui.run { noClip() } }
        row2.addView(statCard("wake", "Hey Muse"), LinearLayout.LayoutParams(0, dp(100), 1f))
        row2.addView(statCard("health", "TV health"),
            LinearLayout.LayoutParams(0, dp(100), 1f).apply { marginStart = dp(16) })
        panel.addView(row2, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })

        panel.addView(TextView(this).apply {
            text = "QUICK ACTIONS"; textSize = 12f; letterSpacing = 0.12f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(getColor(R.color.ink_dim)); setPadding(0, dp(20), 0, dp(10))
        })
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; Ui.run { noClip() } }
        listOf(
            "Netflix" to { command("tv.launch", JSONObject().put("target", "com.netflix.ninja")) },
            "YouTube" to { command("tv.launch", JSONObject().put("target", "com.google.android.youtube.tv")) },
            "Pause" to { command("tv.media_session", JSONObject().put("action", "pause")) },
            "HDMI 1" to { command("tv.inputs", JSONObject().put("action", "switch").put("input", "HDMI1")) },
        ).forEachIndexed { i, (label, act) ->
            actions.addView(Ui.secondaryButton(this, label).apply {
                textSize = 18f; setOnClickListener { act() }
            }, LinearLayout.LayoutParams(0, dp(54), 1f).apply {
                if (i > 0) marginStart = dp(14)
            })
        }
        panel.addView(actions)
        lastAction = TextView(this).apply {
            textSize = 13f; setTextColor(getColor(R.color.ink_dim))
            setPadding(0, dp(14), 0, 0)
        }
        panel.addView(lastAction)
        return panel
    }

    private fun buildSettings(): LinearLayout {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; Ui.run { noClip() }
        }
        panel.addView(TextView(this).apply {
            text = "Settings"; textSize = 32f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(getColor(R.color.ink)); setPadding(0, 0, 0, dp(14))
        })
        val rows = listOf(
            "pair" to ("Pair this TV" to
                { startActivity(Intent(this, PairActivity::class.java)) }),
            "wake" to ("Hey Muse wake word" to { toggleWake() }),
            "sensitivity" to ("Wake sensitivity" to { cycleSensitivity() }),
            "corner" to ("Corner avatar size" to { cycleCornerSize() }),
            "overlay" to ("Overlay permission (corner avatar)" to {
                Ui.openSettings(this, Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    android.net.Uri.parse("package:$packageName"))) }),
            "accessibility" to ("Accessibility (keys + profile taps)" to {
                Ui.openSettings(this, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }),
            "diagnostics" to ("Diagnostics" to
                { startActivity(Intent(this, ProbeActivity::class.java)) }),
        )
        rows.forEach { (key, pair) ->
            val (label, act) = pair
            val button = Ui.secondaryButton(this, label).apply {
                textSize = 18f; gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setPadding(dp(22), 0, dp(22), 0); setOnClickListener { act() }
            }
            settingsButtons[key] = button
            if (settingsFirst == null) settingsFirst = button
            panel.addView(button,
                LinearLayout.LayoutParams(-1, dp(56)).apply { bottomMargin = dp(8) })
        }
        panel.addView(TextView(this).apply {
            text = "Muse TV ${Ui.appVersion(this@HomeActivity)} · avatar top-left corner · talk-to-act measured in Diagnostics"
            textSize = 13f; setTextColor(getColor(R.color.ink_dim)); setPadding(0, dp(8), 0, 0)
        })
        return panel
    }

    private fun selectTab(index: Int) {
        tab = index
        homePanel.visibility = if (index == 0) View.VISIBLE else View.GONE
        settingsPanel.visibility = if (index == 1) View.VISIBLE else View.GONE
        tabHome.setBackgroundResource(
            if (index == 0) R.drawable.btn_primary_states else R.drawable.btn_secondary_states)
        tabSettings.setBackgroundResource(
            if (index == 1) R.drawable.btn_primary_states else R.drawable.btn_secondary_states)
        refreshSettingsLabels()
    }

    private fun refreshSettingsLabels() {
        val config = AppSettings.read(this)
        settingsButtons["wake"]?.text = "Hey Muse wake word · " +
            if (config.optBoolean("wake_enabled", false)) "On" else "Off"
        settingsButtons["sensitivity"]?.text = "Wake sensitivity · " + when (
            config.optInt("wake_sensitivity", WakeDetector.SENSITIVITY_DEFAULT)) {
            WakeDetector.SENSITIVITY_LOW -> "Low"
            WakeDetector.SENSITIVITY_HIGH -> "High"
            else -> "Default" }
        settingsButtons["corner"]?.text = "Corner avatar size · " +
            "${config.optInt("avatar_corner_size_dp", 150)}"
    }

    private fun greeting(): String {
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        return when { hour < 12 -> "Good morning"; hour < 18 -> "Good afternoon"; else -> "Good evening" }
    }

    private fun command(name: String, params: JSONObject) =
        AssistantSession.invoke(applicationContext, name, params) { refresh() }

    private fun toggleWake() {
        val config = AppSettings.read(this)
        val on = !config.optBoolean("wake_enabled", false)
        AppSettings.write(this, config.put("wake_enabled", on))
        if (on) WakeService.start(this) else WakeService.stop(this)
        refresh()
    }

    private fun cycleSensitivity() {
        val config = AppSettings.read(this)
        val next = when (config.optInt("wake_sensitivity", WakeDetector.SENSITIVITY_DEFAULT)) {
            WakeDetector.SENSITIVITY_LOW -> WakeDetector.SENSITIVITY_DEFAULT
            WakeDetector.SENSITIVITY_DEFAULT -> WakeDetector.SENSITIVITY_HIGH
            else -> WakeDetector.SENSITIVITY_LOW
        }
        AppSettings.write(this, config.put("wake_sensitivity", next))
        if (WakeState.listening) WakeService.reload(this)
        refresh()
    }

    private fun cycleCornerSize() {
        val config = AppSettings.read(this)
        val next = when (config.optInt("avatar_corner_size_dp", 150)) {
            150 -> 190; 190 -> 120; else -> 150
        }
        AppSettings.write(this, config.put("avatar_corner_size_dp", next)
            .put("avatar_corner", "top_left"))
        refresh()
    }

    private fun refresh() {
        if (isFinishing || isDestroyed) return
        clock.text = clockFormat.format(Date())
        if (tab == 1) refreshSettingsLabels()
        val audio = getSystemService(AUDIO_SERVICE) as AudioManager
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        statValues["volume"]?.text =
            if (audio.isStreamMute(AudioManager.STREAM_MUSIC)) "Muted"
            else "${audio.getStreamVolume(AudioManager.STREAM_MUSIC)} / $max"
        val config = AppSettings.read(this)
        statValues["wake"]?.text = when {
            WakeState.listening -> "Listening"
            config.optBoolean("wake_enabled", false) -> "Starting…"
            else -> "Off"
        }
        val session = AssistantSession
        val live = session.callState == "live" || AvatarRenderer.hasLiveFrame
        headline.text = when {
            live -> "I'm here."
            session.mode != SessionLogic.Mode.IDLE -> "One sec…"
            else -> "Just talk."
        }
        subline.text = when {
            live -> "Talk — I'll act on it."
            session.mode != SessionLogic.Mode.IDLE -> "Connecting…"
            config.optBoolean("wake_enabled", false) -> "Say “Hey Muse”, or press OK and talk."
            else -> "Press OK and talk. Turn on Hey Muse in Settings."
        }
        talkButton.text = if (session.mode == SessionLogic.Mode.IDLE) "Talk" else "End"
        if (::lastAction.isInitialized) lastAction.text =
            if (session.lastCommand.isEmpty()) ""
            else "Last: ${session.lastCommand} · ${session.lastCommandMs} ms"
        val ring = when {
            live -> R.color.ok
            session.mode != SessionLogic.Mode.IDLE -> R.color.accent
            WakeState.listening -> R.color.accent
            else -> R.color.line
        }
        if (ring != ringColorRes) { ringColorRes = ring
            avatarBox.background = Ui.ringDrawable(this, ring, 4) }
        texture.visibility = if (AvatarRenderer.hasLiveFrame) View.VISIBLE else View.INVISIBLE
        // Watching + health probes: probe lane, home tab only, and
        // never while a session is live (commands own the budget).
        if (tab != 0 || session.mode != SessionLogic.Mode.IDLE) return
        AssistantSession.invokeProbe(applicationContext, "tv.foreground", JSONObject()) { result ->
            if (isFinishing || isDestroyed) return@invokeProbe
            val pkg = result.optJSONObject("payload")?.optString("package").orEmpty()
            statValues["watching"]?.text = when {
                pkg.isEmpty() -> "—"
                pkg == packageName -> "Muse home"
                else -> pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() }
            }
        }
        if (++tickCount % 4 != 1) return
        AssistantSession.invokeProbe(applicationContext, "tv.health", JSONObject()) { result ->
            if (isFinishing || isDestroyed) return@invokeProbe
            val p = result.optJSONObject("payload") ?: return@invokeProbe
            val freeMb = p.optLong("storage_free_mb")
            statValues["health"]?.text =
                "${p.optString("network", "—")} · ${freeMb / 1024}GB free"
            connectionChip.text =
                if (p.optString("network") == "none") "Offline" else "Connected"
        }
    }

    override fun onSurfaceTextureAvailable(s: SurfaceTexture, w: Int, h: Int) {
        AvatarRenderer.attach(s)
        texture.post { AvatarCrop.apply(texture, AvatarRenderer.sourceWidth,
            AvatarRenderer.sourceHeight) }
    }
    override fun onSurfaceTextureSizeChanged(s: SurfaceTexture, w: Int, h: Int) {}
    override fun onSurfaceTextureDestroyed(s: SurfaceTexture): Boolean {
        AvatarRenderer.detach(s); return true
    }
    override fun onSurfaceTextureUpdated(s: SurfaceTexture) {}

    companion object {
        fun start(context: Context) {
            context.startActivity(Intent(context, HomeActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
    }
}
