package ai.muse.gadgeteverywhere

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 16: keyframe detection gates the drop-to-keyframe policy. */
class AvatarFramePolicyTest {
    private fun annexB(nal: Int) = byteArrayOf(0, 0, 0, 1, nal.toByte(), 0x11, 0x22)
    @Test fun idrIsKey() = assertTrue(AvatarRenderer.isKeyUnit(annexB(0x65)))
    @Test fun spsIsKey() = assertTrue(AvatarRenderer.isKeyUnit(annexB(0x67)))
    @Test fun pFrameIsNotKey() = assertFalse(AvatarRenderer.isKeyUnit(annexB(0x41)))
    @Test fun garbageIsNotKey() = assertFalse(
        AvatarRenderer.isKeyUnit(byteArrayOf(1, 2, 3, 4, 5)))
}
