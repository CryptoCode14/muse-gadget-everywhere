package ai.muse.gadgeteverywhere

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import android.widget.Switch
import android.widget.Toast
import org.json.JSONObject
import ai.muse.gadgeteverywhere.Ui.dp

class SettingsActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val config = AppSettings.read(this)
        val (scroll, content) = Ui.screenFrame(this)
        content.addView(Ui.twoToneTitle(this, getString(R.string.settings_title), "", 28f))
        content.addView(Ui.bodyText(this).apply { text = getString(R.string.settings_help) })
        val textFields = mutableMapOf<String, EditText>()
        val toggles = mutableMapOf<String, Switch>()
        var group = content
        fun section(label: Int, help: Int) {
            val panel = android.widget.LinearLayout(this).apply { Ui.run { noClip() };
                orientation = android.widget.LinearLayout.VERTICAL
                visibility = android.view.View.GONE
                setPadding(0, with(this@SettingsActivity) { dp(8) }, 0, with(this@SettingsActivity) { dp(20) })
                addView(Ui.bodyText(this@SettingsActivity, 15f).apply { text = getString(help) })
            }
            content.addView(Ui.secondaryButton(this, getString(label)).apply {
                setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, android.R.drawable.arrow_down_float, 0)
                setOnClickListener {
                    panel.visibility = if (panel.visibility == android.view.View.VISIBLE) android.view.View.GONE else android.view.View.VISIBLE
                    isSelected = panel.visibility == android.view.View.VISIBLE
                }
            })
            content.addView(panel)
            group = panel
        }
        fun field(key: String, label: Int, secret: Boolean = false) {
            val labelView = Ui.bodyText(this, 14f).apply { text = getString(label); setPadding(0, with(this@SettingsActivity) { dp(20) }, 0, 0) }
            group.addView(labelView)
            val edit = Ui.field(this, getString(label)).apply {
                id = android.view.View.generateViewId()
                labelView.labelFor = id
                isSingleLine = true
                inputType = InputType.TYPE_CLASS_TEXT or if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_VARIATION_URI
                if (key == "mqtt_port") inputType = InputType.TYPE_CLASS_NUMBER
                setText(config.optString(key))
                setTextColor(getColor(R.color.ink))
                setHintTextColor(getColor(R.color.ink_dim))
                maxLines = 1
                if (android.os.Build.VERSION.SDK_INT >= 26) importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            }
            textFields[key] = edit
            group.addView(edit)
        }
        // This app uses a platform theme; SwitchCompat lacks required text/style attributes.
        @android.annotation.SuppressLint("UseSwitchCompatOrMaterialCode")
        fun toggle(key: String, label: Int) {
            val control = Switch(this).apply {
                text = getString(label)
                setTextColor(getColor(R.color.ink))
                isChecked = config.optBoolean(key, false)
                setPadding(0, with(this@SettingsActivity) { dp(14) }, 0, with(this@SettingsActivity) { dp(14) })
            }
            toggles[key] = control
            group.addView(control)
        }
        // Round 2 consolidation: voice/avatar choices up front, plain
        // values, tap cycles. Saved immediately (no Save hunt).
        content.addView(Ui.sectionTitle(this, getString(R.string.settings_voice_avatar)))
        fun cycle(key: String, label: Int, options: List<Pair<String, String>>) {
            val current = config.optString(key, options[0].first)
            val shown = options.firstOrNull { it.first == current }?.second ?: current
            lateinit var row: android.widget.Button
            row = Ui.choiceRow(this, getString(label), shown) {
                val idx = options.indexOfFirst { it.first == config.optString(key, options[0].first) }
                val next = options[(idx + 1) % options.size]
                when {
                    next.first.toIntOrNull() != null -> config.put(key, next.first.toInt())
                    key == "wake_sensitivity_label" -> config.put("wake_sensitivity", when (next.first) {
                        "low" -> WakeDetector.SENSITIVITY_LOW
                        "high" -> WakeDetector.SENSITIVITY_HIGH
                        else -> WakeDetector.SENSITIVITY_DEFAULT })
                    else -> config.put(key, next.first)
                }
                config.put(key, next.first)
                try { AppSettings.write(this, config) } catch (_: Exception) {}
                row.text = getString(label) + "   ·   " + next.second + "   ›"
                row.contentDescription = getString(label) + ", currently " + next.second
            }
            content.addView(row)
        }
        @android.annotation.SuppressLint("UseSwitchCompatOrMaterialCode")
        val wakeToggle = Switch(this).apply {
            text = getString(R.string.settings_wake_enable)
            setTextColor(getColor(R.color.ink))
            isChecked = config.optBoolean("wake_enabled", false)
            setPadding(0, with(this@SettingsActivity) { dp(14) }, 0, with(this@SettingsActivity) { dp(14) })
            setOnCheckedChangeListener { _, on ->
                config.put("wake_enabled", on)
                try { AppSettings.write(this@SettingsActivity, config) } catch (_: Exception) {}
                if (on) WakeService.start(this@SettingsActivity)
                else WakeService.stop(this@SettingsActivity)
            }
        }
        content.addView(wakeToggle)
        cycle("avatar_corner", R.string.settings_corner, listOf(
            "bottom_right" to getString(R.string.corner_br), "bottom_left" to getString(R.string.corner_bl),
            "top_right" to getString(R.string.corner_tr), "top_left" to getString(R.string.corner_tl)))
        cycle("avatar_corner_size_dp", R.string.settings_corner_size, listOf(
            "128" to "128", "168" to "168", "210" to "210", "260" to "260"))
        // size is stored as int; normalize cycle writes above via listener below
        cycle("wake_sensitivity_label", R.string.settings_sensitivity, listOf(
            "default" to getString(R.string.sensitivity_default),
            "high" to getString(R.string.sensitivity_high),
            "low" to getString(R.string.sensitivity_low)))
        section(R.string.settings_home, R.string.settings_home_help)
        field("ha_url", R.string.ha_url)
        field("ha_token", R.string.ha_token, true)
        field("ha_entities", R.string.ha_entities)
        toggle("ha_events", R.string.ha_events)
        toggle("ha_actions", R.string.ha_actions)
        section(R.string.settings_mqtt, R.string.settings_mqtt_help)
        field("mqtt_host", R.string.mqtt_host)
        field("mqtt_port", R.string.mqtt_port)
        field("mqtt_prefix", R.string.mqtt_prefix)
        field("mqtt_user", R.string.mqtt_user)
        field("mqtt_password", R.string.mqtt_password, true)
        toggle("mqtt_tls", R.string.mqtt_tls)
        toggle("mqtt_publish", R.string.mqtt_publish)
        section(R.string.settings_privacy, R.string.settings_privacy_help)
        toggle("volume_fade", R.string.settings_volume_fade)
        toggle("notify_muse", R.string.notify_muse)
        toggle("developer", R.string.developer_mode)
        content.addView(Ui.actions(this,
            Ui.secondaryButton(this, getString(R.string.settings_backup)).apply {
                setOnClickListener {
                    try { Health.writeBackup(this@SettingsActivity)
                        Toast.makeText(this@SettingsActivity, R.string.settings_backup_done, Toast.LENGTH_LONG).show()
                    } catch (_: Exception) {
                        Toast.makeText(this@SettingsActivity, R.string.settings_save_failed, Toast.LENGTH_LONG).show() }
                } },
            Ui.secondaryButton(this, getString(R.string.settings_restore)).apply {
                setOnClickListener {
                    val ok = try { Health.restoreBackup(this@SettingsActivity) } catch (_: Exception) { false }
                    Toast.makeText(this@SettingsActivity,
                        if (ok) R.string.settings_restore_done else R.string.settings_restore_none,
                        Toast.LENGTH_LONG).show()
                    if (ok) recreate()
                } }))
        content.addView(Ui.primaryButton(this, getString(R.string.save_settings)).apply {
            setOnClickListener {
                val save = {
                    val result = JSONObject(config.toString()) // preserve onboarding/wake keys
                    textFields.forEach { (key, view) ->
                        val value = view.text.toString().trim()
                        if (value.isNotEmpty()) result.put(key, value)
                    }
                    toggles.forEach { (key, view) -> result.put(key, view.isChecked) }
                    val port = result.optString("mqtt_port")
                    if (port.isNotEmpty() && (port.toIntOrNull() ?: 0) !in 1..65535) {
                        Toast.makeText(this@SettingsActivity, R.string.invalid_port, Toast.LENGTH_LONG).show()
                    } else {
                        try {
                            AppSettings.write(this@SettingsActivity, result)
                            GadgetService.stop(this@SettingsActivity)
                            Toast.makeText(this@SettingsActivity, R.string.settings_saved, Toast.LENGTH_LONG).show()
                            finish()
                        } catch (_: Exception) {
                            Toast.makeText(this@SettingsActivity, R.string.settings_save_failed, Toast.LENGTH_LONG).show()
                        }
                    }
                }
                if (toggles.getValue("developer").isChecked && !config.optBoolean("developer")) {
                    AlertDialog.Builder(this@SettingsActivity).setTitle(R.string.developer_mode)
                        .setMessage(R.string.developer_warning)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.enable_developer) { _, _ -> save() }.show()
                } else save()
            }
        })
        setContentView(scroll)
    }
}
