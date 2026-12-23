package space.opensensor.data.protocol

import space.opensensor.model.BundledCatalog
import space.opensensor.model.Thing
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Contract fixtures from the bundled board templates, not phone captures or hardware verification. */
class LiveReadingTest {
    private fun thing(dict: String): Thing = assertNotNull(BundledCatalog.thing("thing", dict))

    private val cores3 = thing("66a8ddb5c75809db24018273705fbe1a53899818fcebce878d7846e235c80fa6")
    private val waveshare = thing("af5cb12e6541840adcf96908b8c48766f564d10306617aa93329a6cb86492b1c")

    @Test
    fun `CoreS3 reads its board temperature from imu_t and hides the always null t and rh`() {
        val reading = LiveReading(LiveSample.parse("""{"seq":7,"st":4,"pm25":5.5,"imu_t":41.2,"t":null,"rh":null}"""), cores3)
        assertEquals("imu_temperature_c", cores3.live.temperature?.name)
        assertNull(cores3.live.humidity)
        assertEquals(41.2, reading.value("imu_temperature_c")!!, 0.0)
        assertFalse(reading.declares("ambient_temperature_c"))
        assertNull(reading.value("ambient_temperature_c"))
        assertEquals(5.5, reading.value("pm25_ug_m3")!!, 0.0)
        assertEquals(4, reading.code("sensor_status"))
    }

    @Test
    fun `Waveshare reads air temperature from t and humidity from rh`() {
        val reading = LiveReading(LiveSample.parse("""{"st":4,"t":23.7,"rh":58.1,"bstate":2}"""), waveshare)
        assertEquals("ambient_temperature_c", waveshare.live.temperature?.name)
        assertEquals("relative_humidity_percent", waveshare.live.humidity?.name)
        assertEquals(23.7, reading.value("ambient_temperature_c")!!, 0.0)
        assertEquals(58.1, reading.value("relative_humidity_percent")!!, 0.0)
        assertFalse(reading.declares("imu_temperature_c"), "Waveshare has no board temperature")
    }

    @Test
    fun `three sensors of one quantity stay three values`() {
        val sample = """{"st":4,"pm25":5.5,"sen":4,"m1":3.1,"m25":7.2,"m4":7.9,"m10":8.4,"co2":612,"sps":4,"s25":9.3}"""
        val reading = LiveReading(LiveSample.parse(sample), waveshare)
        assertEquals(5.5, reading.value("pm25_ug_m3")!!, 0.0)
        assertEquals(7.2, reading.value("sen6x_pm25_ug_m3")!!, 0.0)
        assertEquals(9.3, reading.value("sps30_pm25_ug_m3")!!, 0.0)
        assertEquals(612.0, reading.value("co2_ppm")!!, 0.0)
    }

    @Test
    fun `a sensor that is not valid has no reading and leaves the others alone`() {
        // Status 0 missing 1 warming 2 stale 3 sensor error. A stray number never shows as a reading.
        for (status in 0..3) {
            for (stray in listOf("null", "0", "0.0")) {
                val sample = """{"st":4,"pm25":5.5,"sen":$status,"m25":$stray,"co2":$stray,"sps":$status,"s25":$stray}"""
                val reading = LiveReading(LiveSample.parse(sample), waveshare)
                listOf("sen6x_pm25_ug_m3", "co2_ppm", "sps30_pm25_ug_m3").forEach { assertNull(reading.value(it), "$it at $status") }
                assertEquals(5.5, reading.value("pm25_ug_m3")!!, 0.0)
                assertEquals(status, reading.code("sps30_status"))
            }
        }
        // A real zero of a valid sensor is a reading.
        assertEquals(0.0, LiveReading(LiveSample.parse("""{"sps":4,"s25":0.0}"""), waveshare).value("sps30_pm25_ug_m3")!!, 0.0)
        assertNull(LiveReading(LiveSample.parse("""{"sps":null,"s25":0.0}"""), waveshare).value("sps30_pm25_ug_m3"))
    }

