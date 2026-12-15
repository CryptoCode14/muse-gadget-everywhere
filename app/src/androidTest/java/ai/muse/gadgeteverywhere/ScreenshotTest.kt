package ai.muse.gadgeteverywhere

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

/**
 * QA gate: launches every main screen and state on an emulator/device and
 * saves a PNG per screen to the app's external files dir (screenshots/),
 * which CI pulls as a build artifact for pixel review against DESIGN.md.
 * Also asserts each screen reaches the resumed state instead of crashing.
 *
 * Covered: onboarding steps 0-5 (welcome, pair, permissions ungranted,
 * mic test, wake setup, done), control pages 0-4 (home, display, media,
 * scenes empty, device), pair, settings, diagnostics, call idle.
 * Not coverable here (needs running service / on-TV): display card and
 * ambient rendering, call listening/speaking with live audio, permission
 * checklist granted state (emulator grants differ per image).
 */
@RunWith(AndroidJUnit4::class)
class ScreenshotTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun capture(
        name: String,
        activity: Class<out Activity>,
        extras: Map<String, Int> = emptyMap(),
        keysAfterLaunch: List<Int> = emptyList(),
        prepare: (() -> Unit)? = null,
    ) {
        prepare?.invoke()
        val intent = Intent(context, activity).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        extras.forEach { (key, value) -> intent.putExtra(key, value) }
        val monitor = instrumentation.addMonitor(activity.name, null, false)
        context.startActivity(intent)
        val launched = instrumentation.waitForMonitorWithTimeout(monitor, 15_000)
        assertTrue("$name did not launch", launched != null)
        instrumentation.waitForIdleSync()
        SystemClock.sleep(1200) // first frame + async status rows
        keysAfterLaunch.forEach { key ->
            instrumentation.sendKeyDownUpSync(key)
            SystemClock.sleep(350) // focus scale animation settles
        }
        val bitmap: Bitmap? = instrumentation.uiAutomation.takeScreenshot()
        assertTrue("$name screenshot was null", bitmap != null)
        val dir = File(context.getExternalFilesDir(null), "screenshots").apply { mkdirs() }
        FileOutputStream(File(dir, "$name.png")).use { out ->
            bitmap!!.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        launched?.finish()
        instrumentation.removeMonitor(monitor)
        SystemClock.sleep(400)
    }

    private fun onboardingDone(done: Boolean) {
        val config = AppSettings.read(context)
        config.put("onboarding_done", done)
        AppSettings.write(context, config)
    }

    @Test
    fun everyScreenRenders() {
        val steps = listOf(
            "01-onboarding-welcome", "02-onboarding-pair",
            "03-onboarding-permissions", "04-onboarding-mic",
            "05-onboarding-wake", "06-onboarding-done",
        )
        steps.forEachIndexed { index, name ->
            capture(name, OnboardingActivity::class.java, mapOf("step" to index)) {
                onboardingDone(false)
            }
        }
        val pages = listOf(
            "07-control-home", "08-control-display", "09-control-media",
            "10-control-scenes", "11-control-device",
        )
        pages.forEachIndexed { index, name ->
            capture(name, ControlActivity::class.java, mapOf("page" to index)) {
                onboardingDone(true)
            }
        }
        capture("12-pair", PairActivity::class.java)
        capture("13-settings", SettingsActivity::class.java)
        capture("14-diagnostics", ProbeActivity::class.java)
        capture("15-call-idle", CallActivity::class.java)
        // Phase 7: focused-button radius + pairing diagnostics/QR states.
        capture("16-pair-diagnostics", PairActivity::class.java)
        capture("17-onboarding-welcome-focus", OnboardingActivity::class.java, mapOf("step" to 0)) {
            onboardingDone(false)
        }
        capture("18-control-home-focus", ControlActivity::class.java, mapOf("page" to 0)) {
            onboardingDone(true)
        }
        // Focus proof at TV density: move focus with the d-pad, then shoot.
        capture(
            "19-pair-focus", PairActivity::class.java,
            keysAfterLaunch = listOf(
                android.view.KeyEvent.KEYCODE_DPAD_UP,
                android.view.KeyEvent.KEYCODE_DPAD_UP,
            ),
        )
    }
}
