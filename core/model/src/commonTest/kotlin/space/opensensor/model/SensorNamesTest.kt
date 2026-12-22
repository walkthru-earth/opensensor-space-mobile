package space.opensensor.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Boards whose sensors measure one quantity more than once, over the bundled firmware templates. */
class SensorNamesTest {
    private val waveshare = BundledCatalog.templates.single { it.id == "waveshare-sim7670g-telemetry-v7" }
    private val thing = Thing.join("w", waveshare)
    private val pm25 = "http://vocab.nerc.ac.uk/collection/P07/current/YUDG9DXK/"

    @Test
    fun onePropertyFromThreeSensorsStaysThreeColumns() {
        val columns = waveshare.datastreams.filter { it.property?.id == pm25 }
        assertEquals(listOf("pms5003t", "sen63c", "sps30"), columns.map { it.sensor?.procedure })
        columns.forEach { assertEquals(it, waveshare.datastreamOf(pm25, it.sensor?.procedure)) }
        assertNull(waveshare.datastreamOf(pm25, "other"))
        assertNull(waveshare.datastreamOf(pm25, null))
    }

    @Test
    fun everyColumnOfASharedPropertyNamesItsSensorInEveryLanguage() {
        val shared = waveshare.datastreams.filter { it.role == Role.PHYSICAL_MEASUREMENT }.groupBy { it.property?.id }
            .values.filter { list -> list.map { it.sensor?.procedure }.toSet().size > 1 }
        assertTrue(shared.size >= 10)
        for (group in shared) {
            // French has no title, so it falls back to English.
            for (language in listOf("en", "ar", "fr")) {
                val labels = group.map { assertNotNull(thing.datastream(it.name)).label(language) }
                assertEquals(labels.size, labels.toSet().size, "$labels")
                group.zip(labels).forEach { (ds, label) -> assertTrue(ds.sensor!!.procedure.uppercase() in label, label) }
            }
        }
        val label = thing.datastream("pm25_mass_ug_m3")!!.labels
        assertEquals("SEN63C PM2.5 mass concentration", label.get("en"))
        assertEquals(label.get("en"), label.get("fr"))
    }

    @Test
    fun theOtherQuantitiesAndTheStatusOfSuchASensorNameItToo() {
        assertEquals("Carbon dioxide · SEN63C", thing.datastream("co2_ppm")!!.label("en"))
        assertEquals("ثاني أكسيد الكربون · SEN63C", thing.datastream("co2_ppm")!!.label("ar"))
        assertEquals("Particle sensor status · PMS5003T", thing.datastream("pms_status")!!.label("en"))
        assertNull(thing.datastream("battery_percent")!!.sensorName)
        assertEquals("Battery charge", thing.datastream("battery_percent")!!.label("en"))
    }

    @Test
    fun aBoardWithOneSensorPerQuantityNamesNone() {
        BundledCatalog.templates.filter { it != waveshare }.forEach { template ->
            assertEquals(emptyMap(), AppProfile.derive(template).sensors, template.id)
        }
    }

    @Test
    fun theHeadlineAndTheClimateStayTheFirstSensor() {
        assertEquals("pm25_atmospheric_ug_m3", thing.primary?.name)
        assertEquals("ambient_temperature_c", thing.live.temperature?.name)
        assertEquals("relative_humidity_percent", thing.live.humidity?.name)
    }

    @Test
    fun liveHumidityComesFromTheSensorOfTheTemperature() {
        // Both humidities have a LIVE key here, the other sensor's first.
        val other = waveshare.datastream("sen6x_humidity_percent")!!.copy(liveKey = "rh2")
        val board = waveshare.copy(
            datastreams = listOf(other) + waveshare.datastreams.filter { it.name != other.name },
            liveKeys = waveshare.liveKeys + (other.name to "rh2"),
        )
        assertEquals("relative_humidity_percent", Thing.join("t", board).live.humidity?.name)
        // Without one of its own sensor the first humidity stands in.
        val single = board.copy(datastreams = board.datastreams.filter { it.name != "relative_humidity_percent" }, liveKeys = board.liveKeys - "relative_humidity_percent")
        assertEquals("sen6x_humidity_percent", Thing.join("t", single).live.humidity?.name)
    }

    @Test
    fun aNameTheBoardTitleDoesNotSpellIsInCapitals() {
        assertEquals("AcMe-1", SensorNames.of("acme-1", "Board with AcMe-1, and more"))
        assertEquals("ACME-1", SensorNames.of("acme-1", null))
        assertEquals("ACME-1 heat", SensorNames.label("ACME-1 heat", "ACME-1"))
        assertEquals("Heat", SensorNames.label("Heat", null))
    }

    @Test
    fun theNewRegistryPropertiesLabelInEnglishWhereArabicIsMissing() {
        val names = listOf(
            "pm0p5_number_concentration",
            "pm1_number_concentration",
            "pm2p5_number_concentration",
            "pm4_number_concentration",
            "pm10_number_concentration",
            "particle_sensor_device_status_flags",
            "typical_particle_size",
        )
        names.forEach { name ->
            val entry = assertNotNull(BundledCatalog.properties["urn:walkthru-earth:property:$name"], name)
            assertEquals(entry.label.get("en"), entry.label.get("ar"), name)
        }
        // Every property of the board is registered.
        waveshare.datastreams.forEach { assertNotNull(BundledCatalog.properties.of(it.property), it.name) }
    }
}
