package ai.muse.gadgeteverywhere
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
class UiTokensTest {
    @Test fun foundationFloorsHold() {
        assertTrue(Ui.TYPE_BODY_SP >= 18f)
        assertTrue(Ui.TYPE_BUTTON_SP >= 18f)
        assertTrue(Ui.BUTTON_MIN_HEIGHT_DP >= 56)
        assertTrue(Ui.ROW_GAP_DP >= 16)
        assertTrue(Ui.FOCUS_SCALE in 1.02f..1.08f)
        assertTrue(Ui.MOTION_FOCUS_MS in 150..200)
        assertTrue(Ui.MOTION_PAGE_MS <= 250)
        assertEquals(12, Ui.BUTTON_RADIUS_DP)
        assertEquals(16, Ui.CARD_RADIUS_DP)
    }
}
