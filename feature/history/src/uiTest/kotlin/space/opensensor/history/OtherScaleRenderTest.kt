package space.opensensor.history

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlinx.datetime.TimeZone
import space.opensensor.data.history.DaySpan
import space.opensensor.data.history.HistoryColumn
import space.opensensor.data.history.HistoryRange
import space.opensensor.data.history.HistorySeries
import space.opensensor.data.history.MetricSpec
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics
import space.opensensor.settings.DetailLevel
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import space.opensensor.units.UnitFormatter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A soil board on its own published scale reads by that scale, at its own decimals, and never as WHO or PM2.5. */
@OptIn(ExperimentalTestApi::class)
class OtherScaleRenderTest {
    init {
        AirFamily.install()
    }

    private val soil = ScaleFixture.metric()

    private fun hour(index: Int, mean: Float?) = HistoryColumn(index * HOUR, (index + 1) * HOUR, mean, mean, if (mean == null) 0f else 1f, 0f)

    private val day = listOf(hour(0, 0.04f), hour(1, 0.15f), hour(2, 0.55f)) + (3 until 24).map { hour(it, null) }

    @Test
    fun barsReadTheirDecimalsAndStepAtEveryLevel() = renderTests {
        for (level in DetailLevel.entries) {
            render {
                setContent { MaterialTheme { BandColumnChart(day, soil, HistoryRange.DAY, 0, DAY, null, {}, zone = TimeZone.UTC, level = level) } }
                awaitContent()
                onNodeWithContentDescription("00:00, 0.04 m³/m³, Dry").assertExists()
                onNodeWithContentDescription("01:00, 0.15 m³/m³, Moist").assertExists()
                onNodeWithContentDescription("02:00, 0.55 m³/m³, Soaked").assertExists()
                onNodeWithContentDescription("0.55 m³/m³ at 02:00, Soaked", substring = true).assertExists()
            }
        }
    }

    @Test
    fun theLineTheAxisAndTheNoteComeFromTheScale() = renderTests {
        var frame: ChartDrawing? = null
        render {
            setContent {
                CompositionLocalProvider(LocalChartDrawRecorder provides { frame = it }) {
                    MaterialTheme {
                        Column {
                            BandColumnChart(day, soil, HistoryRange.DAY, 0, DAY, null, {}, zone = TimeZone.UTC)
                            Text(averagingNote(HistoryRange.DAY, soil))
                        }
                    }
                }
            }
            awaitContent()
            onAllNodesWithText("WHO", substring = true).assertCountEquals(0)
            onAllNodesWithText("24 hour", substring = true).assertCountEquals(0)
            onAllNodes(hasText("Bars are hourly means. The dashed line is the upper limit of Dry. The scale is made for means over 8 hours.")).assertCountEquals(1)
        }
        val labels = checkNotNull(frame).labels
        assertEquals("Dry, upper limit, 8 hours", labels.single { it.kind == LabelKind.GUIDE }.layout.layoutInput.text.text)
        val y = labels.filter { it.kind == LabelKind.Y }.map { it.layout.layoutInput.text.text }
        assertEquals(y.distinct(), y, "axis labels repeat")
    }

    @Test
    fun theRingAndTheCalendarNameTheStep() = runComposeUiTest {
        val days = listOf(HistoryColumn(0, DAY, 0.15f, 0.2f, 1f, 0f))
        setContent {
            MaterialTheme {
                Column {
                    DayRing(day, soil, 0, DAY, 0.04f, 0.5f, null, null, TimeZone.UTC, UnitFormatter.Metric, showStep = false)
                    CalendarHeatmap(days, soil, 0, 7 * DAY, {}, TimeZone.UTC, showStep = false)
                }
            }
        }
        awaitContent()
        onNodeWithContentDescription("00:00, 0.04 m³/m³, Dry").assertExists()
        onNodeWithContentDescription("average 0.04 m³/m³, Dry", substring = true, ignoreCase = true).assertExists()
        onNodeWithContentDescription("Thursday 1 January, 0.15 m³/m³, Moist").assertExists()
        onAllNodesWithContentDescription("0.0 m³/m³", substring = true).assertCountEquals(0)
    }

    /** The mean of an hour is a Float, and 0.1f is a little above 0.1. A bound belongs to the step below it. */
    @Test
    fun aMeanOnABoundReadsTheStepItBelongsTo() = runComposeUiTest {
        val bounds = listOf(hour(0, 0.1f), hour(1, 0.2f), hour(2, 0.4f)) + (3 until 24).map { hour(it, null) }
        setContent { MaterialTheme { BandColumnChart(bounds, soil, HistoryRange.DAY, 0, DAY, null, {}, zone = TimeZone.UTC) } }
        awaitContent()
        onNodeWithContentDescription("00:00, 0.10 m³/m³, Dry").assertExists()
        onNodeWithContentDescription("01:00, 0.20 m³/m³, Moist").assertExists()
        onNodeWithContentDescription("02:00, 0.40 m³/m³, Wet").assertExists()
    }