    @Test
    fun `CoreS3 light is read only while its light sensor is valid`() {
        fun light(json: String) = LiveReading(LiveSample.parse(json), cores3).value("light_ch0_raw")
        assertEquals(412.0, light("""{"als":412,"lst":3}""")!!, 0.0)
        // Status 0 unavailable 1 not fresh 2 invalid 4 I/O error.
        for (status in listOf("0", "1", "2", "4", "null")) assertNull(light("""{"als":412,"lst":$status}"""), "status $status")
        assertNull(light("""{"als":null,"lst":3}"""))
        // The particle sensor's own status never gates it.
        assertEquals(0.0, light("""{"st":0,"als":0,"lst":3}""")!!, 0.0)
    }

    @Test
    fun `a value that overflows to infinity reads as no reading`() {
        val reading = LiveReading(LiveSample.parse("""{"st":4,"pm25":1e999,"imu_t":-1e999}"""), cores3)
        assertTrue(reading.carries("pm25_ug_m3"))
        assertNull(reading.value("pm25_ug_m3"))
        assertNull(reading.value("imu_temperature_c"))
    }

    @Test
    fun `a value is read only through the key the template declares`() {
        val sample = LiveSample.parse("""{"t":23.0,"imu_t":40.0,"future_key":9}""")
        assertNull(LiveReading(sample, waveshare).value("imu_temperature_c"))
        assertNull(LiveReading(sample, cores3).value("ambient_temperature_c"), "t is never the CoreS3 air temperature")
        assertEquals(40.0, LiveReading(sample, cores3).value("imu_temperature_c")!!, 0.0)
        assertNull(LiveReading(sample, cores3).value("future_key"))
    }

    @Test
    fun `a null key is carried with no reading now and an absent key is not carried`() {
        val reading = LiveReading(LiveSample.parse("""{"st":1,"pm25":null}"""), waveshare)
        assertTrue(reading.carries("pm25_ug_m3"))
        assertNull(reading.value("pm25_ug_m3"))
        assertFalse(reading.carries("relative_humidity_percent"))
        assertTrue(reading.declares("relative_humidity_percent"))
        assertEquals(1, reading.code("sensor_status"))
    }

    @Test
    fun `an overflow sample reads every column as no reading now`() {
        val reading = LiveReading(LiveSample.parse("""{"seq":null,"st":null,"pm25":null,"t":null,"rh":null}"""), waveshare)
        assertTrue(reading.sample.overflow)
        assertNull(reading.code("sensor_status"))
        assertNull(reading.value("pm25_ug_m3"))
        assertNull(reading.value("ambient_temperature_c"))
    }

    @Test
    fun `utc is read through the template LIVE key as microseconds since the epoch`() {
        // The firmware contract example. Read as nanoseconds it would land in January 1970.
        val sample = LiveSample.parse("""{"seq":15021,"utc":1757990410000000,"st":4}""")
        listOf(cores3, waveshare).forEach { thing ->
            val reading = LiveReading(sample, thing)
            assertTrue(reading.declares(LiveReading.EVENT_TIME_UTC_US))
            assertEquals(1757990410000000.0, reading.value(LiveReading.EVENT_TIME_UTC_US)!!, 0.0)
            assertEquals("2025-09-16T02:40:10Z", reading.utc.toString())
        }
        assertEquals("2026-11-19T06:30:00.123456Z", LiveReading(LiveSample.parse("""{"utc":1795069800123456}"""), cores3).utc.toString())
        assertEquals("1969-12-31T23:59:59.999999Z", LiveReading(LiveSample.parse("""{"utc":-1}"""), cores3).utc.toString())
    }

    @Test
    fun `an unsynchronized or fractional utc has no instant`() {
        assertNull(LiveReading(LiveSample.parse("""{"utc":null,"st":4}"""), cores3).utc)
        assertNull(LiveReading(LiveSample.parse("""{"st":4}"""), cores3).utc)
        assertNull(LiveReading(LiveSample.parse("""{"utc":1.5}"""), cores3).utc)
    }

    @Test
    fun `an unknown dictionary has no thing and so no LIVE reading`() {
        assertNull(BundledCatalog.thing("thing", "0".repeat(64)))
        assertNull(LiveReading.of(LiveSample.parse("""{"pm25":3}"""), null))
        assertNull(LiveReading.of(null, cores3))
    }
}
