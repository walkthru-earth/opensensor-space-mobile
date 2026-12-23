package space.opensensor.designsystem

import space.opensensor.data.history.MetricCatalog
import space.opensensor.data.history.MetricSpec
import space.opensensor.data.history.Metrics
import space.opensensor.designsystem.resources.Res
import space.opensensor.designsystem.resources.pm25_corrected
import space.opensensor.designsystem.resources.pm25_raw
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics
import space.opensensor.family.air.Pm25Basis
import space.opensensor.model.Basis
import space.opensensor.model.BundledCatalog
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** #92. Every PM2.5 chart and card says corrected or raw. Other metrics keep their registry label. */
class MetricLabelsTest {
    init {
        AirFamily.install()
    }

    @Test
    fun eachBasisHasItsOwnLabel() {
        assertEquals(Res.string.pm25_corrected, pm25LabelRes(Pm25Basis.CORRECTED))
        assertEquals(Res.string.pm25_raw, pm25LabelRes(Pm25Basis.RAW))
    }

    @Test
    fun thePm25MetricsSayCorrectedOrRaw() {
        val waveshare = Metrics.pickerOrder(MetricCatalog.shared.union.value, BundledCatalog.templates.single { it.id == "waveshare-sim7670g-telemetry-v8" }).associateBy { it.id }
        assertEquals(Res.string.pm25_corrected, metricLabelRes(waveshare.getValue(AirMetrics.PM25_CORRECTED.id)))
        assertEquals(Res.string.pm25_raw, metricLabelRes(waveshare.getValue(AirMetrics.PM25.id)))
    }

    @Test
    fun otherMetricsKeepTheirRegistryLabel() {
        assertNull(metricLabelRes(AirMetrics.PM10))
        assertNull(metricLabelRes(AirMetrics.HUMIDITY))
    }

    @Test
    fun aRawOrCorrectedViewOfAnotherQuantityKeepsItsOwnLabel() {
        val raw = MetricSpec(id = "soil_moisture_percent", column = "soil_moisture_percent", label = "Soil moisture", unit = "%", basis = Basis.RAW)
        val corrected = raw.copy(id = "soil_moisture_compensated", label = "Soil moisture compensated", basis = Basis.CORRECTED, property = raw.property)
        assertNull(metricLabelRes(raw))
        assertNull(metricLabelRes(corrected))
    }
}
