package space.opensensor.today

import space.opensensor.data.history.DeviceCapabilities
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.LiveSample
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.NowReading
import space.opensensor.model.BundledCatalog
import space.opensensor.model.Role
import space.opensensor.settings.DetailLevel
import space.opensensor.units.UnitFormatter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** What a PM board shows beside its particles, on the bundled single sensor boards and on one the app does not know. */
class PmBoardCardsTest {
    init {
        AirFamily.install()
    }

    private val singleSensorBoards = listOf("crowpanel-epaper-telemetry-v2", "waveshare-epaper-397-telemetry-v2")
    private val valid = """{"st":4,"pm1":3.1,"pm25":7.2,"pm4":7.9,"pm10":8.4,"t":23.5,"rh":41.0,"co2":612}"""

    private fun state(id: String, live: String, level: DetailLevel = DetailLevel.DETAILED): TodayUiState {
        val template = BundledCatalog.templates.single { it.id == id }
        return TodayUiState(TodaySnapshot(info = DeviceInfo(proto = 3, schema = id, dict = template.dict), live = LiveSample.parse(live)), level)
    }

    private fun TodayUiState.metrics() = if (TodayCard.METRICS in cards) presenter.otherReadings(this).map { it.name } else emptyList()

    @Test
    fun aSingleSensorBoardListsWhatNoParticleCardShows() = singleSensorBoards.forEach { id ->
        assertEquals(listOf("pm4_ug_m3", "co2_ppm"), state(id, valid).metrics(), id)
        assertFalse(TodayCard.METRICS in state(id, valid, DetailLevel.SIMPLE).cards, id)
    }

    @Test
    fun aWarmingSensorKeepsItsLinesAndAnAbsentOneHasNone() = singleSensorBoards.forEach { id ->
        val warming = state(id, """{"st":1,"pm4":0,"co2":0,"t":23.5,"rh":41.0}""")
        assertEquals(listOf("pm4_ug_m3", "co2_ppm"), warming.metrics(), id)
        assertEquals(listOf(null, null), warming.presenter.otherReadings(warming).map { warming.reading?.value(it.name) }, "never a zero")
        // The hero shows the temperature and humidity then.
        assertEquals(emptyList(), state(id, """{"st":0,"pm4":null,"co2":null,"t":23.5,"rh":41.0}""").metrics(), id)
    }

    @Test
    fun rawColumnsShowAtDeveloperOnlyAndCf1StaysOnItsOwnCard() {
        val live = """{"st":4,"pm25":5.5,"c1":3,"c25":6,"c10":8,"n03":900,"als":412,"lst":3,"imu_t":40.0}"""
        assertEquals(emptyList(), state("cores3-telemetry-v7", live).metrics())
        assertEquals(listOf("light_ch0_raw"), state("cores3-telemetry-v7", live, DetailLevel.DEVELOPER).metrics())
    }

    @Test
    fun cf1WithoutTheParticleSizesCardIsListedAtDeveloperOnly() {
        // The CoreS3 without PM1 and PM10 has no particle sizes card, the usual home of the CF=1 values.
        val cores3 = BundledCatalog.templates.single { it.id == "cores3-telemetry-v7" }
        val template = cores3.copy(datastreams = cores3.datastreams.filter { it.name != "pm1_ug_m3" && it.name != "pm10_ug_m3" }, key = cores3.key.copy(desc = KitchenFixture.DESC))
        val info = DeviceInfo(proto = 3, schema = template.id, dict = template.dict, desc = KitchenFixture.DESC.take(16))
        val snapshot = TodaySnapshot(info = info, live = LiveSample.parse("""{"st":4,"pm25":5.5,"c1":3,"c25":6,"c10":8,"n03":900}"""))
        fun at(level: DetailLevel) = TodayUiState(snapshot, level, DeviceCapabilities.from(info, served = listOf(template)))
        assertFalse(TodayCard.READINGS in at(DetailLevel.DEVELOPER).cards)
        assertEquals(emptyList(), at(DetailLevel.DETAILED).metrics())
        assertEquals(listOf("pm1_cf1_ug_m3", "pm25_cf1_ug_m3", "pm10_cf1_ug_m3"), at(DetailLevel.DEVELOPER).metrics())
    }

    /** The Waveshare or soil board without its state of charge, its voltage in [role]. */
    private fun voltageOnly(role: Role, level: DetailLevel, air: Boolean): TodayUiState {
        val base = if (air) BundledCatalog.templates.single { it.id == "waveshare-sim7670g-telemetry-v8" } else SoilFixture.template
        val voltage = assertNotNull(BundledCatalog.templates.single { it.id == "waveshare-sim7670g-telemetry-v8" }.datastream("battery_mv")).copy(role = role)
        val kept = base.datastreams.filter { it.property?.id != BoardPower.STATE_OF_CHARGE && it.property?.id != BoardPower.HEALTH_STATE && it.name != voltage.name }
        val template = base.copy(datastreams = kept + voltage, key = base.key.copy(desc = KitchenFixture.DESC))
        val info = DeviceInfo(proto = 3, schema = template.id, dict = template.dict, desc = KitchenFixture.DESC.take(16))
        val live = LiveSample.parse("""{"st":4,"pm25":5.5,"sm":0.31,"bat":3900}""")
        return TodayUiState(TodaySnapshot(info = info, live = live), level, DeviceCapabilities.from(info, served = listOf(template)))
    }

