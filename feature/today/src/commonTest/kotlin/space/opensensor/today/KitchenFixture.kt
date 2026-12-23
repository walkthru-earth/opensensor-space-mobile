package space.opensensor.today

import space.opensensor.data.history.DeviceCapabilities
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.LiveSample
import space.opensensor.family.air.AirProperty
import space.opensensor.model.BoardTemplate
import space.opensensor.settings.DetailLevel

/** A PM board the app does not know, gated by `finite` with no status column, with a new quantity (sound) and a classified one (window). */
internal object KitchenFixture {
    const val DICT = "a1b0a4d000000000000000000000000000000000000000000000000000000001"
    const val DESC = "a1b0a4d000000000000000000000000000000000000000000000000000000002"

    val template: BoardTemplate = BoardTemplate.parse(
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
      {"name": "pm1", "type": "float", "unit": "ug/m3", "roles": ["physicalMeasurement"], "opensensor:procedure": "sps30",
        "opensensor:property": "${AirProperty.PM1}", "opensensor:aggregate": "mean", "opensensor:valid_when": {"column": "pm1", "finite": true}},
      {"name": "pm10", "type": "float", "unit": "ug/m3", "roles": ["physicalMeasurement"], "opensensor:procedure": "sps30",
        "opensensor:property": "${AirProperty.PM10}", "opensensor:aggregate": "mean", "opensensor:valid_when": {"column": "pm10", "finite": true}},
      {"name": "temperature", "type": "float", "unit": "Cel", "roles": ["physicalMeasurement"], "opensensor:aggregate": "mean"},
      {"name": "humidity", "type": "float", "unit": "%", "roles": ["physicalMeasurement"], "opensensor:aggregate": "mean"},
      {"name": "sound_level", "type": "float", "unit": "dB", "roles": ["physicalMeasurement"], "opensensor:aggregate": "mean"},
      {"name": "window", "type": "int32", "unit": "{code}", "roles": ["physicalMeasurement"], "opensensor:aggregate": "point",
        "classification:classes": [{"value": 0, "name": "closed", "title": "Closed"}, {"value": 1, "name": "open", "title": "Open"}, {"value": 2, "name": "ajar"}]}]}},
  "links": [],
  "firmware": {"schema": "kitchen-air-v1", "proto_min": 3, "dict": "$DICT",
    "live_keys": {"event_time_utc_us": "utc", "pm1": "p1", "pm25": "p", "pm10": "p10", "temperature": "t", "humidity": "rh", "sound_level": "db", "window": "w"}}
}
        """.trimIndent(),
        desc = DESC,
    )

    val info = DeviceInfo(proto = 3, schema = "kitchen-air-v1", dict = DICT, desc = DESC.take(16), thing = "kitchen")

    /** The capabilities of this board. Install the air family first, or it has no particles. */
    fun capabilities(): DeviceCapabilities = DeviceCapabilities.from(info, served = listOf(template))

    fun state(live: String, level: DetailLevel = DetailLevel.DETAILED) =
        TodayUiState(TodaySnapshot(info = info, live = LiveSample.parse(live)), level, capabilities())
}
