package ai.muse.gadgeteverywhere

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 18 session state machine + latency math (pure logic). */
class SessionStateTest {
    @Test fun wakeOnHomeStaysHome() {
        assertEquals(AssistantSession.Mode.HOME,
            AssistantSession.nextMode(AssistantSession.Mode.IDLE, homeVisible = true))
    }
    @Test fun wakeOverShowGoesCorner() {
        assertEquals(AssistantSession.Mode.CORNER,
            AssistantSession.nextMode(AssistantSession.Mode.IDLE, homeVisible = false))
    }
    @Test fun activeSessionNeverSwitchesSurface() {
        assertEquals(AssistantSession.Mode.CORNER,
            AssistantSession.nextMode(AssistantSession.Mode.CORNER, homeVisible = true))
        assertEquals(AssistantSession.Mode.HOME,
            AssistantSession.nextMode(AssistantSession.Mode.HOME, homeVisible = false))
    }
    @Test fun latencyMath() {
        assertEquals(2400L, AssistantSession.wakeToLiveMs(1000, 3400))
        assertEquals(-1L, AssistantSession.wakeToLiveMs(0, 3400))
        assertEquals(-1L, AssistantSession.wakeToLiveMs(5000, 3400))
    }
    @Test fun cornerFadesOnlyAfterActing() {
        // No command yet: stay. Command done 7s ago: fade.
        assertFalse(AssistantSession.shouldFadeCorner(
            AssistantSession.Mode.CORNER, "live", 0, 100_000))
        assertFalse(AssistantSession.shouldFadeCorner(
            AssistantSession.Mode.CORNER, "live", 97_000, 100_000))
        assertTrue(AssistantSession.shouldFadeCorner(
            AssistantSession.Mode.CORNER, "live", 90_000, 100_000))
        // Home never auto-fades; connecting corner never fades.
        assertFalse(AssistantSession.shouldFadeCorner(
            AssistantSession.Mode.HOME, "live", 90_000, 100_000))
        assertFalse(AssistantSession.shouldFadeCorner(
            AssistantSession.Mode.CORNER, "connecting", 90_000, 100_000))
    }
}
