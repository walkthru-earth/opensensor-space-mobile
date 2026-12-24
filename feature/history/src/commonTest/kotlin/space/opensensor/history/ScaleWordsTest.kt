package space.opensensor.history

import androidx.compose.ui.graphics.Color
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics
import space.opensensor.family.air.AirMood
import space.opensensor.family.air.WhoStep
import space.opensensor.units.UnitFormatter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** A scale is WHO by its source and edges. Any other keeps its own colours, names and period, whatever its number of steps. */
class ScaleWordsTest {
    init {
        AirFamily.install()
    }

    @Test
    fun theTwoWhoScalesKeepTheirMoodsAndColours() {
        for (metric in listOf(AirMetrics.PM25, AirMetrics.PM25_CORRECTED, AirMetrics.PM10)) {
            val scale = assertNotNull(metric.moodScale, metric.id)
            val values = scale.edges + (scale.edges.last() + 1)
            assertEquals(WhoStep.entries.map { Color(it.color) }, values.map { metric.valueColor(it, Color.Gray) })
            assertEquals(AirMood.entries.toList(), values.map { metric.scaleMoodOf(it) })
        }
    }

    @Test
    fun anotherScaleIsNeverWhoEvenWithSixSteps() {
        for (count in listOf(2, 4, 6, 9)) {
            val metric = ScaleFixture.metric(ScaleFixture.scale(count))
            assertNull(metric.moodScale, "$count steps")
            assertNull(metric.scaleMoodOf(0.05))
            assertNotNull(metric.stepName(0.05, "en"))
            assertEquals(1f, metric.shareOf(99.0), "the last of $count steps fills the mark")
        }
    }

    /** The same source with other edges has no moods, and Simple leaves its step names out. */
    @Test
    fun anotherWhoScaleHasNoMoodsAndIsNamedOnlyFromDetailed() {
        val no2 = ScaleFixture.whoCited()
        assertNull(no2.moodScale)
        assertNull(no2.scaleMoodOf(20.0))
        assertEquals(Color(0xFFF2A14A), no2.valueColor(40.0, Color.Gray), "its own colour")
        assertEquals(false, no2.namesSteps(detailed = false))
        assertEquals(true, no2.namesSteps(detailed = true))
        assertEquals(true, ScaleFixture.metric().namesSteps(detailed = false))
    }

    @Test
    fun anotherScaleBringsItsOwnColours() {
        val soil = ScaleFixture.metric()
        assertEquals(Color(0xFFC8A165), soil.valueColor(0.1, Color.Gray))
        assertEquals(Color(0xFF3A7CA5), soil.valueColor(0.3, Color.Gray))
        assertEquals(Color.Gray, soil.valueColor(0.9, Color.Gray), "a step without a hint stays neutral")
        assertEquals(Color.Gray, soil.valueColor(Double.NaN, Color.Gray))
        assertEquals("جاف", soil.stepName(0.1, "ar"))
    }

    @Test
    fun averagesKeepOneDecimalAndTheColumnsOwnAboveThat() {
        val metric = UnitFormatter.Metric
        assertEquals("22.0", AirMetrics.PM25.valueText(22f, metric))
        assertEquals("120", AirMetrics.PM25.valueText(120f, metric))
        assertEquals("0.04", ScaleFixture.metric().valueText(0.04f, metric))
    }

    @Test
    fun theNumberShownFallsInTheStepNamedBesideIt() {
        for (metric in listOf(AirMetrics.PM25, AirMetrics.PM10)) {
            val scale = assertNotNull(metric.healthScale)
            for (edge in scale.edges) {
                for (value in listOf(edge - 0.4, edge - 0.04, edge, edge + 0.04, edge + 0.4)) {
                    val shown = metric.valueText(value.toFloat(), UnitFormatter.Metric)
                    assertEquals(scale.stepIndexOf(value), scale.stepIndexOf(shown.toDouble()), "$value shows as $shown")
                }
            }
        }
        assertEquals("15.4", AirMetrics.PM25.valueText(15.4f, UnitFormatter.Metric))
    }

    @Test
    fun periodsReadAsOneWholeUnit() {
        assertEquals(24 to PeriodUnit.HOURS, periodOf("P1D"))
        assertEquals(8 to PeriodUnit.HOURS, periodOf("PT8H"))
        assertEquals(15 to PeriodUnit.MINUTES, periodOf("PT15M"))
        assertEquals(3 to PeriodUnit.MONTHS, periodOf("P3M"))
        assertEquals(1 to PeriodUnit.YEARS, periodOf("P1Y"))
    }

    @Test
    fun equalDayAndTimePartsReadTheSame() {
        for (day in listOf("P1D", "PT24H", "PT1440M", "PT86400S", "P1DT0H", "P0DT24H", "PT23H60M")) assertEquals(24 to PeriodUnit.HOURS, periodOf(day), day)
        for (two in listOf("P2D", "PT48H", "P1DT24H")) assertEquals(2 to PeriodUnit.DAYS, periodOf(two), two)
        assertEquals(36 to PeriodUnit.HOURS, periodOf("P1DT12H"))
        assertEquals(90 to PeriodUnit.MINUTES, periodOf("PT1H30M"))
        assertEquals(1 to PeriodUnit.HOURS, periodOf("PT3600S"))
        assertEquals(1 to PeriodUnit.WEEKS, periodOf("P1W"))
        for (none in listOf("PT0S", "P0D", "PT30S", "P1Y6M", "P1M1D", "P1W1D", "P", "PT", "P1.5D", "P99999999999999999999D")) assertNull(periodOf(none), none)
    }
}
