package space.opensensor.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import space.opensensor.data.ble.TransportKind
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Labels fit to one line and no text splits a word (docs/cross-platform-guide.md, "Text scaling and
 * wrapping", #142, #143, #144). Rendered on the iOS simulator and in a browser with the bundled Quicksand and Cairo
 * faces, at font scale 1.0, 2.0 and 3.1, on 280 and 360 dp, in English and in Arabic right to left.
 */
@OptIn(ExperimentalTestApi::class)
class FitTextLayoutTest {
    private class Setup(val fontScale: Float, val width: Dp, val arabic: Boolean) {
        override fun toString() = "scale=$fontScale width=$width ${if (arabic) "ar" else "en"}"
    }

    private val setups = listOf(1f, 2f, 3.1f).flatMap { scale ->
        listOf(280.dp, 360.dp).flatMap { width -> listOf(false, true).map { Setup(scale, width, it) } }
    }

    private val english = listOf("Discover", "My devices", "Settings")
    private val arabic = listOf("استكشاف", "أجهزتي", "الإعدادات")

    @Composable
    private fun Scene(setup: Setup, content: @Composable () -> Unit) {
        CompositionLocalProvider(
            LocalDensity provides Density(2f, setup.fontScale),
            LocalLayoutDirection provides if (setup.arabic) LayoutDirection.Rtl else LayoutDirection.Ltr,
        ) {
            OpenSensorTheme(darkTheme = false, typography = rememberBrandTypography(arabicScript = setup.arabic), reduceMotion = true) {
                Box(Modifier.width(setup.width)) { content() }
            }
        }
    }

    private fun ComposeUiTest.layoutOf(text: String): TextLayoutResult = onNode(hasText(text), useUnmergedTree = true).layout()

    private fun SemanticsNodeInteraction.layout(): TextLayoutResult {
        val out = mutableListOf<TextLayoutResult>()
        fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(out)
        return out.single()
    }

    /**
     * The size the text was drawn at, in px. The layout input keeps the style's own size under
     * autoSize, so the first line's width is compared with the same words measured at 100 px. A browser
     * rounds the width of each letter, so there it is the largest size near that which draws this width.
     */
    @Suppress("DEPRECATION") // The process locale, as the constructor without a LocaleList used.
    private fun TextLayoutResult.fontPx(): Float {
        val measurer = TextMeasurer(createFontFamilyResolver(), LocaleList.current, layoutInput.density, layoutInput.layoutDirection)
        val firstLine = layoutInput.text.subSequence(0, getLineEnd(0, visibleEnd = true))
        fun widthAt(px: Float) = with(layoutInput.density) {
            measurer.measure(firstLine, layoutInput.style.copy(fontSize = px.toSp()), softWrap = false).let { it.getLineRight(0) - it.getLineLeft(0) }
        }
        val drawn = getLineRight(0) - getLineLeft(0)
        val linear = 100f * drawn / widthAt(100f)
        return (50 downTo -50).map { linear * (1 + it / 1000f) }.firstOrNull { abs(widthAt(it) - drawn) < 0.02f } ?: linear
    }

    @Test
    fun bottomBarLabelsStayOnOneLineAtNoLessThanTheirOneScaleSize() = renderTests {
        for (setup in setups) {
            val labels = if (setup.arabic) arabic else english
            render {
                lateinit var style: TextStyle
                setContent {
                    Scene(setup) {
                        style = MaterialTheme.typography.labelMedium
                        BrandBottomBar(labels.map { BottomBarTab(it, it, AppIcons.Outlined.Map) }, selected = labels[1], onSelect = {})
                    }
                }
                awaitContent()
                val oneScalePx = style.fontSize.value * 2f
                for (label in labels) {
                    val layout = layoutOf(label)
                    assertEquals(1, layout.lineCount, "$label lines at $setup")
                    assertFalse(layout.hasVisualOverflow, "$label overflows at $setup")
                    assertTrue(layout.fontPx() >= oneScalePx - 0.5f, "$label ${layout.fontPx()} px >= 1.0 size $oneScalePx px at $setup")
                }
                val sizes = labels.map { layoutOf(it).fontPx() }
                assertTrue(sizes.max() - sizes.min() < 1f, "one size for every tab, not $sizes at $setup")
            }
        }
    }

    @Test
    fun aLabelThatFitsKeepsTheUsersFullSize() = runComposeUiTest {
        setContent { Scene(Setup(2f, 360.dp, arabic = false)) { FitText("Map", style = TextStyle(fontSize = 12.sp)) } }
        awaitContent()
        val layout = layoutOf("Map")
        assertEquals(48f, layout.fontPx(), 0.5f, "12 sp at scale 2.0 and density 2")
    }

    @Test
    fun aThingTitleOrAScreenTitleNeverSplitsAWord() = renderTests {
        // The thing name beside the header actions (#143) and the Arabic My devices title (#144).
        for (setup in setups) {
            val title = if (setup.arabic) "أجهزتي" else "OS-7500"
            render {
                setContent { Scene(setup) { Box(Modifier.width(110.dp)) { FitText(title, style = MaterialTheme.typography.headlineMedium) } } }
                awaitContent()
                val layout = layoutOf(title)
                assertEquals(1, layout.lineCount, "$title lines at $setup")
                assertFalse(layout.hasVisualOverflow, "$title cut at $setup")
            }
        }
    }

    @Test
    fun bodyTextAtLargeScaleBreaksOnlyBetweenWords() = renderTests {
        val en = "Notifications appear when synchronisation of every archive completes successfully overnight"
        val ar = "تظهر الإشعارات عندما تكتمل مزامنة جميع الأرشيفات بنجاح أثناء الليل"
        for (setup in setups.filter { it.fontScale == 3.1f }) {
            val text = if (setup.arabic) ar else en
            render {
                lateinit var style: TextStyle
                setContent {
                    Scene(setup) {
                        style = MaterialTheme.typography.bodyMedium
                        BodyText(text, style = style)
                    }
                }
                awaitContent()
                val layout = layoutOf(text)
                assertTrue(layout.lineCount > 1, "wraps at $setup")
                assertFalse(breaksInsideWord(layout), "line ends ${(0 until layout.lineCount).map { layout.getLineEnd(it) }} at $setup")
                // Full user size unless a single word is wider than the line.
                assertTrue(layout.fontPx() >= style.fontSize.value * 2f, "body keeps at least its 1.0 size at $setup")
            }
        }
    }

    @Test
    fun aWordWiderThanTheLineShrinksInsteadOfSplitting() = renderTests {
        for (setup in setups.filter { it.fontScale == 3.1f && it.width == 280.dp }) {
            val text = if (setup.arabic) "تتم المزامنة والمسؤوليات" else "Archive synchronisation"
            render {
                lateinit var style: TextStyle
                setContent {
                    Scene(setup) {
                        style = MaterialTheme.typography.bodyMedium
                        Box(Modifier.width(150.dp)) { BodyText(text, style = style) }
                    }
                }
                awaitContent()
                val layout = layoutOf(text)
                assertFalse(breaksInsideWord(layout), "line ends ${(0 until layout.lineCount).map { layout.getLineEnd(it) }} at $setup")
                assertTrue(layout.fontPx() < style.fontSize.value * 2f * setup.fontScale, "shrinks below the user's size at $setup")
            }
        }
    }

    @Test
    fun aLabelTooLongForItsFloorWrapsBetweenWordsAtTheFloor() = runComposeUiTest {
        val text = "Sync every sensor now"
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(2f, 1f)) {
                MaterialTheme { Column(Modifier.width(90.dp)) { FitText(text, style = TextStyle(fontSize = 14.sp)) } }
            }
        }
        awaitContent()
        val layout = layoutOf(text)
        assertEquals(2, layout.lineCount)
        assertFalse(breaksInsideWord(layout))
        assertEquals(14f * 2f * FitTextLimits.FloorFraction, layout.fontPx(), 0.5f, "wraps at the floor, never smaller")
    }

    @Test
    fun aCutLabelStillReadsInFull() = runComposeUiTest {
        val text = "Particulate matter two point five micrometres"
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(2f, 2f)) {
                MaterialTheme { Box(Modifier.width(60.dp)) { FitText(text, style = TextStyle(fontSize = 14.sp), maxLines = 1) } }
            }
        }
        awaitContent()
        onNode(hasText(text), useUnmergedTree = true).assert(hasText(text))
    }

    @Test
    fun aDisplayNumeralWrapsAtItsTokenFloorNotAtItsClampedSize() = renderTests {
        // brandTypography clamps displaySmall to 21.6 sp at scale 2.0 and 13.9 sp at 3.1. Its 1.0 size
        // is still 32 dp, so a line too narrow for both numbers at 27.2 dp wraps there instead of
        // shrinking toward 85 percent of the clamped size.
        val text = "1234 5678"
        val floorPx = 32f * 2f * 0.85f
        for (scale in listOf(2f, 3.1f)) {
            render {
                setContent {
                    Scene(Setup(scale, 360.dp, arabic = false)) {
                        val style = MaterialTheme.typography.displaySmall
                        val measurer = rememberTextMeasurer()
                        val oneLineAtFloor = with(LocalDensity.current) {
                            measurer.measure(text, style.wordSafe(heading = true).copy(fontSize = floorPx.toSp()), softWrap = false).size.width.toDp()
                        }
                        Box(Modifier.width(oneLineAtFloor * 0.9f)) { FitText(text, style = style) }
                    }
                }
                awaitContent()
                val layout = layoutOf(text)
                assertEquals(2, layout.lineCount, "wraps between the numbers at scale $scale")
                assertFalse(breaksInsideWord(layout), "scale $scale")
                assertTrue(layout.fontPx() >= floorPx - 0.5f, "${layout.fontPx()} px >= floor $floorPx px at scale $scale")
            }
        }
    }

    @Test
    fun noLineEverEndsInsideAWordAtAnyWidth() = renderTests {
        val texts = listOf("Synchronisation", "Archive synchronisation", "OS-7500 thing", "المزامنة والمسؤوليات")
        val widths = (24..360 step 8).map { it.dp }
        for (scale in listOf(1f, 2f)) {
            for (text in texts) {
                render {
                    var width by mutableStateOf(widths.first())
                    setContent {
                        Scene(Setup(scale, 360.dp, arabic = text.first() !in 'A'..'z')) {
                            Box(Modifier.width(width)) { FitText(text, style = TextStyle(fontSize = 14.sp)) }
                        }
                    }
                    awaitContent()
                    // Wider then narrower, so a label cut at one width is fitted again at the next.
                    for (w in widths + widths.reversed()) {
                        width = w
                        awaitContent()
                        val layout = layoutOf(text)
                        val ends = (0 until layout.lineCount).map { layout.getLineEnd(it) }
                        assertFalse(breaksInsideWord(layout), "$text line ends $ends at $w scale $scale")
                        assertTrue(layout.lineCount <= FitTextLimits.LabelMaxLines, "$text lines at $w scale $scale")
                        onNode(hasText(text), useUnmergedTree = true).assert(hasText(text))
                    }
                }
            }
        }
    }

    @Test
    fun aWordThatFitsAtHalfSizeStaysWholeOnOneLine() = runComposeUiTest {
        // "Synchronisation" at 14 sp needs well under 60 dp at half size, so it stays whole and uncut.
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(2f, 1f)) {
                MaterialTheme { Box(Modifier.width(60.dp)) { FitText("Synchronisation", style = TextStyle(fontSize = 14.sp)) } }
            }
        }
        awaitContent()
        val layout = layoutOf("Synchronisation")
        assertEquals(1, layout.lineCount)
        assertFalse(layout.hasVisualOverflow, "whole, no ellipsis")
        assertTrue(layout.fontPx() >= 14f * 2f * 0.5f - 0.5f, "${layout.fontPx()} px")
    }

    @Test
    fun aWordTooWideAtHalfSizeDrawsOneLineWithAnEllipsis() = runComposeUiTest {
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(2f, 1f)) {
                MaterialTheme { Box(Modifier.width(24.dp)) { FitText("Synchronisation", style = TextStyle(fontSize = 14.sp)) } }
            }
        }
        awaitContent()
        val layout = layoutOf("Synchronisation")
        assertEquals(1, layout.lineCount, "one line, never split across two")
        assertTrue(layout.hasVisualOverflow, "cut, so it ends in an ellipsis")
        onNode(hasText("Synchronisation"), useUnmergedTree = true).assert(hasText("Synchronisation"))
    }

    /** The height of what is drawn in the node tagged box, 0 when it is blank. */
    private fun ComposeUiTest.rowsOfInk(): Int {
        val pixels = onNodeWithTag("box").captureToImage().toPixelMap()
        val inked = (0 until pixels.height).filter { y -> (0 until pixels.width).any { x -> pixels[x, y].luminance() < 0.5f } }
        return if (inked.isEmpty()) 0 else inked.last() - inked.first() + 1
    }

    @Test
    fun noFrameShowsACutWordOnTwoLines() = runComposeUiTest {
        mainClock.autoAdvance = false
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(2f, 1f)) {
                Box(Modifier.size(24.dp, 40.dp).background(Color.White).testTag("box")) {
                    FitText("Synchronisation", style = TextStyle(fontSize = 14.sp, color = Color.Black))
                }
            }
        }
        val rowsOfInk = (0..5).map { rowsOfInk().also { mainClock.advanceTimeByFrame() } }
        assertTrue(rowsOfInk.last() > 0, "the cut line is drawn, $rowsOfInk")
        // The ink of one line is lower than its font size, 14 px here. Two lines are taller.
        assertTrue(rowsOfInk.all { it <= 14 }, "a frame shows two lines, $rowsOfInk")
    }

    /** A label of one line that is too wide at its floor, such as a time that ticks, is cut in every frame and never blank. */
    @Test
    fun aCutLabelOfOneLineNeverBlinksWhenItsTextChanges() = runComposeUiTest {
        mainClock.autoAdvance = false
        var text by mutableStateOf("Synchronised 1 second ago")
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(2f, 1f)) {
                Box(Modifier.size(24.dp, 40.dp).background(Color.White).testTag("box")) {
                    FitText(text, style = TextStyle(fontSize = 14.sp, color = Color.Black), maxLines = 1)
                }
            }
        }
        val rowsOfInk = (1..4).flatMap { second ->
            text = "Synchronised $second seconds ago"
            (0..3).map {
                mainClock.advanceTimeByFrame()
                rowsOfInk()
            }
        }
        assertTrue(rowsOfInk.all { it > 0 }, "a frame is blank, $rowsOfInk")
        assertTrue(rowsOfInk.all { it <= 14 }, "a frame shows two lines, $rowsOfInk")
    }

    @Test
    fun aTickingSentenceKeepsTheUsersFullSize() = renderTests {
        val line = "Fair, PM2.5 mass concentration 20.5 on 15 Sep, synced 10 h ago"
        for (scale in listOf(1f, 2f)) {
            render {
                setContent { Scene(Setup(scale, 280.dp, arabic = false)) { TickingText({ line }, style = TextStyle(fontSize = 12.sp), sentence = true) } }
                awaitContent()
                val layout = layoutOf(line)
                assertEquals(12f * 2f * scale, layout.fontPx(), 0.5f, "scale $scale")
                assertFalse(layout.hasVisualOverflow, "the whole line shows at scale $scale")
            }
        }
    }

    /** The Files bar at a large font put its count in a column a few letters wide beside the chip. */
    @Test
    fun theSubtitleOfASensorPageKeepsItsWordsWhole() = renderTests {
        val count = "4 in the archive, 1.0 megabytes"
        render {
            setContent {
                Scene(Setup(2f, 360.dp, arabic = false)) {
                    ThingTopBar(
                        title = { Text("Files") },
                        onBack = {},
                        backLabel = "Back",
                        transport = TransportKind.FAKE,
                        subtitle = { Text(count, style = MaterialTheme.typography.labelSmall) },
                        actions = { repeat(2) { IconButton(onClick = {}) { Icon(AppIcons.MoreVert, contentDescription = null) } } },
                    )
                }
            }
            awaitContent()
            val layout = layoutOf(count)
            for (line in 0 until layout.lineCount - 1) {
                assertEquals(' ', count[layout.getLineEnd(line) - 1], "line $line of ${layout.lineCount} ends inside a word")
            }
        }
    }
}
