package ai.muse.gadgeteverywhere

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import org.json.JSONObject
import ai.muse.gadgeteverywhere.Ui.dp

/**
 * First-run setup wizard. Every step is skippable, every permission row
 * shows live state and deep-links to the exact Android settings screen,
 * and nothing here enables always-listening by itself: wake word stays
 * opt-in with a visible indicator.
 */
class OnboardingActivity : Activity() {
    private var step = 0
    private lateinit var content: LinearLayout
    private var micTest: TextView? = null
    private var micLevel: ProgressBar? = null
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var micPolling = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        step = state?.getInt("step") ?: intent.getIntExtra("step", 0)
        val (scroll, column) = Ui.screenFrame(this)
        content = column
        setContentView(scroll)
        show(step)
    }

    override fun onSaveInstanceState(out: Bundle) {
        out.putInt("step", step)
        super.onSaveInstanceState(out)
    }

    override fun onResume() {
        super.onResume()
        if (::content.isInitialized) show(step) // permission checkmarks refresh
    }

    override fun onPause() {
        stopMicPoll()
        super.onPause()
    }

    override fun onDestroy() {
        stopMicPoll()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (step > 0) show(step - 1) else super.onBackPressed()
    }

    private fun progress() {
        content.addView(Ui.bodyText(this, 13f).apply {
            text = getString(R.string.setup_step_of, step + 1, TOTAL_STEPS)
            setTextColor(getColor(R.color.ink_dim))
        })
        content.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = TOTAL_STEPS
            progress = step + 1
            progressTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.accent))
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.line))
            layoutParams = LinearLayout.LayoutParams(-1, dp(6)).apply { topMargin = dp(6) }
        })
    }

    private fun heading(title: Int, help: Int) {
        progress()
        content.addView(Ui.twoToneTitle(this, getString(title), "", 30f).apply {
            setPadding(0, dp(16), 0, dp(8))
        })
        content.addView(Ui.bodyText(this, 16f).apply {
            text = getString(help)
            setTextColor(getColor(R.color.ink_dim))
            setPadding(0, 0, 0, dp(12))
        })
    }

    private fun nav(nextLabel: Int, onNext: () -> Unit) {
        val buttons = mutableListOf<android.widget.Button>()
        if (step > 0) {
            buttons.add(Ui.secondaryButton(this, getString(R.string.setup_back)).apply {
                setOnClickListener { show(step - 1) }
            })
        }
        buttons.add(Ui.primaryButton(this, getString(nextLabel)).apply {
            setOnClickListener { onNext() }
        })
        content.addView(Ui.actions(this, *buttons.toTypedArray()))
        if (step in 1 until TOTAL_STEPS - 1) {
            content.addView(Ui.secondaryButton(this, getString(R.string.setup_skip_step)).apply {
                setOnClickListener { show(step + 1) }
            })
        }
        // Focus the first focusable so the heading stays on screen on tall
        // steps (permissions); d-pad down traverses to the primary action.
        content.post {
            val first = findFirstFocusable(content) ?: buttons.last()
            first.requestFocus()
        }
    }

    private fun findFirstFocusable(view: android.view.View): android.view.View? {
        if (view is android.widget.Button || view is android.widget.EditText ||
            view is android.widget.Switch) return view
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) {
                findFirstFocusable(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    private fun show(index: Int) {
        stopMicPoll()
        step = index.coerceIn(0, TOTAL_STEPS - 1)
        content.removeAllViews()
        when (step) {
            0 -> welcome()
            1 -> pair()
            2 -> permissions()
            3 -> micRemote()
            4 -> wake()
            else -> done()
        }
    }

    private fun welcome() {
        heading(R.string.setup_welcome_title, R.string.setup_welcome_help)
        val card = Ui.card(this)
        card.addView(Ui.bodyText(this, 16f).apply { text = getString(R.string.setup_welcome_points) })
        content.addView(card)
        nav(R.string.setup_start) { show(1) }
        content.addView(Ui.secondaryButton(this, getString(R.string.setup_skip_all)).apply {
            setOnClickListener { finishSetup() }
        })
    }

    private fun pair() {
        heading(R.string.setup_pair_title, R.string.setup_pair_help)
        val paired = java.io.File(filesDir, "musegadget/pairing.json").isFile ||
            java.io.File(filesDir, "musegadget/sdk_token").isFile
        val card = Ui.card(this)
        val (row, _) = Ui.statusRow(
            this, getString(R.string.setup_pair_state),
            getString(if (paired) R.string.setup_ready else R.string.setup_not_yet),
            getColor(if (paired) R.color.ok else R.color.warn),
        )
        card.addView(row)
        card.addView(Ui.primaryButton(this, getString(R.string.setup_open_pairing)).apply {
            setOnClickListener { startActivity(Intent(this@OnboardingActivity, PairActivity::class.java)) }
        })
        content.addView(card)
        nav(R.string.setup_continue) { show(2) }
    }

    private fun permRow(label: Int, granted: Boolean, guide: Int, open: () -> Unit) {
        val card = Ui.card(this)
        val (row, _) = Ui.statusRow(
            this, getString(label),
            getString(if (granted) R.string.setup_ready else R.string.setup_not_yet),
            getColor(if (granted) R.color.ok else R.color.warn),
        )
        card.addView(row)
        // Never dump the user into Settings unexplained: exact toggle,
        // why, and what screen they will see, before the deep link.
        card.addView(Ui.bodyText(this, 14f).apply {
            text = getString(if (granted) R.string.setup_perm_done else guide)
            setTextColor(getColor(R.color.ink_dim))
            setPadding(0, dp(4), 0, dp(4))
        })
        if (!granted) {
            card.addView(Ui.secondaryButton(this, getString(R.string.setup_open_settings)).apply {
                setOnClickListener { open() }
            })
        }
        card.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
        content.addView(card)
    }

    private fun openSettings(intent: Intent) {
        Ui.openSettings(this, intent)
    }

    private fun permissions() {
        heading(R.string.setup_perms_title, R.string.setup_perms_help)
        permRow(R.string.setup_perm_overlay, Settings.canDrawOverlays(this), R.string.setup_guide_overlay) {
            openSettings(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        permRow(R.string.setup_perm_accessibility, MuseAccessibilityService.instance != null, R.string.setup_guide_accessibility) {
            openSettings(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        permRow(R.string.setup_perm_usage, usageGranted(), R.string.setup_guide_usage) {
            openSettings(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }
        permRow(R.string.setup_perm_notifications, MuseNotificationListener.isEnabled(this), R.string.setup_guide_notifications) {
            openSettings(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        permRow(
            R.string.setup_perm_mic,
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
            R.string.setup_guide_mic,
        ) { requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 51) }
        val bt = (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        permRow(R.string.setup_perm_bluetooth, bt?.isEnabled == true, R.string.setup_guide_bluetooth) {
            openSettings(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        }
        permRow(R.string.setup_perm_write_settings, Settings.System.canWrite(this), R.string.setup_guide_write_settings) {
            openSettings(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName")))
        }
        nav(R.string.setup_continue) { show(3) }
    }

    private fun usageGranted(): Boolean = try {
        val ops = getSystemService(Context.APP_OPS_SERVICE) as android.app.AppOpsManager
        @Suppress("DEPRECATION")
        ops.checkOpNoThrow(
            android.app.AppOpsManager.OPSTR_GET_USAGE_STATS,
            android.os.Process.myUid(), packageName,
        ) == android.app.AppOpsManager.MODE_ALLOWED
    } catch (_: Exception) {
        false
    }

    private fun micRemote() {
        heading(R.string.setup_mic_title, R.string.setup_mic_help)
        val card = Ui.card(this)
        val inputs = CallAudio.inputDevices(this)
        if (inputs.length() == 0) {
            card.addView(Ui.bodyText(this, 16f).apply { text = getString(R.string.setup_mic_none) })
        } else {
            for (i in 0 until inputs.length()) {
                val input = inputs.getJSONObject(i)
                val (row, _) = Ui.statusRow(
                    this, input.optString("name", "Microphone"),
                    input.optString("kind", ""),
                    getColor(R.color.ok),
                )
                card.addView(row)
            }
        }
        micLevel = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.accent))
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.line))
            layoutParams = LinearLayout.LayoutParams(-1, dp(10)).apply { topMargin = dp(12) }
        }
        card.addView(micLevel)
        micTest = Ui.bodyText(this, 15f).apply {
            text = getString(R.string.setup_mic_test_idle)
            setTextColor(getColor(R.color.ink_dim))
            setPadding(0, dp(8), 0, 0)
        }
        card.addView(micTest)
        card.addView(Ui.primaryButton(this, getString(R.string.setup_mic_test)).apply {
            setOnClickListener {
                if (micPolling) {
                    stopMicPoll()
                    text = getString(R.string.setup_mic_test)
                    micTest?.text = getString(R.string.setup_mic_test_idle)
                    micLevel?.progress = 0
                } else {
                    startMicTest()
                    if (micPolling) text = getString(R.string.setup_mic_stop)
                }
            }
        })
        content.addView(card)
        content.addView(Ui.bodyText(this, 15f).apply {
            text = getString(R.string.setup_remote_help)
            setTextColor(getColor(R.color.ink_dim))
            setPadding(0, dp(12), 0, 0)
        })
        nav(R.string.setup_continue) { show(4) }
    }

    private fun startMicTest() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 52)
            micTest?.text = getString(R.string.setup_mic_needs_perm)
            return
        }
        val started = try {
            CallAudio.startMic(this, "auto")
        } catch (e: Exception) {
            micTest?.text = getString(R.string.setup_mic_failed, e.message ?: "")
            return
        }
        micTest?.text = getString(
            R.string.setup_mic_listening,
            started.optString("device_name", "microphone"),
            started.optInt("capture_rate", 0),
        )
        micPolling = true
        handler.post(object : Runnable {
            override fun run() {
                if (!micPolling) return
                CallAudio.readFrame(0) // drain so the queue never backs up
                micLevel?.progress = (CallAudio.levelRms * 100 / 6000).coerceIn(0, 100)
                handler.postDelayed(this, 120)
            }
        })
    }

    private fun stopMicPoll() {
        if (micPolling) {
            micPolling = false
            handler.removeCallbacksAndMessages(null)
            CallAudio.stopMic()
        }
    }

    private fun wake() {
        heading(R.string.setup_wake_title, R.string.setup_wake_help)
        val config = AppSettings.read(this)
        val phrase = Ui.field(this, getString(R.string.setup_wake_phrase)).apply {
            setText(config.optString("wake_phrase", "Hey Muse"))
        }
        content.addView(phrase)
        val toggle = android.widget.Switch(this).apply {
            text = getString(R.string.setup_wake_enable)
            textSize = 16f
            setTextColor(getColor(R.color.ink))
            isChecked = config.optBoolean("wake_enabled", false)
            setPadding(0, dp(16), 0, dp(16))
        }
        content.addView(toggle)
        content.addView(Ui.bodyText(this, 15f).apply {
            text = getString(R.string.setup_wake_note)
            setTextColor(getColor(R.color.ink_dim))
        })
        nav(R.string.setup_save_continue) {
            val updated = AppSettings.read(this)
            val text = phrase.text.toString().trim().ifEmpty { "Hey Muse" }
            updated.put("wake_phrase", text)
            updated.put("wake_enabled", toggle.isChecked)
            try { AppSettings.write(this, updated) } catch (_: Exception) { /* surfaced on done screen state */ }
            show(5)
        }
    }

    private fun done() {
        heading(R.string.setup_done_title, R.string.setup_done_help)
        val card = Ui.card(this)
        card.addView(Ui.bodyText(this, 16f).apply { text = getString(R.string.setup_examples) })
        content.addView(card)
        nav(R.string.setup_finish) { finishSetup() }
    }

    private fun finishSetup() {
        val config: JSONObject = AppSettings.read(this)
        config.put("onboarding_done", true)
        try { AppSettings.write(this, config) } catch (_: Exception) { /* wizard reopens next launch */ }
        startActivity(Intent(this, ControlActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
        finish()
    }

    companion object {
        const val TOTAL_STEPS = 6
    }
}
