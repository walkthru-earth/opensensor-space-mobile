package space.opensensor.family.air

import space.opensensor.data.protocol.LiveReading
import space.opensensor.data.protocol.LiveSample
import space.opensensor.model.BoardTemplate
import space.opensensor.model.BundledCatalog
import space.opensensor.model.Thing
import space.opensensor.model.ThingCollection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** Which sensor of a board with several the air family reads. The declared primary names it. */
class DeclaredPrimaryTest {
    init {
        AirFamily.install()
    }

    private val waveshare = assertNotNull(BundledCatalog.template(LiveFixtures.waveshareDict))

    private fun headline(template: BoardTemplate, collection: ThingCollection? = null) = Thing.join("t", template, collection = collection).air?.pm25?.name

    @Test
    fun theDeclaredPrimaryNamesTheSensorAndTemplateOrderOnlyWithoutOne() {
        assertEquals("pm25_atmospheric_ug_m3", headline(waveshare))
        assertEquals("sps30_pm25_mass_ug_m3", headline(waveshare.copy(primary = "sps30_pm25_mass_ug_m3")))
        // A primary of another quantity still names its sensor.
        assertEquals("pm25_mass_ug_m3", headline(waveshare.copy(primary = "co2_ppm")))
        // A column no particle sensor measures names none.
        assertEquals("pm25_atmospheric_ug_m3", headline(waveshare.copy(primary = "battery_percent")))
    }

    @Test
    fun theCheckAndTheCorrectionStayWithTheirSensorWhateverThePrimary() {
        val sps = waveshare.copy(primary = "sps30_pm25_mass_ug_m3")
        assertEquals(AirFamily.rowChecks(waveshare), AirFamily.rowChecks(sps))
        assertEquals(AirFamily.derive(waveshare).map { it.viewOf }, AirFamily.derive(sps).map { it.viewOf })
        assertEquals(listOf("pm25_atmospheric_ug_m3"), AirFamily.derive(sps).map { it.viewOf })
    }

    @Test
    fun theLiveFlagsAreThoseOfTheHeadlineSensorsModel() {
        val live = LiveSample.parse("""{"seq":1,"mono":10000000,"pms":4,"pm25":40.0,"pm10":20.0,"rh":95.0,"sen":4,"m25":12.0,"m10":8.0,"sps":4,"s25":9.0}""")
        fun flags(template: BoardTemplate) = LiveQc().add(LiveReading(live, Thing.join("t", template)), null)
        assertEquals(QcFlags.PM25_ABOVE_PM10 or QcFlags.HIGH_HUMIDITY, flags(waveshare))
        // The SEN63C by its own rules. Its humidity has no LIVE key here, and it takes no other sensor's.
        assertEquals(QcFlags.PM25_ABOVE_PM10, flags(waveshare.copy(primary = "pm25_mass_ug_m3")))
        assertEquals(QcFlags.NONE, flags(waveshare.copy(primary = "sps30_pm25_mass_ug_m3")))
        // A model without rules has no flag, though its values are the same.
        val unknown = waveshare.copy(datastreams = waveshare.datastreams.map { ds -> ds.sensor?.let { ds.copy(sensor = it.copy(procedure = "other")) } ?: ds })
        assertEquals(QcFlags.NONE, flags(unknown))
    }
}
