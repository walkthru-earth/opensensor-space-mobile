package space.opensensor.family.registry

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.LiveSample
import space.opensensor.model.BoardTemplate
import space.opensensor.model.Capability
import space.opensensor.model.Derivation
import space.opensensor.model.DerivedMetric
import space.opensensor.model.DiscoverColumn
import space.opensensor.model.LocalizedText
import space.opensensor.model.RowFormula
import space.opensensor.model.SensorFamily
import space.opensensor.model.Thing
import space.opensensor.today.FamilyPresenter
import space.opensensor.today.FamilyUi
import space.opensensor.today.GenericPresenter
import space.opensensor.today.TodayUiState

private const val SOIL_MOISTURE = "https://example.org/property/soil_moisture"

/** A whole second family in one test file, the proof that nothing else needs an edit. */
internal object SoilFamily : SensorFamily {
    val SOIL = Capability("soil")
    const val WETNESS = "soil_wetness"

    override val derivedUnits = mapOf(WETNESS to "%")

    override fun derive(template: BoardTemplate): List<DerivedMetric> {
        val moisture = template.datastreams.firstOrNull { it.property?.id == SOIL_MOISTURE } ?: return emptyList()
        val wetness = moisture.copy(name = WETNESS, fieldId = null, liveKey = null, unit = "%", derived = Derivation(listOf(moisture.name), "test-wetness"))
        return listOf(DerivedMetric(wetness, label = LocalizedText(mapOf("en" to "Soil wetness", "ar" to "رطوبة التربة")), formula = RowFormula { vwc, _ -> vwc / SATURATED * 100 }))
    }

    override fun capabilitiesOf(thing: Thing): Set<Capability> =
        if (thing.template.datastreams.any { it.property?.id == SOIL_MOISTURE }) setOf(SOIL) else emptySet()

    override val discoverColumns = listOf(DiscoverColumn("soil_moisture", SOIL_MOISTURE))

    private const val SATURATED = 0.5
}

internal object SoilPresenter : FamilyPresenter by GenericPresenter {
    @Composable
    override fun Hero(state: TodayUiState, modifier: Modifier) = Text("Soil hero ${state.reading?.value("moisture")}", modifier)
}

internal val SoilUi = FamilyUi(SoilFamily, SoilFamily.SOIL, SoilPresenter)

/** A soil board with one column, as a board would serve its template. */
internal object SoilBoard {
    private val dict = "50".repeat(32)
    private val desc = "51".repeat(32)

    val template: BoardTemplate = BoardTemplate.parse(
        """
{
  "type": "OpenSensorTemplate",
  "template_version": "0.1.0",
  "id": "soil-probe-v1",
  "instruments": ["probe"],
  "opensensor:sample_interval_s": 60,
  "item_assets": {"data": {"type": "application/vnd.apache.parquet", "roles": ["data"],
    "table:primary_datetime": "event_time_utc_us", "table:columns": [
      {"name": "event_time_utc_us", "type": "int64", "roles": ["referenceInformation"]},
      {"name": "moisture", "type": "float", "unit": "m3/m3", "roles": ["physicalMeasurement"],
        "opensensor:property": "$SOIL_MOISTURE", "opensensor:aggregate": "mean"}]}},
  "links": [],
  "firmware": {"schema": "soil-probe-v1", "proto_min": 3, "dict": "$dict", "live_keys": {"moisture": "sm"}}
}
        """.trimIndent(),
        desc = desc,
    )
    val info = DeviceInfo(proto = 3, schema = "soil-probe-v1", dict = dict, desc = desc.take(16), thing = "soil")
    val live = LiveSample.parse("""{"sm":0.31}""")
}
