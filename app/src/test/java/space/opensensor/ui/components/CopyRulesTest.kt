package space.opensensor.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import space.opensensor.data.history.DeviceCapabilities
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.LiveSample
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.NowReading
import space.opensensor.family.air.airNow
import space.opensensor.model.BundledCatalog
import space.opensensor.publicfeed.DiscoverCollection
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Words that come from the registry or the air family rather than a catalogue. They need the
 * bundled registry and `:family:air`, which `:ui:strings` does not see. The copy rules, repeated
 * keys and repeated words of every catalogue are checked by `:ui:strings` CopyLintTest.
 */
class CopyRulesTest {
    init {
        AirFamily.install()
    }

    /** The repository root, whether Gradle runs this from `app/` or from the root. */
    private val root: File = listOf(File(".."), File(".")).first { File(it, "settings.gradle.kts").isFile }

    /**
     * The Compose resource catalogues shared with iOS (`feature/<name>` and `ui/<name>`
     * `src/commonMain/composeResources`), by module name.
     */
    private fun sharedStrings(folder: String = "values"): Map<String, Map<String, String>> =
        listOf("feature", "ui").flatMap { File(root, it).listFiles().orEmpty().toList() }.sortedBy { it.name }.mapNotNull { module ->
            val file = File(module, "src/commonMain/composeResources/$folder/strings.xml")
            if (file.isFile) module.name to parse(file) else null
        }.toMap()

    private fun parse(file: File): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val out = LinkedHashMap<String, String>()
        val strings = doc.getElementsByTagName("string")
        for (i in 0 until strings.length) {
            val e = strings.item(i) as Element
            out[e.getAttribute("name")] = e.textContent
        }
        val plurals = doc.getElementsByTagName("plurals")
        for (i in 0 until plurals.length) {
            val p = plurals.item(i) as Element
            val items = p.getElementsByTagName("item")
            for (j in 0 until items.length) {
                val item = items.item(j) as Element
                out[p.getAttribute("name") + "/" + item.getAttribute("quantity")] = item.textContent
            }
        }
        return out
    }

    /**
     * Discover names WHO steps from the registry's WHO scales, which the PM columns of the bundled
     * Collection name, so the app keeps no copy of their words. Each step is named in English and Arabic.
     */
    @Test
    fun `Discover names WHO steps from the registry scales`() {
        for (id in listOf("pm25", "pm10")) {
            val scale = checkNotNull(DiscoverCollection.BUNDLED.scale(id)) { "$id has no bundled scale" }
            assertEquals(id, BundledCatalog.scales["who-2021-$id"], scale)
            for (lang in listOf("en", "ar")) {
                assertTrue("$id $lang", scale.steps.all { it.label.byLanguage[lang]?.isNotBlank() == true })
            }
        }
    }

    @Test
    fun `Today owns the sensor state hints`() {
        // Today (`:feature:today`) owns the hints on both apps, keyed by the class name of the state.
        val waveshare = DeviceInfo(dict = "af5cb12e6541840adcf96908b8c48766f564d10306617aa93329a6cb86492b1c")
        val today = sharedStrings().getValue("today")
        for ((code, key) in listOf(0 to "pms_absent_hint", 1 to "pms_warming_hint", 2 to "pms_stale_hint", 3 to "pms_error_hint", 5 to "pms_mismatch_hint", 6 to "pms_sleeping_hint", 9 to "pms_other_hint")) {
            val sample = LiveSample.parse("""{"st":$code}""")
            val state = NowReading.of(DeviceCapabilities.from(waveshare).reading(sample)) as NowReading.SensorNotReady
            assertEquals("pms $code", today.getValue(key), state.hint)
        }
    }

    @Test
    fun `Today names the sensor that is there in English and Arabic`() {
        // A Waveshare V2 whose SEN63C warms up while its PMS5003T is not fitted.
        val waveshare = DeviceInfo(dict = "af5cb12e6541840adcf96908b8c48766f564d10306617aa93329a6cb86492b1c")
        val reading = DeviceCapabilities.from(waveshare).reading(LiveSample.parse("""{"st":0,"pm25":null,"sen":1,"m25":null,"sps":0}"""))
        val state = NowReading.of(reading) as NowReading.SensorNotReady
        val sensor = reading?.airNow?.let { reading.thing.datastream(it.pm25.name)?.sensorName }
        val english = sharedStrings().getValue("today")
        val arabic = sharedStrings("values-ar").getValue("today")
        assertEquals(english.getValue("pms_warming_hint"), state.hint)
        assertEquals("Sensor SEN63C", english.getValue("now_sensor_name").format(sensor))
        assertEquals("المستشعر SEN63C", arabic.getValue("now_sensor_name").format(sensor))
    }
}
