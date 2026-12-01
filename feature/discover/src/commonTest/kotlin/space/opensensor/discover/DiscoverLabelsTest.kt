package space.opensensor.discover

import space.opensensor.designsystem.pm25LabelRes
import space.opensensor.family.air.AirDiscover
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirProperty
import space.opensensor.family.air.Pm25Basis
import space.opensensor.model.BundledCatalog
import space.opensensor.model.DisplayGroup
import space.opensensor.model.LocalizedText
import space.opensensor.model.PropertyEntry
import space.opensensor.model.PropertyRegistry
import space.opensensor.publicfeed.DiscoverCollection
import space.opensensor.publicfeed.FeedProperty
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * #92, #145 and #350. The public feed has no humidity, so its PM2.5 is always labelled raw. Every
 * other property the Collection ties to a registry entry takes the registry's words in English and
 * Arabic, and only a property the registry does not list keeps the feed label.
 */
class DiscoverLabelsTest {
    init {
        AirFamily.install()
    }

    private fun described(id: String, label: String, category: String = "Air") =
        DiscoverCollection.BUNDLED.describe(listOf(FeedProperty(id, label, "u", category))).single()

    private val pm25 = described("pm25", "PM2.5")
    private val unknown = FeedProperty("radon", "Radon", "Bq/m³", "Air")

    private fun label(property: FeedProperty, language: String = "en") = shownLabel(property, language) { it.key }

    @Test
    fun theFeedPm25IsLabelledRaw() {
        assertEquals(pm25LabelRes(Pm25Basis.RAW), shownLabelRes(pm25))
    }

    @Test
    fun theFeedIdPm25IsRawOnlyWhenTheCollectionNamesNoProperty() {
        assertEquals(pm25LabelRes(Pm25Basis.RAW), shownLabelRes(FeedProperty("pm25", "PM2.5", "µg/m³", "Air")))
        val other = FeedProperty("pm25", "Other", "u", "Air", property = AirProperty.PM10)
        assertNull(shownLabelRes(other))
        assertEquals("PM10", label(other))
    }

    @Test
    fun theBundledCollectionTiesEachKnownFeedIdToItsProperty() {
        assertEquals(AirProperty.PM10, described("pm10", "PM10").property)
        assertEquals(AirProperty.PARTICLE_COUNTS.first(), described("um003", "um003").property)
        assertEquals(AirProperty.PARTICLE_COUNTS.last(), described("um100", "um100").property)
        assertEquals(AirProperty.RELATIVE_HUMIDITY, described("humidity", "Humidity").property)
        assertEquals(AirProperty.AIR_PRESSURE, described("pressure", "Pressure").property)
        assertEquals(AirProperty.NITROGEN_DIOXIDE, described("no2", "NO2").property)
    }

    @Test
    fun aRegistryPropertyTakesTheShortLabelInItsLanguage() {
        assertEquals("PM10", label(described("pm10", "Feed pm10")))
        assertEquals("Temperature", label(described("temperature", "Feed temperature", "Weather")))
        assertEquals("درجة الحرارة", label(described("temperature", "Feed temperature", "Weather"), "ar"))
        assertEquals("الرطوبة", label(described("humidity", "Feed humidity", "Weather"), "ar"))
        assertEquals("CO₂", label(described("co2", "Feed co2")))
        assertEquals(">0.3 µm", label(described("um003", "Feed um003")))
    }

    @Test
    fun withoutAShortLabelInTheLanguageTheRegistryLabelShows() {
        val registry = PropertyRegistry(
            listOf(
                PropertyEntry(
                    uri = AirProperty.AIR_TEMPERATURE,
                    label = LocalizedText(mapOf("en" to "Air temperature", "ar" to "درجة حرارة الهواء")),
                    shortLabel = LocalizedText(mapOf("en" to "Temperature")),
                    definition = LocalizedText(mapOf("en" to "Air temperature.")),
                    group = DisplayGroup.CLIMATE,
                    decimals = 1,
                ),
            ),
        )
        val temperature = described("temperature", "Feed temperature", "Weather")
        assertEquals("Temperature", shownLabel(temperature, "en", registry) { it.key })
        assertEquals("درجة حرارة الهواء", shownLabel(temperature, "ar", registry) { it.key })
    }

    @Test
    fun everyKnownFeedIdTakesTheRegistryWordsInEnglishAndArabic() {
        for ((id, uri) in AirDiscover.PROPERTIES - "pm25") {
            val property = described(id, "Feed $id")
            val entry = assertNotNull(BundledCatalog.properties[uri], id)
            assertNull(shownLabelRes(property), id)
            for (language in listOf("en", "ar")) {
                val words = entry.shortLabel?.byLanguage?.get(language) ?: entry.label.byLanguage[language]
                assertNotNull(words, "$id has no registry label in $language")
                assertEquals(words, shownLabel(property, language) { error("$id resolves an app string") }, "$id in $language")
            }
        }
    }

    @Test
    fun pressureNo2AndTheCountBinsAreNamedByTheRegistry() {
        assertEquals("Pressure", label(described("pressure", "Feed pressure", "Weather")))
        assertEquals("الضغط", label(described("pressure", "Feed pressure", "Weather"), "ar"))
        assertEquals("NO₂", label(described("no2", "Feed no2"), "ar"))
        assertEquals("أكبر من 0.3 µm", label(described("um003", "Feed um003"), "ar"))
        assertEquals(">10 µm", label(described("um100", "Feed um100")))
    }

    @Test
    fun aCollectionTitleShowsForAPropertyTheRegistryDoesNotList() {
        // The Collection's column title arrives as the property label.
        val soil = FeedProperty("soil_moisture", "Soil moisture", "m³/m³", "Soil")
        assertNull(shownLabelRes(soil))
        assertEquals("Soil moisture", shownLabel(soil, "en") { error("an unknown id resolves no string") })
        val unlisted = FeedProperty("lux", "Light", "lx", "Weather", property = "urn:example:property:not_in_registry")
        assertEquals("Light", shownLabel(unlisted, "en") { error("an unlisted property resolves no string") })
    }

    @Test
    fun anUnknownIdKeepsTheFeedLabel() {
        assertNull(shownLabelRes(unknown))
        assertEquals("Radon", shownLabel(unknown, "ar") { error("an unknown id resolves no string") })
        assertEquals("Peat", shownCategory("Peat") { error("an unknown category resolves no string") })
    }

    @Test
    fun aKnownCategoryUsesTheAppString() {
        assertEquals("discover_category_weather", shownCategory("Weather") { it.key })
    }
}
