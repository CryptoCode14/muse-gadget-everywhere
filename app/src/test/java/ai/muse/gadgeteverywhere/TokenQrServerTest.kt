package ai.muse.gadgeteverywhere

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TokenQrServerTest {
    @Test fun parsesTokenField() {
        assertEquals("mgst_abc", TokenQrServer.parseToken("token=mgst_abc"))
        assertEquals("mgst_a b", TokenQrServer.parseToken("x=1&token=mgst_a+b"))
    }
    @Test fun rejectsMissingOrEmpty() {
        assertNull(TokenQrServer.parseToken("x=1"))
        assertNull(TokenQrServer.parseToken("token="))
        assertNull(TokenQrServer.parseToken(""))
    }
}
