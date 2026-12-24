package space.opensensor.family.registry

import space.opensensor.family.air.WhoGuidelines
import space.opensensor.family.air.who
import space.opensensor.publicfeed.DiscoverCollection
import space.opensensor.publicfeed.FeedProperty
import space.opensensor.publicfeed.StepScale
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The live Discover Collection lists no column, so its scales are those of the families the app installs. */
class LiveDiscoverScalesTest {
    private val live = DiscoverCollection.parse(File(checkNotNull(System.getProperty("registry.live.collection"))).readText(), "https://example.test/discover")

    private fun described(id: String, unit: String) = live.describe(listOf(FeedProperty(id, id, unit, "Air"))).single()

    @AfterTest
    fun restore() {
        AppFamilies.launch()
    }

    @Test
    fun theScalesOfTheInstalledFamiliesReachTheLiveCollection() {
        AppFamilies.launch(emptyList())
        assertNull(described("pm25", "µg/m³").scale)

        // A second family takes nothing from the first.
        for (families in listOf(AppFamilies.FAMILIES, AppFamilies.FAMILIES + SoilUi)) {
            AppFamilies.launch(families)
            for ((id, guideline) in mapOf("pm25" to WhoGuidelines.PM25, "pm10" to WhoGuidelines.PM10)) {
                val shown = described(id, "µg/m³")
                assertEquals(guideline, StepScale.of(id, assertNotNull(shown.scale, id))?.who, id)
                assertNotNull(shown.property, id)
                assertNull(described(id, "ppm").scale, id)
            }
        }
        // The second family's own column has a property and no scale.
        val soil = described("soil_moisture", "m³/m³")
        assertEquals("https://example.org/property/soil_moisture", soil.property)
        assertNull(soil.scale)
    }
}
