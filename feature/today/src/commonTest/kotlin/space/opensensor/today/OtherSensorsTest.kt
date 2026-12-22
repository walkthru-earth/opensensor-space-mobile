package space.opensensor.today

import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.LiveSample
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.air
import space.opensensor.model.BundledCatalog
import space.opensensor.model.Thing
import space.opensensor.settings.DetailLevel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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

    private fun waveshare(live: String, level: DetailLevel = DetailLevel.DETAILED) = state("waveshare-sim7670g-telemetry-v7", live, level)

    @Test
    fun eachOtherSensorListsItsOwnLiveColumns() {
        val sensors = waveshare("{}").otherSensors
        assertEquals(listOf("SEN63C", "SPS30"), sensors.map { it.name })
        assertEquals(listOf("pm1_mass_ug_m3", "pm25_mass_ug_m3", "pm4_mass_ug_m3", "pm10_mass_ug_m3", "co2_ppm"), sensors[0].columns.map { it.name })
        assertEquals(listOf("sps30_pm25_mass_ug_m3"), sensors[1].columns.map { it.name })
    }

    @Test
    fun eachSensorSaysItsOwnState() {
        val state = waveshare("""{"pms":4,"pm25":5.5,"sen":0,"m25":null,"sps":1,"s25":null}""")
        val (sen, sps) = state.otherSensors
        assertTrue(sen.stateIn(state.reading)!!.absent)
        assertFalse(sps.stateIn(state.reading)!!.absent)
        assertFalse(sps.stateIn(state.reading)!!.valid)
    }

    @Test
    fun theCardIsDetailedOnlyAndStaysWithoutTheHeadlineSensor() {
        assertFalse(TodayCard.SENSORS in waveshare("""{"pms":4,"pm25":5.5}""", DetailLevel.SIMPLE).cards)
        assertTrue(TodayCard.SENSORS in waveshare("""{"pms":0,"pm25":null,"sen":4,"m25":7.2}""").cards)
    }

    @Test
    fun theHeroAndTheCardFollowTheDeclaredPrimary() {
        val template = BundledCatalog.templates.single { it.id == "waveshare-sim7670g-telemetry-v7" }
        for (primary in listOf(null, "pm25_mass_ug_m3", "sps30_pm25_mass_ug_m3", "co2_ppm", "battery_percent")) {
            val thing = Thing.join("t", template.copy(primary = primary))
            val hero = assertNotNull(AirPresenter.headline(thing))
            assertEquals(hero.name, thing.air?.pm25?.name)
            val others = otherSensors(thing, hero).map { it.name }
            assertEquals(listOf("PMS5003T", "SEN63C", "SPS30") - assertNotNull(hero.sensorName), others, "primary $primary")
        }
    }

    @Test
    fun aBoardWithOneSensorPerQuantityHasNoSuchCard() {
        BundledCatalog.templates.filter { it.id != "waveshare-sim7670g-telemetry-v7" }.forEach {
            assertFalse(TodayCard.SENSORS in state(it.id, """{"pms":4,"sen":4}""").cards, it.id)
        }
    }
}
