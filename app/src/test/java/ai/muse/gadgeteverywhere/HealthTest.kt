package ai.muse.gadgeteverywhere
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
class HealthTest {
    @Test fun scoreBounds() {
        assertEquals(100, Health.score(true,true,true,true,true,true,50,false))
        assertEquals(0, Health.score(false,false,false,false,false,false,0,true))
        assertTrue(Health.score(true,true,false,false,false,false,10,false) in 45..70)
    }
    @Test fun backupStripsSecrets() {
        assertEquals(listOf("avatar_corner"), Health.filterSecrets(
            listOf("ha_token","mqtt_password","developer","avatar_corner")))
    }
}
