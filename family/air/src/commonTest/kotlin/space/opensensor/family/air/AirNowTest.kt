package space.opensensor.family.air

import space.opensensor.data.history.DeviceCapabilities
import space.opensensor.data.protocol.LiveSample
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Which particle sensor a sample is read by on a board that may carry several, the Waveshare V2. */
class AirNowTest {
    private fun read(json: String) = assertNotNull(LiveFixtures.waveshare(json))

    private fun column(json: String) = read(json).airNow?.pm25?.name

    @Test
    fun aBoardWithOnlyASen63cShowsItsOwnPm25() {
        val live = read(SEN63C_ONLY)
        assertTrue(live.airStandsIn)
        assertEquals("sen6x_pm25_ug_m3", live.airNow?.pm25?.name)
        assertEquals("SEN63C", live.thing.datastream("sen6x_pm25_ug_m3")?.sensorName)
        val now = assertIs<NowReading.Reading>(NowReading.of(live))
        assertEquals(7.2, now.primary)
        assertEquals(Pm25Basis.RAW, now.basis, "the EPA correction is fitted on Plantower sensors only")
        // The plain columns are of the PMS5003T, so they stay without a value.
        for (plain in listOf(AirFamily.PM25, AirFamily.PM10, AirFamily.PM1)) assertNull(live.value(plain), plain)
        assertTrue(DeviceCapabilities.from(LiveFixtures.waveshare).showsAirCards(LiveSample.parse(SEN63C_ONLY)))
    }

    @Test
    fun theNowCastOfTheAbsentSensorNeverShowsForTheOther() {
        val now = assertIs<NowReading.Reading>(NowReading.of(read(SEN63C_ONLY), Pm25NowCast(60.0, Pm25Basis.CORRECTED)))
        assertEquals(Averaging.LIVE, now.averaging)
        assertEquals(7.2, now.primary)
    }

    @Test
    fun theLiveChecksFollowTheSensorShown() {
        val above = read("""{"st":0,"pm25":null,"sen":4,"m25":20.0,"m10":8.4,"sps":0}""")
        assertEquals(QcFlags.PM25_ABOVE_PM10, LiveQc().add(above, null))
        assertEquals(QcFlags.NONE, LiveQc().add(read(SEN63C_ONLY), null))
    }

    @Test
    fun aValidSensorStandsInBeforeOneThatIsNotReady() {
        assertEquals("sps30_pm25_ug_m3", column("""{"st":0,"sen":1,"m25":null,"sps":4,"s25":9.3}"""))
        assertEquals("sps30_pm25_ug_m3", column("""{"st":0,"sen":0,"sps":4,"s25":9.3}"""))
        // None is valid, so the first that is there says its own state.
        val warming = assertIs<NowReading.SensorNotReady>(NowReading.of(read("""{"st":0,"sen":1,"m25":null,"sps":0}""")))
        assertEquals("warming", warming.state.cls?.name)
        assertFalse(warming.state.absent)
    }

    @Test
    fun onlyAnAbsentHeadlineSensorGivesWay() {
        for (st in 1..6) assertEquals(AirFamily.PM25, column("""{"st":$st,"pm25":5.5,"sen":4,"m25":7.2}"""), "status $st")
        assertEquals(AirFamily.PM25, column("""{"st":null,"pm25":null,"sen":4,"m25":7.2}"""), "no reading of the status")
    }

    @Test
    fun noSensorAtAllStillSaysSo() {
        val none = read("""{"st":0,"pm25":null,"sen":0,"m25":null,"sps":0,"s25":null}""")
        assertFalse(none.airStandsIn)
        assertTrue(assertIs<NowReading.SensorNotReady>(NowReading.of(none)).state.absent)
        assertFalse(DeviceCapabilities.from(LiveFixtures.waveshare).showsAirCards(none.sample))
    }

    private companion object {
        const val SEN63C_ONLY = """{"st":0,"pm25":null,"sen":4,"m1":6.1,"m25":7.2,"m4":7.9,"m10":8.4,"co2":612,"sps":0,"s25":null}"""
    }
}
