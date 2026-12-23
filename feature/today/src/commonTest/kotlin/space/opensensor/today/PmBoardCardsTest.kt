package space.opensensor.today

import space.opensensor.data.history.DeviceCapabilities
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.LiveSample
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirProperty
import space.opensensor.family.air.NowReading
import space.opensensor.model.BoardTemplate
import space.opensensor.model.BundledCatalog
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

    private fun kitchen(live: String, level: DetailLevel = DetailLevel.DETAILED) =
        TodayUiState(TodaySnapshot(info = kitchenInfo, live = LiveSample.parse(live)), level, DeviceCapabilities.from(kitchenInfo, served = listOf(kitchen)))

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
        val template = BundledCatalog.templates.single { it.id == "waveshare-sim7670g-telemetry-v8" }.run { copy(primary = "sen6x_pm25_ug_m3", key = key.copy(desc = DESC)) }
        val info = DeviceInfo(proto = 3, schema = template.id, dict = template.dict, desc = DESC.take(16))
        val state = TodayUiState(TodaySnapshot(info = info, live = LiveSample.parse("""{"st":4,"sen":4,"sps":4}""")), DetailLevel.DETAILED, DeviceCapabilities.from(info, served = listOf(template)))
        assertEquals(listOf("sen6x_pm4_ug_m3", "co2_ppm"), state.metrics())
    }

    @Test
    fun aBoardGatedByFiniteShowsItsParticlesAndEveryNewQuantity() {
        val state = kitchen("""{"p":12.5,"t":21.0,"rh":40.0,"db":38.2,"w":1}""")
        assertTrue(state.showsAirCards)
        assertEquals(12.5, assertIs<NowReading.Reading>(state.airReading).primary)
        // The temperature and humidity have their own card.
        assertEquals(listOf("sound_level", "window"), state.metrics())
        val missing = kitchen("""{"p":null,"db":38.2,"w":1}""")
        assertEquals(NowReading.Waiting, missing.airReading)
        assertEquals(state.cards, missing.cards)
    }

    @Test
    fun aClassShowsItsTitleElseItsName() {
        val window = assertNotNull(DeviceCapabilities.from(kitchenInfo, served = listOf(kitchen)).thing?.datastream("window"))
        assertEquals("Open", formatReading(1.0, window, UnitFormatter.Metric))
        assertEquals("ajar", formatReading(2.0, window, UnitFormatter.Metric))
    }

    private companion object {
        const val DICT = "a1b0a4d000000000000000000000000000000000000000000000000000000001"
        const val DESC = "a1b0a4d000000000000000000000000000000000000000000000000000000002"
        val kitchenInfo = DeviceInfo(proto = 3, schema = "kitchen-air-v1", dict = DICT, desc = DESC.take(16), thing = "kitchen")

        /** A PM board with no status column, a new quantity (sound) and a classified one (window). */
        val kitchen: BoardTemplate = BoardTemplate.parse(
            """
{
  "type": "OpenSensorTemplate",
  "template_version": "0.1.0",
  "id": "kitchen-air-v1",
  "instruments": ["sps30"],
  "opensensor:sample_interval_s": 60,
  "item_assets": {"data": {"type": "application/vnd.apache.parquet", "roles": ["data"],
    "table:primary_datetime": "event_time_utc_us", "table:columns": [
      {"name": "event_time_utc_us", "type": "int64", "roles": ["referenceInformation"]},
      {"name": "pm25", "type": "float", "unit": "ug/m3", "roles": ["physicalMeasurement"], "opensensor:procedure": "sps30",
        "opensensor:property": "${AirProperty.PM25}", "opensensor:aggregate": "mean", "opensensor:valid_when": {"column": "pm25", "finite": true}},
      {"name": "temperature", "type": "float", "unit": "Cel", "roles": ["physicalMeasurement"], "opensensor:aggregate": "mean"},
      {"name": "humidity", "type": "float", "unit": "%", "roles": ["physicalMeasurement"], "opensensor:aggregate": "mean"},
      {"name": "sound_level", "type": "float", "unit": "dB", "roles": ["physicalMeasurement"], "opensensor:aggregate": "mean"},
      {"name": "window", "type": "int32", "unit": "{code}", "roles": ["physicalMeasurement"], "opensensor:aggregate": "point",
        "classification:classes": [{"value": 0, "name": "closed", "title": "Closed"}, {"value": 1, "name": "open", "title": "Open"}, {"value": 2, "name": "ajar"}]}]}},
  "links": [],
  "firmware": {"schema": "kitchen-air-v1", "proto_min": 3, "dict": "$DICT",
    "live_keys": {"event_time_utc_us": "utc", "pm25": "p", "temperature": "t", "humidity": "rh", "sound_level": "db", "window": "w"}}
}
            """.trimIndent(),
            desc = DESC,
        )
    }
}
