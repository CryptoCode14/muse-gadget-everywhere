package ai.muse.gadgeteverywhere

import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Focus law regression gate (Phase 8 field bug + Phase 18 rebuild):
 * focus NEVER reorders views; tabs + Talk reachable by dpad; no
 * sibling overlap/touching on the dashboard home.
 */
@RunWith(AndroidJUnit4::class)
class FocusTraversalTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun findByTag(root: View, tag: String): View? {
        if (root.tag == tag) return root
        if (root is ViewGroup) for (i in 0 until root.childCount) {
            findByTag(root.getChildAt(i), tag)?.let { return it }
        }
        return null
    }

    private fun key(code: Int) {
        instrumentation.sendKeyDownUpSync(code)
        instrumentation.waitForIdleSync()
        SystemClock.sleep(200)
    }

    @Test
    fun dashboardFocusReachesTabsAndTalkWithoutReordering() {
        val config = AppSettings.read(context); config.put("onboarding_done", true)
        AppSettings.write(context, config)
        val monitor = instrumentation.addMonitor(HomeActivity::class.java.name, null, false)
        context.startActivity(
            Intent(context, HomeActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        val activity = instrumentation.waitForMonitorWithTimeout(monitor, 15_000)!!
        instrumentation.waitForIdleSync(); SystemClock.sleep(800)
        val tags = listOf("tab_home", "tab_settings", "talk")
        val views = tags.map { findByTag(activity.window.decorView, it) }
        views.forEach { assertNotNull(it) }
        val parentOrder = {
            val parent = views[0]!!.parent as ViewGroup
            (0 until parent.childCount).mapNotNull { parent.getChildAt(it).tag as? String }
        }
        val before = parentOrder()
        // Talk is the default focus: one OK press from open = talking.
        assertEquals("talk", activity.currentFocus?.tag)
        instrumentation.runOnMainSync { views[0]!!.requestFocus() }
        instrumentation.waitForIdleSync()
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("tab_settings", activity.currentFocus?.tag)
        key(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals("tab_home", activity.currentFocus?.tag)
        assertEquals("focus reordered children", before, parentOrder())
        // Tabs never overlap/touch.
        val rects = views.take(2).map { v ->
            val loc = IntArray(2); v!!.getLocationOnScreen(loc)
            Rect(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height)
        }
        val minGap = (4 * context.resources.displayMetrics.density).toInt()
        assertTrue(rects[1].left - rects[0].right >= minGap)
        activity.finish(); instrumentation.removeMonitor(monitor)
    }
}
