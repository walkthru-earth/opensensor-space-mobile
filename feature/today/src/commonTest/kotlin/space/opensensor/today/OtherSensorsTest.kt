package space.opensensor.today

import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.LiveSample
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.NowReading
import space.opensensor.family.air.air
import space.opensensor.model.BundledCatalog
import space.opensensor.model.Thing
import space.opensensor.settings.DetailLevel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The sensors beside the headline one, over the bundled Waveshare template (firmware #292). */
class OtherSensorsTest {
    init {
        AirFamily.install()
    }

    private fun state(id: String, live: String, level: DetailLevel = DetailLevel.DETAILED): TodayUiState {
        val template = BundledCatalog.templates.single { it.id == id }
        return TodayUiState(TodaySnapshot(info = DeviceInfo(proto = 3, schema = id, dict = template.dict), live = LiveSample.parse(live)), level)
    }

    private fun waveshare(live: String, level: DetailLevel = DetailLevel.DETAILED) = state("waveshare-sim7670g-telemetry-v8", live, level)

    @Test
    fun eachOtherSensorListsItsOwnLiveColumns() {
        val sensors = waveshare("{}").otherSensors
        assertEquals(listOf("SEN63C", "SPS30"), sensors.map { it.name })
        assertEquals(listOf("sen6x_pm1_ug_m3", "sen6x_pm25_ug_m3", "sen6x_pm10_ug_m3", "sen6x_pm4_ug_m3", "co2_ppm"), sensors[0].columns.map { it.name })
        assertEquals(listOf("sps30_pm25_ug_m3"), sensors[1].columns.map { it.name })
    }

    @Test
    fun eachSensorSaysItsOwnState() {
        val state = waveshare("""{"st":4,"pm25":5.5,"sen":0,"m25":null,"sps":1,"s25":null}""")
        val (sen, sps) = state.otherSensors
        assertTrue(sen.stateIn(state.reading)!!.absent)
        assertFalse(sps.stateIn(state.reading)!!.absent)
        assertFalse(sps.stateIn(state.reading)!!.valid)
    }

    @Test
    fun theCardIsDetailedOnlyAndStaysWithoutTheHeadlineSensor() {
        assertFalse(TodayCard.SENSORS in waveshare("""{"st":4,"pm25":5.5}""", DetailLevel.SIMPLE).cards)
        assertTrue(TodayCard.SENSORS in waveshare("""{"st":0,"pm25":null,"sen":4,"m25":7.2}""").cards)
    }

    @Test
    fun aSen63cAloneIsTheHeroAndNothingItMeasuresIsLost() {
        val live = """{"st":0,"pm25":null,"sen":4,"m1":6.1,"m25":7.2,"m4":7.9,"m10":8.4,"co2":612,"sps":0,"s25":null}"""
        val state = waveshare(live)
        assertTrue(state.showsAirCards)
        assertEquals("SEN63C", AirPresenter.headline(assertNotNull(state.capabilities.thing), state.reading)?.sensorName)
        assertEquals(7.2, assertIs<NowReading.Reading>(state.airReading).primary)
        assertEquals(listOf("sen6x_pm10_ug_m3", "sen6x_pm1_ug_m3"), particleSizes(state.reading).map { it.name })
        // The SEN63C has no counts in LIVE, so the size bins of the absent sensor get no card.
        assertTrue(TodayCard.READINGS in state.cards)
        assertFalse(TodayCard.PARTICLES in state.cards)
        // The other sensors say they are not there, and the card keeps the SEN63C columns no other card shows.
        val others = state.otherSensors.associate { it.name to it.columns.map { c -> c.name } }
        assertEquals(setOf("PMS5003T", "SEN63C", "SPS30"), others.keys)
        assertEquals(listOf("sen6x_pm4_ug_m3", "co2_ppm"), others["SEN63C"])
        assertTrue(state.otherSensors.first { it.name == "PMS5003T" }.stateIn(state.reading)!!.absent)
        // Simple shows the same hero.
        assertTrue(waveshare(live, DetailLevel.SIMPLE).showsAirCards)
    }

    @Test
    fun theHeroAndTheCardFollowTheDeclaredPrimary() {
        val template = BundledCatalog.templates.single { it.id == "waveshare-sim7670g-telemetry-v8" }
        for (primary in listOf(null, "sen6x_pm25_ug_m3", "sps30_pm25_ug_m3", "co2_ppm", "battery_percent")) {
            val thing = Thing.join("t", template.copy(primary = primary))
            val hero = assertNotNull(AirPresenter.headline(thing))
            assertEquals(hero.name, thing.air?.pm25?.name)
            val others = otherSensors(thing, hero).map { it.name }
            assertEquals(listOf("PMS5003T", "SEN63C", "SPS30") - assertNotNull(hero.sensorName), others, "primary $primary")
        }
    }

    @Test
    fun aBoardWithOneSensorPerQuantityHasNoSuchCard() {
        BundledCatalog.templates.filter { it.id != "waveshare-sim7670g-telemetry-v8" }.forEach {
            assertFalse(TodayCard.SENSORS in state(it.id, """{"st":4,"sen":4}""").cards, it.id)
        }
    }
}
