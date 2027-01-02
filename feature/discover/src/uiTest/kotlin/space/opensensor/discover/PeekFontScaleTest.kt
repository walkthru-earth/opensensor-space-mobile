package space.opensensor.discover

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.designsystem.rememberBrandTypography
import space.opensensor.model.LocalizedText
import space.opensensor.model.Scale
import space.opensensor.model.ScaleStep
import space.opensensor.publicfeed.CellRow
import space.opensensor.publicfeed.CellStat
import space.opensensor.publicfeed.FeedProperty
import space.opensensor.publicfeed.StepScale
import space.opensensor.uitest.awaitContent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The peek on a 280 dp phone at 200 percent font. The chart title is not cut (#116) and the public
 * sensors off state shows its whole line and its button, in English and in Arabic (Cairo, right to
 * left). At font scale 1 the chart's axis ends inside the peek (#114). Rendered headless on the iOS
 * simulator and in a browser.
 */
@OptIn(ExperimentalTestApi::class)
class PeekFontScaleTest {
    private val pm25 = FeedProperty("pm25", "PM2.5", "µg/m³", "Air")

    private suspend fun ComposeUiTest.atLargeFont(content: @Composable () -> Unit) {
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 2f, fontScale = 2f)) {
                MaterialTheme {
                    // The sheet keeps 20 dp each side, as in SheetContent.
                    Column(Modifier.width(280.dp).padding(horizontal = 20.dp)) { content() }
                }
            }
        }
        awaitContent()
    }

    /** values-ar discover_public_off and discover_public_turn_on. DiscoverLabelsLocaleTest checks the catalogue still says this. */
    private val arabicOff = "المستشعرات العامة متوقفة، لذا لا تستخدم الخريطة الإنترنت"
    private val arabicTurnOn = "تشغيل المستشعرات العامة"

    private suspend fun ComposeUiTest.inArabicAtLargeFont(content: @Composable () -> Unit) {
        setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(density = 2f, fontScale = 2f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                OpenSensorTheme(darkTheme = false, typography = rememberBrandTypography(arabicScript = true), reduceMotion = true) {
                    Column(Modifier.width(280.dp).padding(horizontal = 20.dp)) { content() }
                }
            }
        }
        awaitContent()
    }

    private fun ComposeUiTest.layoutOf(text: String): TextLayoutResult {
        val out = mutableListOf<TextLayoutResult>()
        onNode(hasText(text, substring = true), useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(out)
        return out.single()
    }

    private fun ComposeUiTest.assertWhole(text: String) {
        val layout = layoutOf(text)
        assertEquals(1, layout.lineCount, "$text is on one line")
        assertFalse(layout.hasVisualOverflow, "$text is cut")
        assertFalse(layout.isLineEllipsized(0), "$text is ellipsized")
    }

    /** Every line of [text] is shown, on as many lines as it needs. */
    private fun ComposeUiTest.assertWraps(text: String) = assertFalse(layoutOf(text).hasVisualOverflow, "$text is cut")

    @Test
    fun theChartTitleIsNotCut() = runComposeUiTest {
        atLargeFont { ChartTitle(pm25, discoverStrings(), DiscoverUiState()) }
        assertWhole("µg/m³")
    }

    @Test
    fun theTitleOfAnAreaKeepsEveryPartOnOneLine() = runComposeUiTest {
        var strings: DiscoverStrings? = null
        atLargeFont { ChartTitle(pm25, discoverStrings().also { strings = it }, DiscoverUiState(), trailing = "min 26.1  max 26.1") }
        val window = "${strings!!.avg}  ${windowLabel(DiscoverUiState().window, strings!!)}"
        for (part in listOf("µg/m³", window, "min 26.1  max 26.1")) {
            val layout = layoutOf(part)
            assertEquals(1, layout.lineCount, "$part is on one line")
            assertFalse(layout.isLineEllipsized(0), "$part is ellipsized")
        }
        val boxes = listOf("µg/m³", window, "min 26.1  max 26.1").map { onNode(hasText(it, substring = true), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot }
        for (i in boxes.indices) for (j in 0 until i) assertFalse(boxes[i].overlaps(boxes[j]), "${boxes[i]} and ${boxes[j]}")
    }

    /** Between 280 and 420 dp phones, from the default font to twice its size, no part is squeezed, cut or touched by another. */
    @Test
    fun theTitleOfAnAreaIsNeverSqueezedAtAnyWidthOrScale() = runComposeUiTest {
        var arabic by mutableStateOf(false)
        var width by mutableStateOf(280)
        var scale by mutableStateOf(1f)
        // The Arabic catalogue's own words, checked by DiscoverLabelsLocaleTest.
        val english = listOf("PM2.5 raw  µg/m³", "avg  Latest day", "min 12.3  max 145.6")
        val parts = { if (arabic) ARABIC_TITLE else english }
        setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(density = 2f, fontScale = scale),
                LocalLayoutDirection provides if (arabic) LayoutDirection.Rtl else LayoutDirection.Ltr,
            ) {
                OpenSensorTheme(darkTheme = false, typography = rememberBrandTypography(arabicScript = arabic), reduceMotion = true) {
                    Column(Modifier.width(width.dp).padding(horizontal = 20.dp).testTag(TITLE)) {
                        val (title, window, note) = parts()
                        ChartTitleLine(title, window, note)
                    }
                }
            }
        }
        var ownLine = 0
        var oneLine = 0
        for (language in listOf(false, true)) {
            for (s in listOf(1f, 1.15f, 1.3f, 1.5f, 2f)) {
                for (w in 280..420 step 10) {
                    arabic = language
                    scale = s
                    width = w
                    awaitContent()
                    val at = "at $w dp, scale $s, ${if (language) "ar" else "en"}"
                    for (part in parts()) {
                        val layout = layoutOf(part)
                        assertEquals(1, layout.lineCount, "$part is on one line $at")
                        assertFalse(layout.isLineEllipsized(0), "$part is ellipsized $at")
                    }
                    val line = onNodeWithTag(TITLE).fetchSemanticsNode().boundsInRoot
                    val boxes = parts().map { onNode(hasText(it), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot }
                    for (i in boxes.indices) {
                        for (j in 0 until i) {
                            val (a, b) = boxes[j] to boxes[i]
                            assertFalse(a.overlaps(b), "$a and $b $at")
                            val gap = maxOf(b.left - a.right, a.left - b.right)
                            if (a.bottom > b.top) assertTrue(gap >= 8 * 2f - 1f, "the parts are $gap px apart $at")
                        }
                    }
                    val (title, _, note) = boxes
                    val toStart = if (language) line.right - note.right else note.left - line.left
                    val toEnd = if (language) note.left - line.left else line.right - note.right
                    if (note.top >= title.bottom) {
                        ownLine++
                        assertEquals(0f, minOf(toStart, toEnd), 1f, "the note starts its line or ends it $at")
                    } else {
                        oneLine++
                        assertEquals(0f, toEnd, 1f, "the note ends the line $at")
                    }
                }
            }
        }
        assertTrue(ownLine > 0 && oneLine > 0, "the sweep has both layouts, $ownLine and $oneLine")
    }

    /** The step name under a measurement is a sentence. It wraps at the user's size, a label would shrink it to a third. */
    @Test
    fun aStepNameKeepsTheUsersFullSize() = runComposeUiTest {
        val name = "Within interim target 3 of the World Health Organization"
        val step = ScaleStep(null, LocalizedText(mapOf("en" to name)), "3A7CA5")
        val steps = checkNotNull(StepScale.of("pm25", Scale("long-name", "https://example.org/scale", listOf(step), unit = "ug/m3", period = "P1D")))
        val range = MetricRange(pm25, 26.1, min = null, max = null, domain = ChartDomain(0.0, 37.5), color = 0xFF3366CC.toInt(), steps = steps, step = 0)
        var size = 0f
        atLargeFont {
            size = MaterialTheme.typography.bodySmall.fontSize.value
            RangeRow(range, discoverStrings(), onClick = {})
        }
        assertEquals(size, layoutOf(name).layoutInput.style.fontSize.value, 0.01f)
        assertWraps(name)
    }

    @Test
    fun theFirstRunActionsKeepTheirWordsWhole() = runComposeUiTest {
        atLargeFont { FirstRunCard(DiscoverUiState(firstRun = true, loading = false), discoverStrings(), onAddSensor = {}, onExplore = {}) }
        assertWhole("Add your sensor")
        assertWhole("Explore")
    }

    @Test
    fun publicSensorsOffShowsItsWholeLineAndItsButtonTurnsThemOn() = runComposeUiTest {
        var strings: DiscoverStrings? = null
        var turnedOn = 0
        atLargeFont {
            val s = discoverStrings().also { strings = it }
            SheetContent(
                DiscoverUiState(publicSensors = false, loading = false), s, simple = true, showAll = false, infoButton = { _, _ -> },
                onAddSensor = {}, onExplore = {}, onPickProperty = {}, onShowProperty = {}, onRetry = {}, onRetryLoad = {}, onTurnOn = { turnedOn++ },
                onPickCell = {}, onPickOwn = {}, highlight = null, clearSignal = 0, onHighlight = {}, now = 0L,
            )
        }
        assertWraps(strings!!.publicOff)
        assertWraps(strings!!.publicTurnOn)
        onNodeWithText(strings!!.publicTurnOn).performScrollTo().performClick()
        assertEquals(1, turnedOn)
    }

    @Test
    fun theChartsAxisEndsInsideThePeekAtFontScale1() = runComposeUiTest {
        val rows = listOf(8.0, 12.0, 14.0, 22.0, 35.0).mapIndexed { i, v ->
            CellRow(i.toLong(), devices = 3, updatedEpochMs = 0L, stats = mapOf("pm25" to CellStat(3, v, null, null)))
        }
        val state = DiscoverUiState(loading = false, publicSensors = true, dictionary = listOf(pm25), property = pm25, rows = rows, newestUpdateEpochMs = 0L)
        setContent {
            // The test's own density, so the bounds below read back in dp, at font scale 1.
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1f)) {
                OpenSensorTheme(darkTheme = false, reduceMotion = true) {
                    // The peek as BottomSheetScaffold lays it out, the handle on top of the sheet body.
                    Column(Modifier.width(360.dp).testTag(PEEK)) {
                        val strings = discoverStrings()
                        SheetHandle(open = false, strings = strings, onToggle = {})
                        SheetContent(
                            state, strings, simple = false, showAll = false, infoButton = { _, _ -> },
                            onAddSensor = {}, onExplore = {}, onPickProperty = {}, onShowProperty = {}, onRetry = {}, onRetryLoad = {}, onTurnOn = {},
                            onPickCell = {}, onPickOwn = {}, highlight = null, clearSignal = 0, onHighlight = {}, now = 0L,
                        )
                    }
                }
            }
        }
        awaitContent()
        val top = onNodeWithTag(PEEK).fetchSemanticsNode().boundsInRoot.top
        // The chart, the node whose actions pin its bars, ends at its axis. The area's own band only shows on a cell.
        val chart = onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val axisEnd = with(density) { (chart.bottom - top).toDp() }
        assertTrue(axisEnd <= PEEK_HEIGHT, "the axis ends at $axisEnd, below the $PEEK_HEIGHT peek")
    }

    @Test
    fun theArabicPublicSensorsOffStateIsNotCut() = runComposeUiTest {
        inArabicAtLargeFont { PublicOff(arabicOff, arabicTurnOn, onTurnOn = {}) }
        assertWraps(arabicOff)
        assertWraps(arabicTurnOn)
    }

    private companion object {
        const val PEEK = "peek"
        const val TITLE = "title"
        val ARABIC_TITLE = listOf("PM2.5 خام  µg/m³", "متوسط  آخر يوم", "أدنى 12.3  أعلى 145.6")
    }
}
