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
 * QA gate: launches every main screen on an emulator/device and saves a
 * PNG per screen to the app's external files dir (screenshots/), which CI
 * pulls as a build artifact for visual review. Also asserts each screen
 * actually reaches the resumed state instead of crashing on open.
 */
@RunWith(AndroidJUnit4::class)
class ScreenshotTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun capture(name: String, activity: Class<out Activity>, prepare: (() -> Unit)? = null) {
        prepare?.invoke()
        val intent = Intent(context, activity).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val monitor = instrumentation.addMonitor(activity.name, null, false)
        context.startActivity(intent)
        val launched = instrumentation.waitForMonitorWithTimeout(monitor, 15_000)
        assertTrue("$name did not launch", launched != null)
        instrumentation.waitForIdleSync()
        SystemClock.sleep(1200) // first frame + async status rows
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

    @Test
    fun everyScreenRenders() {
        // Onboarding first (fresh-install path), then mark done for Control.
        capture("01-onboarding", OnboardingActivity::class.java) {
            val config = AppSettings.read(context)
            config.put("onboarding_done", false)
            AppSettings.write(context, config)
        }
        capture("02-control", ControlActivity::class.java) {
            val config = AppSettings.read(context)
            config.put("onboarding_done", true)
            AppSettings.write(context, config)
        }
        capture("03-pair", PairActivity::class.java)
        capture("04-settings", SettingsActivity::class.java)
        capture("05-diagnostics", ProbeActivity::class.java)
        capture("06-call", CallActivity::class.java)
    }
}