    @Test
    fun aVoltageWithoutAStateOfChargeIsNotLost() {
        for (air in listOf(true, false)) {
            // Measured, it lists like any reading. As a board fact it is a Developer value, as on the board card.
            assertTrue("battery_mv" in voltageOnly(Role.PHYSICAL_MEASUREMENT, DetailLevel.DETAILED, air).metrics(), "air $air")
            assertTrue("battery_mv" in voltageOnly(Role.AUXILIARY_INFORMATION, DetailLevel.DEVELOPER, air).metrics(), "air $air")
            assertFalse("battery_mv" in voltageOnly(Role.AUXILIARY_INFORMATION, DetailLevel.DETAILED, air).metrics(), "air $air")
        }
    }

    @Test
    fun aMeasuredVoltageBesideAStateOfChargeShowsFromDetailed() {
        val base = BundledCatalog.templates.single { it.id == "waveshare-sim7670g-telemetry-v8" }
        val template = base.copy(
            datastreams = base.datastreams.map { if (it.name == "battery_mv") it.copy(role = Role.PHYSICAL_MEASUREMENT) else it },
            key = base.key.copy(desc = KitchenFixture.DESC),
        )
        val info = DeviceInfo(proto = 3, schema = template.id, dict = template.dict, desc = KitchenFixture.DESC.take(16))
        val snapshot = TodaySnapshot(info = info, live = LiveSample.parse("""{"st":4,"pm25":5.5,"pct":80,"bat":3900}"""))
        fun at(level: DetailLevel) = TodayUiState(snapshot, level, DeviceCapabilities.from(info, served = listOf(template)))
        assertEquals(listOf("battery_mv"), at(DetailLevel.DETAILED).metrics())
        assertEquals(listOf("battery_mv"), otherReadings(at(DetailLevel.DETAILED).capabilities.thing!!, DetailLevel.DETAILED).map { it.name }.filter { it.startsWith("battery") })
        // The board card shows the voltage at Developer, so it is not listed twice.
        assertEquals(emptyList(), at(DetailLevel.DEVELOPER).metrics())
    }

    @Test
    fun aVoltageBesideAStateOfChargeStaysOnTheBoardCard() {
        val live = """{"st":4,"pm25":5.5,"pct":80,"bat":3900,"vbus":5000}"""
        for (id in listOf("cores3-telemetry-v7", "waveshare-sim7670g-telemetry-v8")) {
            for (level in listOf(DetailLevel.DETAILED, DetailLevel.DEVELOPER)) {
                val state = state(id, live, level)
                assertEquals(emptySet(), state.metrics().toSet() intersect setOf("battery_mv", "vbus_mv", "battery_percent"), "$id $level")
            }
        }
    }

    @Test
    fun noColumnShowsOnTwoCards() {
        val samples = listOf(
            """{"st":4,"sen":4,"sps":4,"lst":3}""",
            """{"st":0,"sen":4,"sps":0,"lst":3}""",
            """{"st":0,"sen":0,"sps":0,"lst":0}""",
        )
        for (template in BundledCatalog.templates) {
            for (live in samples) {
                for (level in listOf(DetailLevel.DETAILED, DetailLevel.DEVELOPER)) {
                    val state = state(template.id, live, level)
                    val sensors = state.otherSensors.flatMap { it.columns }.map { it.name }
                    val particles = particleSizes(state.reading).map { it.name } + particleBins(state.reading).map { it.second }
                    val metrics = state.metrics()
                    assertEquals(metrics.distinct(), metrics, template.id)
                    assertEquals(emptySet(), metrics.toSet() intersect sensors.toSet(), "${template.id} $live")
                    if (state.showsAirCards) assertEquals(emptySet(), metrics.toSet() intersect particles.toSet(), "${template.id} $live")
                }
            }
        }
    }

    @Test
    fun aPrimaryThatNamesAnotherSensorLosesNothingItMeasures() {
        val template = BundledCatalog.templates.single { it.id == "waveshare-sim7670g-telemetry-v8" }.run { copy(primary = "sen6x_pm25_ug_m3", key = key.copy(desc = KitchenFixture.DESC)) }
        val info = DeviceInfo(proto = 3, schema = template.id, dict = template.dict, desc = KitchenFixture.DESC.take(16))
        val state = TodayUiState(TodaySnapshot(info = info, live = LiveSample.parse("""{"st":4,"sen":4,"sps":4}""")), DetailLevel.DETAILED, DeviceCapabilities.from(info, served = listOf(template)))
        assertEquals(listOf("sen6x_pm4_ug_m3", "co2_ppm"), state.metrics())
    }

    @Test
    fun aBoardGatedByFiniteShowsItsParticlesAndEveryNewQuantity() {
        val state = KitchenFixture.state("""{"p":12.5,"t":21.0,"rh":40.0,"db":38.2,"w":1}""")
        assertTrue(state.showsAirCards)
        assertEquals(12.5, assertIs<NowReading.Reading>(state.airReading).primary)
        // The temperature and humidity have their own card.
        assertEquals(listOf("sound_level", "window"), state.metrics())
        val missing = KitchenFixture.state("""{"p":null,"db":38.2,"w":1}""")
        assertEquals(NowReading.Waiting, missing.airReading)
        assertEquals(state.cards, missing.cards)
    }

    @Test
    fun aClassShowsItsTitleElseItsName() {
        val window = assertNotNull(KitchenFixture.capabilities().thing?.datastream("window"))
        assertEquals("Open", formatReading(1.0, window, UnitFormatter.Metric))
        assertEquals("ajar", formatReading(2.0, window, UnitFormatter.Metric))
    }
}