    @Test
    fun aDeclaredGuidelineIsDrawnAndNamed() = renderTests {
        val metric = ScaleFixture.metric(ScaleFixture.scale(guideline = 0.4))
        var frame: ChartDrawing? = null
        render {
            setContent {
                CompositionLocalProvider(LocalChartDrawRecorder provides { frame = it }) {
                    MaterialTheme {
                        Column {
                            BandColumnChart(day.map { c -> c.copy(mean = c.mean?.let { 0.04f }, max = null) }, metric, HistoryRange.DAY, 0, DAY, null, {}, zone = TimeZone.UTC)
                            Text(averagingNote(HistoryRange.DAY, metric))
                        }
                    }
                }
            }
            awaitContent()
            onAllNodes(hasText("Bars are hourly means. The dashed line is the guideline. The scale is made for means over 8 hours.")).assertCountEquals(1)
        }
        val drawn = checkNotNull(frame)
        assertEquals("Guideline value, 8 hours", drawn.labels.single { it.kind == LabelKind.GUIDE }.layout.layoutInput.text.text)
        assertEquals("0.4", drawn.labels.filter { it.kind == LabelKind.Y }.map { it.layout.layoutInput.text.text }.last().trimEnd('0'), "the axis reaches the guideline")
    }

    /** Simple never names WHO, on any scale cited to it, not only the two with moods. */
    @Test
    fun simpleNeverNamesWhoOnAnyScaleCitedToIt() = renderTests {
        val hours = listOf(hour(0, 20f), hour(1, 40f)) + (2 until 24).map { hour(it, null) }
        for (guideline in listOf(25.0, null)) {
            val no2 = ScaleFixture.whoCited(guideline)
            var frame: ChartDrawing? = null
            render {
                setContent {
                    CompositionLocalProvider(LocalChartDrawRecorder provides { if (it.labels.any { l -> l.kind == LabelKind.GUIDE }) frame = it }) {
                        MaterialTheme {
                            Column {
                                BandColumnChart(hours, no2, HistoryRange.DAY, 0, DAY, null, {}, zone = TimeZone.UTC, level = DetailLevel.SIMPLE)
                                Text(averagingNote(HistoryRange.DAY, no2, DetailLevel.SIMPLE))
                                DayRing(hours, no2, 0, DAY, 40f, 0.1f, null, null, TimeZone.UTC, UnitFormatter.Metric, showStep = false)
                                CalendarHeatmap(listOf(HistoryColumn(0, DAY, 40f, 40f, 1f, 0f)), no2, 0, 7 * DAY, {}, TimeZone.UTC, showStep = false)
                                metricInfo(listOf(no2), DetailLevel.SIMPLE).forEach { Text(it) }
                            }
                        }
                    }
                }
                awaitContent()
                onAllNodesWithContentDescription("WHO", substring = true).assertCountEquals(0)
                onAllNodesWithText("WHO", substring = true).assertCountEquals(0)
            }
            assertEquals(false, "WHO" in checkNotNull(frame).labels.single { it.kind == LabelKind.GUIDE }.layout.layoutInput.text.text)
        }
    }

    @Test
    fun detailedNamesTheStepsOfAnyScaleCitedToWho() = runComposeUiTest {
        val hours = listOf(hour(0, 20f)) + (1 until 24).map { hour(it, null) }
        setContent { MaterialTheme { BandColumnChart(hours, ScaleFixture.whoCited(), HistoryRange.DAY, 0, DAY, null, {}, zone = TimeZone.UTC) } }
        awaitContent()
        onNodeWithContentDescription("00:00, 20.0 µg/m³, Within the WHO guideline").assertExists()
    }

    private suspend fun infoTexts(metrics: List<MetricSpec>, level: DetailLevel, text: String): Int {
        var count = 0
        render {
            setContent { MaterialTheme { ArchiveCard(HistoryUiState(metric = metrics.first(), availableMetrics = metrics), level) } }
            awaitContent()
            onAllNodes(hasClickAction())[0].performClick()
            awaitContent()
            count = onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size
        }
        return count
    }

    /** Even in Simple, since its files are the only thing a person can do something about. */
    @Test
    fun aDayOverTheLimitsIsNamed() = renderTests {
        render {
            setContent { MaterialTheme { ArchiveCard(HistoryUiState(metric = soil, availableMetrics = listOf(soil), days = DaySpan(tooLarge = 1)), DetailLevel.SIMPLE) } }
            awaitContent()
            onNodeWithText("1 day has too many readings", substring = true).assertExists()
        }
    }

