package ai.muse.gadgeteverywhere

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 12 gates: avatar crop never stretches, presence machine,
 *  A/V sync compensation bounded. Pure JVM, runs in CI. */
class AvatarUxTest {
    @Test fun portraitIntoSquareCropsVerticallyNoStretch() {
        val t = AvatarCrop.centerCrop(400, 400, 448, 768)
        assertEquals(1f, t.scaleX, 0.001f)
        assertEquals(768f / 448f, t.scaleY, 0.001f)
        // Focus above center: shift down, clamped inside overflow.
        assertTrue(t.translateY > 0)
        val overflow = (400 * t.scaleY - 400) / 2
        assertTrue(t.translateY <= overflow + 0.01f)
    }

    @Test fun landscapeIntoSquareCropsHorizontally() {
        val t = AvatarCrop.centerCrop(400, 400, 1280, 720)
        assertEquals(1280f / 720f, t.scaleX, 0.001f)
        assertEquals(1f, t.scaleY, 0.001f)
        assertEquals(0f, t.translateY, 0.001f)
    }

    @Test fun sameAspectIsIdentity() {
        val t = AvatarCrop.centerCrop(448, 768, 448, 768)
        assertEquals(1f, t.scaleX, 0.001f)
        assertEquals(1f, t.scaleY, 0.001f)
    }

    @Test fun degenerateSizesAreIdentity() {
        val t = AvatarCrop.centerCrop(0, 0, 448, 768)
        assertEquals(1f, t.scaleX, 0.001f)
    }

    @Test fun presenceTransitions() {
        assertEquals(AvatarPresence.HOME,
            AvatarPresenceMachine.onCallStarted(AvatarPresence.HIDDEN, inApp = true))
        assertEquals(AvatarPresence.CORNER,
            AvatarPresenceMachine.onCallStarted(AvatarPresence.HIDDEN, inApp = false))
        assertEquals(AvatarPresence.CORNER,
            AvatarPresenceMachine.onAppBackgrounded(AvatarPresence.HOME, callLive = true))
        assertEquals(AvatarPresence.HIDDEN,
            AvatarPresenceMachine.onAppBackgrounded(AvatarPresence.HOME, callLive = false))
        assertEquals(AvatarPresence.HIDDEN,
            AvatarPresenceMachine.onIdleTimeout(AvatarPresence.CORNER))
        assertEquals(AvatarPresence.CORNER,
            AvatarPresenceMachine.onWake(AvatarPresence.HIDDEN, inApp = false))
        assertEquals(AvatarPresence.HIDDEN,
            AvatarPresenceMachine.onCallEnded(AvatarPresence.CORNER))
    }

    @Test fun avSyncCompensationBounded() {
        AvSync.audioPipelineMs = 200; AvSync.videoPipelineMs = 40
        AvSync.manualOffsetMs = 0
        assertEquals(160L, AvSync.compensationMs())
        assertEquals(0L, AvSync.perceivedOffsetMs())
        AvSync.audioPipelineMs = 10_000
        assertEquals(AvSync.MAX_COMPENSATION_MS, AvSync.compensationMs())
        AvSync.audioPipelineMs = 0; AvSync.videoPipelineMs = 500
        assertEquals(0L, AvSync.compensationMs()) // never negative delay
    }
}
