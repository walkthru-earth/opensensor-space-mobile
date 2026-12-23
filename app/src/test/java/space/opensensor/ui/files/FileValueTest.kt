package space.opensensor.ui.files

import org.junit.Assert.assertEquals
import org.junit.Test
import space.opensensor.data.history.MetricSpec
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics
import space.opensensor.units.UnitFormatter
import space.opensensor.units.UnitSystem

/** The file card writes its mean, min and max at the column's decimals, one rule for the three. */
class FileValueTest {
    init {
        AirFamily.install()
    }

    @Test
    fun `values follow the column's decimals`() {
        val soil = MetricSpec(id = "soil_moisture", column = "soil_moisture", label = "Soil moisture", unit = "m³/m³", decimals = 2)
        assertEquals("0.04", fileValue(0.04f, soil, UnitFormatter.Metric))
        val level = MetricSpec(id = "water_level", column = "water_level", label = "Water level", unit = "m", decimals = 2)
        assertEquals("4.04", fileValue(1.23f, level, UnitFormatter(UnitSystem.IMPERIAL)))
        assertEquals("15.04", fileValue(15.04f, AirMetrics.PM25, UnitFormatter.Metric))
        assertEquals("15.4", fileValue(15.4f, AirMetrics.PM25, UnitFormatter.Metric))
    }
}
