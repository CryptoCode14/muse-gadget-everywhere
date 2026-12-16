package ai.muse.gadgeteverywhere

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 18 session state machine + latency math (pure logic). */
class SessionStateTest {
    @Test fun wakeOnHomeStaysHome() {
        assertEquals(SessionLogic.Mode.HOME,
            SessionLogic.nextMode(SessionLogic.Mode.IDLE, homeVisible = true))
    }
    @Test fun wakeOverShowGoesCorner() {
        assertEquals(SessionLogic.Mode.CORNER,
            SessionLogic.nextMode(SessionLogic.Mode.IDLE, homeVisible = false))
    }
    @Test fun activeSessionNeverSwitchesSurface() {
        assertEquals(SessionLogic.Mode.CORNER,
            SessionLogic.nextMode(SessionLogic.Mode.CORNER, homeVisible = true))
        assertEquals(SessionLogic.Mode.HOME,
            SessionLogic.nextMode(SessionLogic.Mode.HOME, homeVisible = false))
    }
    @Test fun latencyMath() {
        assertEquals(2400L, SessionLogic.wakeToLiveMs(1000, 3400))
        assertEquals(-1L, SessionLogic.wakeToLiveMs(0, 3400))
        assertEquals(-1L, SessionLogic.wakeToLiveMs(5000, 3400))
    }
    @Test fun cornerFadesOnlyAfterActing() {
        // No command yet: stay. Command done 7s ago: fade.
        assertFalse(SessionLogic.shouldFadeCorner(
            SessionLogic.Mode.CORNER, "live", 0, 100_000))
        assertFalse(SessionLogic.shouldFadeCorner(
            SessionLogic.Mode.CORNER, "live", 97_000, 100_000))
        assertTrue(SessionLogic.shouldFadeCorner(
            SessionLogic.Mode.CORNER, "live", 90_000, 100_000))
        // Home never auto-fades; connecting corner never fades.
        assertFalse(SessionLogic.shouldFadeCorner(
            SessionLogic.Mode.HOME, "live", 90_000, 100_000))
        assertFalse(SessionLogic.shouldFadeCorner(
            SessionLogic.Mode.CORNER, "connecting", 90_000, 100_000))
    }
}
