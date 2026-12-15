package ai.muse.gadgeteverywhere

import android.graphics.Matrix
import android.view.TextureView
import kotlin.math.max

/**
 * Phase 12 persistent-avatar UX core: crop math, corner placement,
 * presence state machine and A/V sync compensation. Pure logic where
 * possible so JVM tests pin it (AvatarUxTest); Android glue stays thin.
 *
 * Field bugs this fixes (tv.7 photos): portrait avatar stretched wide
 * inside the circle (TextureView filled a square box), corner circle
 * empty/hollow overlapping End call, mouth vs audio delay.
 */
object AvatarCrop {
    /** Head/shoulders focus: crop window centers at 35% of source height. */
    const val FOCUS_Y = 0.35f

    data class Transform(val scaleX: Float, val scaleY: Float,
                         val translateX: Float, val translateY: Float)

    /**
     * Center-crop transform for TextureView.setTransform: scale the
     * portrait source so it covers the (square) view with NO stretch,
     * cropping top/bottom around the head/shoulders focus point.
     * TextureView transform coordinates are view pixels; scaling about
     * the view center then translating in pixels.
     */
    fun centerCrop(viewW: Int, viewH: Int, srcW: Int, srcH: Int,
                   focusY: Float = FOCUS_Y): Transform {
        if (viewW <= 0 || viewH <= 0 || srcW <= 0 || srcH <= 0) {
            return Transform(1f, 1f, 0f, 0f)
        }
        val viewAspect = viewW.toFloat() / viewH
        val srcAspect = srcW.toFloat() / srcH
        // Cover: the axis that would letterbox gets scaled up instead.
        val scale = max(viewAspect / srcAspect, srcAspect / viewAspect)
        val scaleX = if (srcAspect > viewAspect) scale else 1f
        val scaleY = if (srcAspect > viewAspect) 1f else scale
        // After scaling about center, shift so focusY of the source sits
        // at view center vertically (clamped so no empty band shows).
        val scaledH = viewH * scaleY
        val overflow = (scaledH - viewH) / 2f
        val wanted = (0.5f - focusY) * scaledH
        val ty = wanted.coerceIn(-overflow, overflow)
        return Transform(scaleX, scaleY, 0f, ty)
    }

    fun apply(texture: TextureView, srcW: Int, srcH: Int) {
        val t = centerCrop(texture.width, texture.height, srcW, srcH)
        val m = Matrix()
        m.setScale(t.scaleX, t.scaleY, texture.width / 2f, texture.height / 2f)
        m.postTranslate(t.translateX, t.translateY)
        texture.setTransform(m)
    }
}

enum class AvatarCorner { TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT }

enum class AvatarPresence { HOME, CORNER, HIDDEN }

/**
 * Presence state machine: home (full, in-app) -> corner (persistent
 * over other apps while talking) -> hidden (idle fade) -> wake/home.
 * Pure transitions, unit-tested; timers live in AvatarPip.
 */
object AvatarPresenceMachine {
    fun onCallStarted(current: AvatarPresence, inApp: Boolean): AvatarPresence =
        if (inApp) AvatarPresence.HOME else AvatarPresence.CORNER

    fun onAppBackgrounded(current: AvatarPresence, callLive: Boolean): AvatarPresence =
        if (callLive) AvatarPresence.CORNER else AvatarPresence.HIDDEN

    fun onIdleTimeout(current: AvatarPresence): AvatarPresence = AvatarPresence.HIDDEN

    fun onWake(current: AvatarPresence, inApp: Boolean): AvatarPresence =
        if (inApp) AvatarPresence.HOME else AvatarPresence.CORNER

    fun onCallEnded(current: AvatarPresence): AvatarPresence = AvatarPresence.HIDDEN
}

/**
 * A/V sync: audio plays through a jitter queue (~160 ms prime + queue),
 * video decodes near-instantly, so mouth leads voice. Measure both
 * pipeline depths, delay video release by the difference (clamped),
 * report offset in diagnostics. Target perceived offset < 80 ms.
 */
object AvSync {
    const val MAX_COMPENSATION_MS = 240L
    @Volatile var audioPipelineMs: Long = 0
    @Volatile var videoPipelineMs: Long = 0
    @Volatile var manualOffsetMs: Long = 0

    /** Positive = audio lags video; delay video by this much. */
    fun compensationMs(): Long =
        (audioPipelineMs - videoPipelineMs + manualOffsetMs)
            .coerceIn(0, MAX_COMPENSATION_MS)

    fun perceivedOffsetMs(): Long =
        audioPipelineMs - videoPipelineMs - compensationMs()
}
