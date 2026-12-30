package space.opensensor.discover

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.WhoGuidelines
import space.opensensor.model.LocalizedText
import space.opensensor.model.Scale
import space.opensensor.model.ScaleStep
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
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Simple never names WHO on a public area, and the legend names WHO only for a line that is WHO's. */
@OptIn(ExperimentalTestApi::class)
class WhoWordsTest {
    init {
        AirFamily.install()
    }

    private fun step(upper: Double?, name: String) = ScaleStep(upper, LocalizedText(mapOf("en" to name)), "3A7CA5")

    /** A scale cited to WHO that is not one of the two PM ones, as WHO 2021 nitrogen dioxide would be. */
    private val no2Scale = Scale(
        "who-2021-no2",
        WhoGuidelines.URL,
        listOf(step(25.0, "Within the WHO guideline"), step(50.0, "Within WHO interim target 2"), step(null, "Above every WHO target")),
        unit = "ug/m3",
        period = "P1D",
        guideline = 25.0,
    )
    private val pmScale = checkNotNull(DiscoverCollection.BUNDLED.scale("pm25"))

    private fun property(id: String, scale: Scale) = FeedProperty(id, id, "µg/m³", "Air", scale = scale)

    private fun steps(property: FeedProperty) = CellScale.Steps(checkNotNull(StepScale.of(property.id, checkNotNull(property.scale))))

    /** Every text and description on the tree of [content]. */
    private suspend fun words(content: @Composable () -> Unit): List<String> {
        var result = emptyList<String>()
        render {
            setContent { MaterialTheme { Column(Modifier.width(360.dp)) { content() } } }
            awaitContent()
            result = onAllNodes(SemanticsMatcher("any") { true }, useUnmergedTree = true).fetchSemanticsNodes().flatMap { node ->
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            }
        }
        return result
    }

    /** The legend with its info sheet written out below it. */
    private suspend fun legend(property: FeedProperty, simple: Boolean, window: FeedWindow = FeedWindow.DAY, daily: Boolean = true) = words {
        MapLegend(property, steps(property), window, discoverStrings(thisYear = 2026), { info, _ -> Text(info.title + info.body.joinToString()) }, daily, simple)
    }

    private suspend fun sheet(property: FeedProperty, simple: Boolean, open: Boolean) = words { AreaList(property, simple, open) }

    @Composable
    private fun AreaList(property: FeedProperty, simple: Boolean, open: Boolean = false) {
        val rows = listOf(20.0, 40.0, 60.0).mapIndexed { i, v -> CellRow(i + 1L, devices = 1, updatedEpochMs = 0L, stats = mapOf(property.id to CellStat(1, v, v, v))) }
        val state = DiscoverUiState(
            loading = false,
            publicSensors = true,
            windows = listOf(FeedWindow.DAY),
            dictionary = listOf(property),
            ranked = listOf(property),
            property = property,
            scale = steps(property),
            rows = rows,
            selected = rows[0].takeIf { open },
            selectedWindows = if (open) mapOf(FeedWindow.DAY to rows[0]) else emptyMap(),
        )
        SheetContent(
            state, discoverStrings(thisYear = 2026), simple = simple, showAll = false, infoButton = { _, _ -> },
            onAddSensor = {}, onExplore = {}, onPickProperty = {}, onShowProperty = {}, onRetry = {}, onRetryLoad = {}, onTurnOn = {},
            onPickCell = {}, onPickOwn = {}, highlight = null, clearSignal = 0, onHighlight = {}, now = 0L,
        )
    }

    @Test
    fun simpleNeverNamesWhoInTheListOrTheCell() = renderTests {
        val no2 = property("no2", no2Scale)
        for (open in listOf(false, true)) {
            val all = sheet(no2, simple = true, open = open)
            assertTrue(all.any { "20.0" in it } && all.none { "WHO" in it }, "open $open reads $all")
            assertTrue(sheet(no2, simple = false, open = open).any { "Within the WHO guideline" in it }, "Detailed names the step")
        }
    }

    /** The step colour never stands alone. Simple has no name for a step of [no2Scale], so its rows show no dot. */
    @Test
    fun aStepColourShowsOnlyBesideItsName() {
        val no2 = steps(property("no2", no2Scale))
        val other = steps(property("no2", no2Scale.copy(source = "https://example.org/scale")))
        assertNull(rowColour(no2, 20.0, simple = true))
        for (named in listOf(rowColour(no2, 20.0, simple = false), rowColour(other, 20.0, simple = true), rowColour(steps(property("pm25", pmScale)), 20.0, simple = true))) {
            assertNotNull(named)
        }
    }

    @Test
    fun simpleListRowsOfAnotherWhoScaleDrawNoStepColour() = renderTests {
        assertTrue(drawsStepColour(property("no2", no2Scale.copy(source = "https://example.org/scale"))), "a named step keeps its dot")
        assertFalse(drawsStepColour(property("no2", no2Scale)))
    }

    /** Whether the list of areas in Simple, which has no chart for this scale, draws the step colour. */
    private suspend fun drawsStepColour(property: FeedProperty): Boolean {
        var found = false
        render {
            setContent { MaterialTheme { Column(Modifier.width(360.dp)) { AreaList(property, simple = true) } } }
            awaitContent()
            val pixels = onRoot().captureToImage().toPixelMap()
            found = (0 until pixels.height).any { y -> (0 until pixels.width).any { x -> pixels[x, y] == Color(0xFF3A7CA5) } }
        }
        return found
    }

    @Test
    fun simpleStillNamesTheStepsOfAnyOtherScale() = renderTests {
        val other = property("no2", no2Scale.copy(source = "https://example.org/scale", steps = listOf(step(25.0, "Low"), step(null, "High"))))
        assertTrue(sheet(other, simple = true, open = false).any { it == "Low" })
        assertTrue(legend(other, simple = true).any { "Low" in it })
    }

    @Test
    fun theSimpleLegendOfAnotherWhoScaleReadsItsEdgesWithoutWho() = renderTests {
        val all = legend(property("no2", no2Scale), simple = true)
        assertTrue(all.none { "WHO" in it }, "reads $all")
        assertTrue(all.any { "25.0, 50.0 µg/m³" in it }, "the edges are read in $all")
        assertTrue(legend(property("no2", no2Scale), simple = false).any { "Within the WHO guideline" in it })
    }

    @Test
    fun theLegendNamesTheWhoGuidelineOnlyWhereTheLineIs() = renderTests {
        for (window in listOf(FeedWindow.DAY, FeedWindow.WEEK)) {
            for (daily in listOf(false, true)) {
                val who = legend(property("pm25", pmScale), simple = false, window, daily)
                assertTrue(who.any { "WHO 24-hour guideline" in it }, "reads $who")
                val other = legend(property("pm25", pmScale.copy(guideline = 25.0)), simple = false, window, daily)
                assertTrue(other.none { "WHO 24-hour guideline" in it || "WHO air quality guideline" in it }, "reads $other")
                assertTrue(other.any { it == "Published scale" }, "reads $other")
            }
        }
    }
}
