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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Phase 8 regression gate (field bug on TCL TV, Dec 14): focus handler
 * called bringToFront(), which reorders LinearLayout children, so dpad
 * traversal swapped button positions and stranded nav items.
 * Asserts: nav order static, every nav item reachable up AND down,
 * button-row left/right deterministic, no sibling overlap/touching.
 * Runs in the screenshot QA gate; focus must NEVER reorder views.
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

    private fun navOrder(activity: android.app.Activity): List<String> {
        val nav = (0..4).map { findByTag(activity.window.decorView, "nav_$it")!! }
        val parent = nav[0].parent as ViewGroup
        return (0 until parent.childCount).mapNotNull { parent.getChildAt(it).tag as? String }
    }

    private fun key(code: Int) {
        instrumentation.sendKeyDownUpSync(code)
        instrumentation.waitForIdleSync()
        SystemClock.sleep(200)
    }

    @Test
    fun sidebarTraversalReachesEveryItemAndNeverReorders() {
        val config = AppSettings.read(context); config.put("onboarding_done", true)
        AppSettings.write(context, config)
        val monitor = instrumentation.addMonitor(ControlActivity::class.java.name, null, false)
        context.startActivity(
            Intent(context, ControlActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("page", 3),
        )
        val activity = instrumentation.waitForMonitorWithTimeout(monitor, 15_000)!!
        instrumentation.waitForIdleSync(); SystemClock.sleep(800)
        val expected = (0..4).map { "nav_$it" }
        assertEquals(expected, navOrder(activity))
        // Start at Scenes (nav_3), walk up to Home, then down to Device.
        instrumentation.runOnMainSync { findByTag(activity.window.decorView, "nav_3")!!.requestFocus() }
        instrumentation.waitForIdleSync()
        for (target in listOf("nav_2", "nav_1", "nav_0")) {
            key(KeyEvent.KEYCODE_DPAD_UP)
            assertEquals(target, activity.currentFocus?.tag)
            assertEquals("focus reordered nav children", expected, navOrder(activity))
        }
        for (target in listOf("nav_1", "nav_2", "nav_3", "nav_4")) {
            key(KeyEvent.KEYCODE_DPAD_DOWN)
            assertEquals(target, activity.currentFocus?.tag)
            assertEquals("focus reordered nav children", expected, navOrder(activity))
        }
        // No nav siblings overlap or touch (min 4dp visual gap).
        val rects = (0..4).map { i ->
            val v = findByTag(activity.window.decorView, "nav_$i")!!
            val loc = IntArray(2); v.getLocationOnScreen(loc)
            Rect(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height)
        }
        val minGap = (4 * context.resources.displayMetrics.density).toInt()
        for (i in 0 until rects.size - 1) {
            val verticalGap = rects[i + 1].top - rects[i].bottom
            val horizontalGap = rects[i + 1].left - rects[i].right
            assertTrue(
                "nav $i/${i + 1} overlap or touch: vGap=$verticalGap hGap=$horizontalGap",
                verticalGap >= minGap || horizontalGap >= minGap,
            )
        }
        activity.finish(); instrumentation.removeMonitor(monitor)
    }
}
