package space.opensensor.family.air

import space.opensensor.data.history.DeviceCapabilities
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.LiveReading
import space.opensensor.data.protocol.LiveSample
import space.opensensor.model.BoardTemplate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** A PM board the app does not know, whose template gates PM2.5 by `finite` or not at all, so it has no status column. */
class UngatedPmTest {
    init {
        AirFamily.install()
    }

    private val finite = board(""","opensensor:valid_when": {"column": "pm25", "finite": true}""")
    private val boards = mapOf("finite" to finite, "no gate" to board(""))

    private fun DeviceCapabilities.read(json: String): LiveReading = assertNotNull(reading(LiveSample.parse(json)))

    private fun DeviceCapabilities.shows(json: String) = showsAirCards(LiveSample.parse(json))

    @Test
    fun aFiniteValueIsValidWithoutAStatusColumn() = boards.forEach { (name, board) ->
        assertTrue(AirFamily.PARTICLES in board.capabilities, name)
        val live = board.read("""{"p":12.5}""")
        assertTrue(live.pmValid, name)
        assertTrue(board.shows("""{"p":12.5}"""), name)
        val now = assertIs<NowReading.Reading>(NowReading.of(live), name)
        assertEquals(12.5, now.primary, name)
        assertEquals(AirMood.FRESH, now.mood, name)
        // A real zero is a reading.
        assertEquals(0.0, assertIs<NowReading.Reading>(NowReading.of(board.read("""{"p":0}""")), name).primary)
    }

    @Test
    fun aMissingValueStaysMissingAndKeepsTheCards() = boards.forEach { (name, board) ->
        for (json in listOf("""{"p":null}""", """{"p":1e999}""")) {
            assertFalse(board.read(json).pmValid, "$name $json")
            assertEquals(NowReading.Waiting, NowReading.of(board.read(json), Pm25NowCast(12.0, Pm25Basis.RAW)), "$name $json")
            assertTrue(board.shows(json), "$name $json")
        }
        // A sample without the key says nothing of particles.
        assertFalse(board.shows("""{"t":21.0}"""), name)
        assertFalse(board.showsAirCards(null), name)
    }

    @Test
    fun theLiveChecksReadAnUngatedSensorToo() {
        assertEquals(QcFlags.PM25_ABOVE_PM10, LiveQc().add(finite.read("""{"p":20.0,"p10":8.0}"""), null))
        assertEquals(QcFlags.NONE, LiveQc().add(finite.read("""{"p":null,"p10":8.0}"""), null))
    }

    @Test
    fun anUngatedSensorStandsInForAnAbsentOneOnlyWithAValue() {
        val waveshare = assertNotNull(DeviceCapabilities.from(LiveFixtures.waveshare).thing).template
        val mixed = waveshare.copy(datastreams = waveshare.datastreams.map { if (it.name == "sps30_pm25_ug_m3") it.copy(validWhen = null) else it }, key = waveshare.key.copy(desc = DESC))
        val caps = DeviceCapabilities.from(LiveFixtures.waveshare.copy(desc = DESC.take(16)), served = listOf(mixed))
        assertEquals("sps30_pm25_ug_m3", caps.read("""{"st":0,"sen":0,"s25":9.3}""").airNow?.pm25?.name)
        assertEquals(AirFamily.PM25, caps.read("""{"st":0,"sen":0,"s25":null}""").airNow?.pm25?.name)
    }

    private companion object {
        const val DICT = "a1b0a4d000000000000000000000000000000000000000000000000000000001"
        const val DESC = "a1b0a4d000000000000000000000000000000000000000000000000000000002"

        fun board(gate: String): DeviceCapabilities {
            val template = BoardTemplate.parse(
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
        "opensensor:property": "${AirProperty.PM25}", "opensensor:aggregate": "mean"$gate},
      {"name": "pm10", "type": "float", "unit": "ug/m3", "roles": ["physicalMeasurement"], "opensensor:procedure": "sps30",
        "opensensor:property": "${AirProperty.PM10}", "opensensor:aggregate": "mean"},
      {"name": "temperature", "type": "float", "unit": "Cel", "roles": ["physicalMeasurement"], "opensensor:aggregate": "mean"}]}},
  "links": [],
  "firmware": {"schema": "kitchen-air-v1", "proto_min": 3, "dict": "$DICT",
    "live_keys": {"event_time_utc_us": "utc", "pm25": "p", "pm10": "p10", "temperature": "t"}}
}
                """.trimIndent(),
                desc = DESC,
            )
            return DeviceCapabilities.from(DeviceInfo(proto = 3, schema = template.id, dict = DICT, desc = DESC.take(16), thing = "kitchen"), served = listOf(template))
        }
    }
}
