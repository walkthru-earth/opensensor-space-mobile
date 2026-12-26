package space.opensensor.discover

import org.w3c.dom.Element
import space.opensensor.family.air.AirFamily
import space.opensensor.model.BundledCatalog
import space.opensensor.publicfeed.DiscoverCollection
import space.opensensor.publicfeed.FeedProperty
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * #145 and #350. Discover names the feed properties it knows in the app's language from the
 * registry, and PM2.5 raw and the categories from the English and Arabic catalogues read here.
 * Only an unknown id shows the feed manifest's English label.
 */
class DiscoverLabelsLocaleTest {
    init {
        AirFamily.install()
    }

    private fun catalogue(path: String): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(path))
        val nodes = doc.getElementsByTagName("string")
        return (0 until nodes.length).map { nodes.item(it) as Element }.associate { it.getAttribute("name") to it.textContent }
    }

    /** Discover's own strings plus the design system's, where PM2.5 raw lives. */
    private fun strings(folder: String) =
        catalogue("src/commonMain/composeResources/$folder/strings.xml") + catalogue("../../ui/designsystem/src/commonMain/composeResources/$folder/strings.xml")

    private val en = strings("values")
    private val ar = strings("values-ar")

    private fun label(property: FeedProperty, language: Map<String, String>) =
        shownLabel(property, if (language === ar) "ar" else "en") { language.getValue(it.key) }

    private fun described(p: FeedProperty) = DiscoverCollection.BUNDLED.describe(listOf(p)).single()

    private val temperature = described(FeedProperty("temperature", "Temperature", "°C", "Weather"))
    private val humidity = described(FeedProperty("humidity", "Humidity", "%", "Weather"))
    private val pressure = described(FeedProperty("pressure", "Pressure", "hPa", "Weather"))
    private val pm25 = described(FeedProperty("pm25", "PM2.5", "µg/m³", "Air"))
    private val unknown = FeedProperty("radon", "Radon", "Bq/m³", "Air")

    @Test
    fun aKnownIdIsNamedInEnglish() {
        assertEquals("Temperature", label(temperature, en))
        assertEquals("Humidity", label(humidity, en))
        assertEquals("PM2.5 raw", label(pm25, en))
        assertEquals("Pressure", label(pressure, en))
        assertEquals("Weather", shownCategory("Weather") { en.getValue(it.key) })
    }

    @Test
    fun aKnownIdIsNamedInArabic() {
        assertEquals("درجة الحرارة", label(temperature, ar))
        assertEquals("الرطوبة", label(humidity, ar))
        assertEquals("PM2.5 خام", label(pm25, ar))
        assertEquals("الضغط", label(pressure, ar))
        assertEquals("الطقس", shownCategory("Weather") { ar.getValue(it.key) })
        assertEquals("الهواء", shownCategory("Air") { ar.getValue(it.key) })
    }

    /** The air family names its corrected PM2.5 in the words the screens show, in both languages. */
    @Test
    fun theFamilyLabelIsTheOneTheScreensShow() {
        val label = BundledCatalog.templates.flatMap(AirFamily::derive).first().label
        assertEquals(en.getValue("pm25_corrected"), label.get("en"))
        assertEquals(ar.getValue("pm25_corrected"), label.get("ar"))
    }

    @Test
    fun discoverKeepsNoPropertyNameOfItsOwn() {
        // A property name lives in the registry (#350), so a Discover string for one would shadow it.
        assertEquals(emptyList(), (en.keys + ar.keys).filter { it.startsWith("discover_property_") })
    }

    @Test
    fun everyCategoryOfTheFeedHasAnAppStringInEnglishAndArabic() {
        // The committed copy of the OpenAQ aggregates manifest carries the live feed's dictionary.
        val manifest = File("../../core/publicfeed/src/commonTest/fixtures/openaq-aggregates/manifest.json").readText()
        val categories = Regex("\"category\"\\s*:\\s*\"([^\"]+)\"").findAll(manifest).map { it.groupValues[1] }.toSet()
        assertEquals(setOf("Air", "Weather"), categories)
        for (category in categories) {
            for (language in listOf(en, ar)) assertTrue(shownCategory(category) { language.getValue(it.key) }.isNotBlank(), category)
            assertNotEquals(category, shownCategory(category) { ar.getValue(it.key) }, "$category is translated")
        }
    }

    @Test
    fun everyLineAboutTheFeedCarriesItsDataDay() {
        // The kept copy's age alone would make months old readings look hours old. The day comes first.
        for (language in listOf(en, ar)) {
            for (key in listOf("discover_real_data_to", "discover_data_to", "discover_sources_public")) assertTrue("%1\$s" in language.getValue(key), key)
            for (key in listOf("discover_real_cached", "discover_sources_public_cached")) {
                assertTrue(language.getValue(key).indexOf("%1\$s") in 0 until language.getValue(key).indexOf("%2\$s"), key)
            }
            assertTrue("%3\$d" in language.getValue("discover_day_month_year"))
        }
        assertEquals("OpenAQ, data to %1\$s, cached %2\$s", en["discover_real_cached"])
        assertEquals("OpenAQ، بيانات حتى %1\$s، محفوظة %2\$s", ar["discover_real_cached"])
    }

    @Test
    fun onlyTheNearLineSaysNearYou() {
        assertEquals(listOf("discover_first_run_near"), en.filterValues { "near you" in it.lowercase() }.keys.toList())
        assertEquals(listOf("discover_first_run_near"), ar.filterValues { "القريبة منك" in it }.keys.toList())
        for (language in listOf(en, ar)) for (key in listOf("discover_covers", "discover_covers_more")) assertTrue("%1\$s" in language.getValue(key))
    }

    @Test
    fun noStringOffersSampleData() {
        val copy = listOf("values", "values-ar").flatMap { folder -> catalogue("src/commonMain/composeResources/$folder/strings.xml").entries }
        assertEquals(emptyList(), copy.filter { "sample" in it.key || "sample" in it.value.lowercase() || "تجريبي" in it.value }.map { it.key })
    }

    @Test
    fun theArabicPublicOffLineIsTheTextTheFontScaleTestRenders() {
        // PeekFontScaleTest renders this text on the iOS simulator, which cannot pick the catalogue's locale.
        assertEquals("المستشعرات العامة متوقفة، لذا لا تستخدم الخريطة الإنترنت", ar.getValue("discover_public_off"))
        assertEquals("تشغيل المستشعرات العامة", ar.getValue("discover_public_turn_on"))
    }

    @Test
    fun theArabicChartTitleIsTheTextTheFontScaleTestRenders() {
        val words = listOf("pm25_raw", "discover_avg", "discover_window_latest_day", "discover_min", "discover_max").map { ar.getValue(it) }
        assertEquals(listOf("PM2.5 خام", "متوسط", "آخر يوم", "أدنى", "أعلى"), words)
    }

    @Test
    fun theArabicTimeWindowNamesAreTheTextTheStopTestRenders() {
        // MapOverlayLayoutTest renders these in the time pill.
        val names = listOf("short_hour", "short_day", "short_week", "short_latest_day").map { ar.getValue("discover_window_$it") }
        assertEquals(listOf("1 س", "24 س", "7 أيام", "يوم"), names)
    }

    @Test
    fun anUnknownIdFallsBackToTheFeedLabelInEveryLanguage() {
        assertEquals("Radon", label(unknown, en))
        assertEquals("Radon", label(unknown, ar))
        assertEquals("Peat", shownCategory("Peat") { ar.getValue(it.key) })
    }
}