    @Test
    fun theInfoSheetSpeaksOfPmOnlyForAPmBoard() = renderTests {
        for (level in listOf(DetailLevel.SIMPLE, DetailLevel.DETAILED)) {
            assertEquals(0, infoTexts(listOf(soil), level, "PM2.5"))
            assertEquals(0, infoTexts(listOf(soil), level, "EPA"))
            assertEquals(1, infoTexts(listOf(AirMetrics.PM25_CORRECTED, soil), level, "PM2.5 and PM10 colours"))
            assertEquals(1, infoTexts(listOf(AirMetrics.PM25_CORRECTED, soil), level, "EPA"))
        }
        assertEquals(1, infoTexts(listOf(soil), DetailLevel.DETAILED, ScaleFixture.SOURCE))
    }

    /** A value too close to a bound shows "> 15". A screen reader gets a word for the sign, on every History view. */
    @Test
    fun aSignBesideABoundIsSpokenAsAWord() = runComposeUiTest {
        val pm = AirMetrics.PM25
        val near = 15.0004f
        val hours = listOf(hour(0, near)) + (1 until 24).map { hour(it, null) }
        val series = HistorySeries(pm, HistoryRange.DAY, 0, DAY, emptyList(), validRows = 100, expectedRows = 100, mean = near, max = near, binned = false)
        setContent {
            MaterialTheme {
                Column {
                    BandColumnChart(hours, pm, HistoryRange.DAY, 0, DAY, null, {}, zone = TimeZone.UTC)
                    DayRing(hours, pm, 0, DAY, near, 0.1f, null, null, TimeZone.UTC, UnitFormatter.Metric)
                    CalendarHeatmap(listOf(HistoryColumn(0, DAY, near, near, 1f, 0f)), pm, 0, 7 * DAY, {}, TimeZone.UTC)
                    SelectedColumn(hours.first(), hours, HistoryUiState(metric = pm, range = HistoryRange.DAY, zone = TimeZone.UTC), UnitFormatter.Metric, stepNamed = true)
                    Summary(series, UnitFormatter.Metric, stepNamed = true)
                }
            }
        }
        awaitContent()
        onAllNodesWithContentDescription(">", substring = true).assertCountEquals(0)
        onAllNodesWithContentDescription("00:00, above 15 µg/m³", substring = true).assertCountEquals(2)
        onNodeWithContentDescription("Thursday 1 January, above 15 µg/m³", substring = true).assertExists()
        onNodeWithContentDescription("average above 15 µg/m³", substring = true, ignoreCase = true).assertExists()
        onNodeWithContentDescription("average, above 15").assertExists()
        onNodeWithContentDescription("highest reading, above 15").assertExists()
        // The touched column still shows the sign and speaks the word.
        val touched = onNode(hasText("> 15", substring = true)).fetchSemanticsNode().config
        assertTrue("above 15" in touched[SemanticsProperties.ContentDescription].joinToString())
    }

    /** A copy of the WHO PM2.5 scale with a guideline of its own keeps its moods, and its line is not WHO's. */
    @Test
    fun aPmScaleWithAnotherGuidelineIsNotLabelledAsWho() = renderTests {
        val who = checkNotNull(AirMetrics.PM25.healthScale)
        for ((guideline, label, note) in listOf(
            Triple(who.guideline, "WHO 24 h guideline", "The dashed line is the WHO 24 hour guideline."),
            Triple(null, "WHO 24 h guideline", "The dashed line is the WHO 24 hour guideline."),
            Triple(25.0, "Guideline value, 24 hours", "The dashed line is the guideline"),
        )) {
            val metric = AirMetrics.PM25.copy(healthScale = who.copy(guideline = guideline))
            var frame: ChartDrawing? = null
            render {
                setContent {
                    CompositionLocalProvider(LocalChartDrawRecorder provides { frame = it }) {
                        MaterialTheme {
                            Column {
                                BandColumnChart(listOf(hour(0, 20f)), metric, HistoryRange.DAY, 0, DAY, null, {}, zone = TimeZone.UTC)
                                Text(averagingNote(HistoryRange.DAY, metric))
                            }
                        }
                    }
                }
                awaitContent()
                onNode(hasText(note, substring = true)).assertExists()
                onNodeWithContentDescription("00:00, 20.0 µg/m³, Fair", substring = true).assertExists()
            }
            assertEquals(label, checkNotNull(frame).labels.single { it.kind == LabelKind.GUIDE }.layout.layoutInput.text.text, "$guideline")
        }
    }

    private companion object {
        const val HOUR = 3_600L
        const val DAY = 24 * HOUR
    }
}
