package space.opensensor.devices

import androidx.compose.ui.graphics.Color
import space.opensensor.data.history.LatestDay
import space.opensensor.data.history.MetricSpec
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics
import space.opensensor.family.air.WhoGuidelines
import space.opensensor.family.air.WhoStep
import space.opensensor.family.air.stepOf
import space.opensensor.model.HealthScale
import space.opensensor.model.LocalizedText
import space.opensensor.model.Scale
import space.opensensor.model.ScaleStep
import space.opensensor.units.UnitFormatter
import space.opensensor.units.UnitSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class DayLineTest {
    init {
        AirFamily.install()
    }

    private fun day(metric: MetricSpec, mean: Float) = LatestDay(86_400, mean, 1f, metric)

    @Test
    fun `a banded metric shows its WHO step and a mean without one shows no line`() {
        val line = dayLine(day(AirMetrics.PM25_CORRECTED, 12.34f), UnitFormatter.Metric)
        assertEquals(DayLine("12.3", AirMetrics.PM25_CORRECTED.unit, AirMetrics.PM25_CORRECTED.stepOf(12.34)), line)
        assertNotNull(line?.step, "a PM2.5 day always carries its WHO step")
        assertNull(dayLine(day(AirMetrics.PM25, Float.NaN), UnitFormatter.Metric))
    }

    @Test
    fun `a metric without a scale shows a neutral line at its decimals`() {
        val moisture = MetricSpec(id = "soil_moisture", column = "soil_moisture", label = "Soil moisture", unit = "m³/m³", sourceUnit = "m3/m3", primary = true, decimals = 2)
        assertEquals(DayLine("0.31", "m³/m³", null), dayLine(day(moisture, 0.3149f), UnitFormatter.Metric))
        assertEquals(DayLine("24.6", "m³/m³", null), dayLine(day(moisture.copy(decimals = 0), 24.6f), UnitFormatter.Metric))
    }

    @Test
    fun `a unit the owner's system converts shows converted with its own decimals`() {
        val temp = MetricSpec(id = "soil_temperature_c", column = "soil_temperature_c", label = "Soil temperature", unit = "°C", sourceUnit = "Cel", decimals = 1)
        assertEquals(DayLine("21.5", "°C", null), dayLine(day(temp, 21.5f), UnitFormatter.Metric))
        assertEquals(DayLine("70.7", "°F", null), dayLine(day(temp, 21.5f), UnitFormatter(UnitSystem.IMPERIAL)))
    }

    @Test
    fun `a unit with a slash keeps a word joiner after it so a wrap never splits it`() {
        assertEquals("µg/\u2060m³", wholeUnit("µg/m³"))
        assertEquals("°C", wholeUnit("°C"))
    }

    @Test
    fun `the day line keeps the plain unit for a screen reader`() {
        val line = dayLine(day(AirMetrics.PM25_CORRECTED, 12.34f), UnitFormatter.Metric)
        assertEquals("µg/m³", line?.unit)
    }

    private fun other(steps: Int): MetricSpec {
        val named = (1..steps).map { ScaleStep(if (it == steps) null else it / 10.0, LocalizedText(mapOf("en" to "Level $it", "ar" to "مستوى $it")), "3A7CA5") }
        val scale = HealthScale.of(Scale("soil-moisture-fixture", "https://example.org/soil-moisture-scale", named, unit = "m3/m3", period = "PT8H"))
        return MetricSpec(id = "soil_moisture", column = "soil_moisture", label = "Soil moisture", unit = "m³/m³", sourceUnit = "m3/m3", healthScale = scale, decimals = 2)
    }

    @Test
    fun `a scale that is not WHO keeps its reading and step name and colour with any number of steps`() {
        for (steps in listOf(2, 4, 6, 9)) {
            val line = assertNotNull(dayLine(day(other(steps), 0.04f), UnitFormatter.Metric), "$steps steps")
            assertEquals("0.04", line.value)
            assertNull(line.step, "$steps steps are not a WHO step, so no mood")
            assertEquals("Level 1", line.scaleStep?.label?.get("en"))
            assertEquals("مستوى 1", line.scaleStep?.label?.get("ar"))
            assertEquals(Color(0xFF3A7CA5), line.color)
        }
        assertNull(dayLine(day(other(4), Float.NaN), UnitFormatter.Metric), "a mean without a step shows no line")
    }

    @Test
    fun `a WHO day keeps its WHO colour`() {
        val line = assertNotNull(dayLine(day(AirMetrics.PM25_CORRECTED, 22f), UnitFormatter.Metric))
        assertEquals(WhoStep.IT4, line.step)
        assertEquals(Color(WhoStep.IT4.color), line.color)
        assertNull(line.scaleStep, "the mood speaks for a WHO step")
    }

    @Test
    fun `the value shown and the step agree at a bound`() {
        assertEquals("15.04", dayLine(day(AirMetrics.PM25, 15.04f), UnitFormatter.Metric)?.value)
        val onBound = assertNotNull(dayLine(day(other(4), 0.1f), UnitFormatter.Metric))
        assertEquals("0.10", onBound.value)
        assertEquals("Level 1", onBound.scaleStep?.label?.get("en"), "a bound belongs to the step below it")
    }

    @Test
    fun `Simple never names another scale cited to WHO`() {
        val metric = other(4).let { it.copy(healthScale = it.healthScale!!.copy(source = WhoGuidelines.URL)) }
        val simple = assertNotNull(dayLine(day(metric, 0.04f), UnitFormatter.Metric, detailed = false))
        assertEquals("0.04", simple.value)
        assertNull(simple.step)
        assertNull(simple.scaleStep)
        assertNull(simple.color, "a colour without a name would stand alone")
        assertNotNull(dayLine(day(metric, 0.04f), UnitFormatter.Metric, detailed = true)?.scaleStep)
        assertNotNull(dayLine(day(other(4), 0.04f), UnitFormatter.Metric, detailed = false)?.scaleStep)
    }
}
