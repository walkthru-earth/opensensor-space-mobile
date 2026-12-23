package space.opensensor.family.air

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WhoCitationTest {
    @Test
    fun theTwoPmScalesCiteWhoAndHaveMoods() {
        for (scale in WhoGuidelines.all) {
            assertTrue(scale.citesWho, scale.id)
            assertTrue(scale.hasMoods, scale.id)
        }
    }

    @Test
    fun anotherWhoScaleCitesWhoWithoutMoods() {
        val other = WhoGuidelines.PM25.copy(id = "who-2021-no2", edges = listOf(25.0, 50.0, 120.0, 200.0, 400.0))
        assertTrue(other.citesWho)
        assertFalse(other.hasMoods)
        assertTrue(other.copy(source = "https://iris.who.int/handle/10665/345329").citesWho)
    }

    @Test
    fun sixStepsOfAnotherSourceAreNeither() {
        for (source in listOf("https://example.org/scale", "https://notwho.int/x", "https://example.org/who.int/x")) {
            val other = WhoGuidelines.PM25.copy(source = source)
            assertFalse(other.citesWho, source)
            assertFalse(other.hasMoods, source)
        }
    }
}
