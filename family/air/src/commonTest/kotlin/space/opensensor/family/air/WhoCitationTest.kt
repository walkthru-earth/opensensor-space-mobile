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
            assertTrue(scale.hasWhoLine, scale.id)
        }
    }

    @Test
    fun anotherWhoScaleCitesWhoWithoutMoods() {
        val other = WhoGuidelines.PM25.copy(id = "who-2021-no2", edges = listOf(25.0, 50.0, 120.0, 200.0, 400.0))
        assertTrue(other.citesWho)
        assertFalse(other.hasMoods)
        assertFalse(other.hasWhoLine)
        assertTrue(other.copy(source = "https://iris.who.int/handle/10665/345329").citesWho)
    }

    @Test
    fun theLineIsOfWhoOnlyWhereTheGuidelineIs() {
        for (scale in WhoGuidelines.all) {
            assertTrue(scale.copy(guideline = null).hasWhoLine, "the first edge of ${scale.id} is the guideline")
            val other = scale.copy(guideline = scale.edges[1])
            assertTrue(other.hasMoods, scale.id)
            assertFalse(other.hasWhoLine, scale.id)
        }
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
