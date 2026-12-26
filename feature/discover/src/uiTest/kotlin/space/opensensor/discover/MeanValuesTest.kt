package space.opensensor.discover

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import space.opensensor.data.history.LatestReading
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics
import space.opensensor.publicfeed.CellRow
import space.opensensor.publicfeed.CellScale
import space.opensensor.publicfeed.CellStat
import space.opensensor.publicfeed.DiscoverCollection
import space.opensensor.publicfeed.FeedProperty
import space.opensensor.publicfeed.FeedWindow
import space.opensensor.publicfeed.StepScale
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import space.opensensor.units.UnitFormatter
import space.opensensor.units.UnitSystem
import kotlin.test.Test
import kotlin.test.assertTrue

/** The means of public areas read by the average rule of History, in the area list and both cell sheets. */
@OptIn(ExperimentalTestApi::class)
class MeanValuesTest {
    init {
        AirFamily.install()
    }

    private val pm25 = FeedProperty("pm25", "PM2.5", "µg/m³", "Air", scale = DiscoverCollection.BUNDLED.scale("pm25"))
    private val pressure = FeedProperty("pressure", "Pressure", "hPa", "Weather")

    private fun state(property: FeedProperty, value: Double, others: List<FeedProperty> = emptyList(), open: Boolean = false): DiscoverUiState {
        val row = CellRow(1L, devices = 1, updatedEpochMs = 0L, stats = (listOf(property) + others).associate { it.id to CellStat(1, value, value, value) })
        val scale = property.scale?.let { StepScale.of(property.id, it) }?.let { CellScale.Steps(it) }
        return DiscoverUiState(
            loading = false,
            publicSensors = true,
            windows = listOf(FeedWindow.DAY),
            dictionary = listOf(property) + others,
            ranked = listOf(property) + others,
            property = property,
            scale = scale,
            rows = listOf(row),
            selected = row.takeIf { open },
            selectedWindows = if (open) mapOf(FeedWindow.DAY to row) else emptyMap(),
        )
    }

    private val temperature = FeedProperty("temperature", "Temperature", "°C", "Weather")

    /** Everything a screen reader can read, the text or the description of each node that has its semantics. */
    private fun ComposeUiTest.spoken(): List<String> = onAllNodes(SemanticsMatcher("any") { true }).fetchSemanticsNodes().flatMap { node ->
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
    }

    private suspend fun spokenOn(state: DiscoverUiState, simple: Boolean, system: UnitSystem = UnitSystem.METRIC, direction: LayoutDirection = LayoutDirection.Ltr): List<String> {
        var result = emptyList<String>()
        render {
            setContent {
                CompositionLocalProvider(LocalDiscoverUnits provides UnitFormatter(system), LocalLayoutDirection provides direction) {
                    MaterialTheme {
                        Column(Modifier.width(360.dp)) {
                            SheetContent(
                                state, discoverStrings(thisYear = 2026), simple = simple, showAll = false, infoButton = { _, _ -> },
                                onAddSensor = {}, onExplore = {}, onPickProperty = {}, onShowProperty = {}, onRetry = {}, onRetryLoad = {}, onTurnOn = {},
                                onPickCell = {}, onPickOwn = {}, highlight = null, clearSignal = 0, onHighlight = {}, now = 0L,
                            )
                        }
                    }
                }
            }
            awaitContent()
            result = spoken()
        }
        return result
    }

    private fun assertReads(expected: String, never: String, state: (Boolean) -> DiscoverUiState, system: UnitSystem = UnitSystem.METRIC) = renderTests {
        for (open in listOf(false, true)) {
            for (simple in listOf(false, true)) {
                val all = spokenOn(state(open), simple, system)
                assertTrue(all.any { expected in it }, "open $open simple $simple has no '$expected' in $all")
                assertTrue(all.none { never in it }, "open $open simple $simple reads '$never' in $all")
            }
        }
    }

    @Test
    fun aMeanNeverContradictsItsStep() = assertReads("15.04", "15.0 µg", { state(pm25, 15.04, open = it) })

    @Test
    fun aSignBesideABoundIsSpokenAsAWord() = assertReads("above 15", ">", { state(pm25, 15.0004, open = it) })

    @Test
    fun aWholeMeanFrom100UpHasNoDecimals() = assertReads("1013 hPa", "1013.2", { state(pressure, 1013.25, open = it) })

    @Test
    fun anImperialMeanKeepsThePrecisionOfItsProperty() = assertReads("29.92", "29.921", { state(pressure, 1013.25, open = it) }, UnitSystem.IMPERIAL)

    /** A line read from right to left draws °C with marks around it ([space.opensensor.designsystem.drawnUnit]), which no screen reader gets. */
    @Test
    fun aDegreeUnitIsReadWithoutMarksInBothDirections() = renderTests {
        val states = listOf(21.5, -5.2).flatMap { listOf(state(temperature, it), state(temperature, it, open = true), state(pressure, it, others = listOf(temperature), open = true)) }
        for (direction in LayoutDirection.entries) {
            for (simple in listOf(false, true)) {
                for (state in states) {
                    val all = spokenOn(state, simple, direction = direction)
                    assertTrue(all.any { "°C" in it }, "$direction simple $simple has no °C in $all")
                    assertTrue(all.none { text -> text.any { it in '\u2066'..'\u2069' } }, "$direction simple $simple reads a mark in $all")
                }
            }
        }
    }

    @Test
    fun theOtherMeasurementsOfACellFollowTheSameRule() = renderTests {
        for (simple in listOf(false, true)) {
            val all = spokenOn(state(pressure, 15.0004, others = listOf(pm25), open = true), simple)
            assertTrue(all.any { "above 15" in it } && all.none { '>' in it }, "simple $simple reads $all")
        }
    }

    @Test
    fun theNewestReadingOfAnOwnSensorFollowsTheSameRule() = renderTests {
        val pin = OwnPin(OwnThing("own", "Balcony", "88754e6499fffff", 0L), 5.6, -0.2, 1L)
        for ((value, expected) in listOf(15.04f to "15.04 µg/m³", 15.0004f to "above 15 µg/m³", 22f to "22.0 µg/m³")) {
            val own = state(pressure, 1013.25).copy(own = listOf(pin), ownStatus = mapOf("own" to OwnStatus(LatestReading(0L, value, AirMetrics.PM25))))
            for (simple in listOf(false, true)) {
                val all = spokenOn(own, simple)
                assertTrue(all.any { expected in it } && all.none { '>' in it }, "simple $simple has no '$expected' in $all")
            }
        }
    }

    @Test
    fun aMeanKeepsTheDecimalsItsPropertyDeclares() =
        assertReads("0.013 ppm", "0.01 ", { state(FeedProperty("no2", "NO2", "ppm", "Air", precision = 0.001), 0.013, open = it) })

    /** A value just past the end of the step axis is named by the chart, and its sign is spoken too. */
    @Test
    fun aValuePastTheAxisIsSpokenWithoutASign() = runComposeUiTest {
        val scale = CellScale.Steps(checkNotNull(StepScale.of("pm25", checkNotNull(pm25.scale))))
        setContent { MaterialTheme { SpreadChart(List(60) { 10.0 } + 75.0004, pm25, scale, discoverStrings()) } }
        awaitContent()
        val all = spoken()
        assertTrue(all.any { "above 75" in it } && all.none { '>' in it }, "reads $all")
    }
}
