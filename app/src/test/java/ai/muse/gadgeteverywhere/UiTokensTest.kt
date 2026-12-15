package ai.muse.gadgeteverywhere
import org.junit.Assert.assertTrue
import org.junit.Test
class UiTokensTest {
    @Test fun tvFloorsHold() {
        assertTrue(Ui.TYPE_CAPTION_SP >= 13f)
        assertTrue(Ui.BUTTON_MIN_HEIGHT_DP >= 44)
        assertTrue(Ui.ROW_GAP_DP >= 12)
        assertTrue(Ui.FOCUS_SCALE in 1.02f..1.08f)
        assertTrue(Ui.MOTION_PAGE_MS <= 250)
    }
}
