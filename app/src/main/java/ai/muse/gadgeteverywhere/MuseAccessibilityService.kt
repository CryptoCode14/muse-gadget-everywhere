package ai.muse.gadgeteverywhere

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.util.Base64
import android.view.Display
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Optional, user-enabled accessibility service: the only stock-Android way to
 * send Back/Home/dpad, type into focused fields, read the foreground package
 * and take screenshots. It does not scrape screens in the background; window
 * content is read only when a command asks (text entry, profile picker).
 * Assistant-key interception is off unless the owner enables it locally.
 */
class MuseAccessibilityService : AccessibilityService() {

    @Volatile var foregroundPackage: String? = null
        private set

    companion object {
        @Volatile var instance: MuseAccessibilityService? = null
            private set
    }

    override fun onServiceConnected() {
        instance = this
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            event.packageName?.toString()?.let { foregroundPackage = it }
        }
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        // Assistant button -> voice call, only when the owner turned it on
        // in local settings. Everything else passes through untouched.
        val isAssistant = event.keyCode == KeyEvent.KEYCODE_ASSIST ||
            event.keyCode == KeyEvent.KEYCODE_VOICE_ASSIST
        if (isAssistant && event.action == KeyEvent.ACTION_DOWN &&
            AppSettings.read(this).optBoolean("assistant_button_call", false)
        ) {
            CallActivity.start(this, autoStart = true)
            return true
        }
        return false
    }

    fun globalAction(action: Int): Boolean = try {
        performGlobalAction(action)
    } catch (_: Exception) {
        false
    }

    fun sendKey(key: String): Boolean {
        val action = when (key) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS
            "lock_screen", "power" ->
                if (Build.VERSION.SDK_INT >= 28) GLOBAL_ACTION_LOCK_SCREEN else return false
            "dpad_up" -> if (Build.VERSION.SDK_INT >= 31) GLOBAL_ACTION_DPAD_UP else return focusMove(android.view.View.FOCUS_UP)
            "dpad_down" -> if (Build.VERSION.SDK_INT >= 31) GLOBAL_ACTION_DPAD_DOWN else return focusMove(android.view.View.FOCUS_DOWN)
            "dpad_left" -> if (Build.VERSION.SDK_INT >= 31) GLOBAL_ACTION_DPAD_LEFT else return focusMove(android.view.View.FOCUS_LEFT)
            "dpad_right" -> if (Build.VERSION.SDK_INT >= 31) GLOBAL_ACTION_DPAD_RIGHT else return focusMove(android.view.View.FOCUS_RIGHT)
            "dpad_center", "center", "ok", "enter" ->
                if (Build.VERSION.SDK_INT >= 31) GLOBAL_ACTION_DPAD_CENTER else return clickFocused()
            "menu" -> return clickFocused(longClick = true)
            "search" -> {
                return try {
                    startActivity(
                        android.content.Intent(android.content.Intent.ACTION_ASSIST)
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                    true
                } catch (_: Exception) {
                    false
                }
            }
            else -> return false
        }
        return globalAction(action)
    }

    private fun focusedNode(): AccessibilityNodeInfo? {
        val root = rootInActiveWindow ?: return null
        return root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
    }

    private fun focusMove(direction: Int): Boolean {
        val node = focusedNode() ?: return false
        val next = node.focusSearch(direction) ?: return false
        return next.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
    }

    private fun clickFocused(longClick: Boolean = false): Boolean {
        var node = focusedNode() ?: return false
        // Walk up to a clickable ancestor; TV focus often lands on a child.
        repeat(6) {
            if (node.isClickable || node.isLongClickable) {
                return node.performAction(
                    if (longClick) AccessibilityNodeInfo.ACTION_LONG_CLICK
                    else AccessibilityNodeInfo.ACTION_CLICK,
                )
            }
            node = node.parent ?: return false
        }
        return false
    }

    fun setFocusedText(text: String, submit: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val editable = findEditable(root) ?: return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        var ok = editable.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (!ok) {
            // Paste fallback via clipboard.
            try {
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("muse", text))
                editable.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                ok = editable.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                // Do not leave typed text readable by other apps.
                if (Build.VERSION.SDK_INT >= 28) clipboard.clearPrimaryClip()
                else clipboard.setPrimaryClip(android.content.ClipData.newPlainText("muse", ""))
            } catch (_: Exception) {
                ok = false
            }
        }
        if (ok && submit && Build.VERSION.SDK_INT >= 30) {
            editable.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
        return ok
    }

    private fun findEditable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isEditable) return node
        if (node.isFocused && node.className?.toString()?.contains("EditText") == true) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            findEditable(child)?.let { return it }
        }
        return null
    }

    /** Tap the first node whose text/description contains [label] (profile picker). */
    fun tapByText(label: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val matches = root.findAccessibilityNodeInfosByText(label)
        for (node in matches) {
            var current: AccessibilityNodeInfo? = node
            repeat(6) {
                val n = current ?: return@repeat
                if (n.isClickable && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                current = n.parent
            }
            val bounds = android.graphics.Rect()
            try { node.getBoundsInScreen(bounds) } catch (_: Exception) { continue }
            if (!bounds.isEmpty) return tapAt(bounds.centerX().toFloat(), bounds.centerY().toFloat())
        }
        return false
    }

    fun tapAt(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 60))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    /** Base64 JPEG (downscaled, capped for the link budget) or null. API 30+. */
    fun captureScreenshot(): String? {
        if (Build.VERSION.SDK_INT < 30) return null
        val latch = CountDownLatch(1)
        var encoded: String? = null
        val executor = Executors.newSingleThreadExecutor()
        try {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                executor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(result: ScreenshotResult) {
                        try {
                            val buffer = result.hardwareBuffer
                            val bitmap = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                            buffer.close()
                            if (bitmap != null) {
                                val copy = bitmap.copy(Bitmap.Config.ARGB_8888, false)
                                val scaled = if (copy.width > 1280) {
                                    Bitmap.createScaledBitmap(
                                        copy, 1280, copy.height * 1280 / copy.width, true,
                                    )
                                } else copy
                                val out = ByteArrayOutputStream()
                                scaled.compress(Bitmap.CompressFormat.JPEG, 70, out)
                                if (out.size() <= 160 * 1024) {
                                    encoded = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                                }
                            }
                        } catch (_: Exception) {
                        } finally {
                            latch.countDown()
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        latch.countDown()
                    }
                },
            )
        } catch (_: Exception) {
            return null
        }
        latch.await(5, TimeUnit.SECONDS)
        executor.shutdownNow()
        return encoded
    }
}
