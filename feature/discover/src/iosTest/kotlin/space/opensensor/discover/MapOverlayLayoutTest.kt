package space.opensensor.discover

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import kotlinx.datetime.LocalDate
import platform.Foundation.NSArgumentDomain
import platform.Foundation.NSUserDefaults
import space.opensensor.designsystem.AppIcons
import space.opensensor.designsystem.BottomBarTab
import space.opensensor.designsystem.BrandBottomBar
import space.opensensor.designsystem.FloatingIconButton
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.designsystem.rememberBrandTypography
import space.opensensor.family.air.AirFamily
import space.opensensor.map.LocalMapNetwork
import space.opensensor.map.ZoomPair
import space.opensensor.publicfeed.CellScale
import space.opensensor.publicfeed.DiscoverCollection
import space.opensensor.publicfeed.FeedProperty
import space.opensensor.publicfeed.FeedWindow
import space.opensensor.publicfeed.SequentialRamp
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The floating controls over the map on the smallest phone, 320 by 568 dp, in portrait and on its
 * side, at 100, 200 and 310 percent text, in English and in Arabic right to left (#114). No control
 * covers another, none leaves the map, and a part of the map stays free to pan. Rendered headless
 * on the iOS simulator (verifyIos), where the map itself cannot run.
 */
@OptIn(ExperimentalTestApi::class)
class MapOverlayLayoutTest {
    private data class Setup(
        val width: Int,
        val height: Int,
        val fontScale: Float,
        val arabic: Boolean = false,
        val simple: Boolean = false,
        val credit: Boolean = false,
        val cached: Boolean = false,
        val property: String = "pm25",
    ) {
        val statusBar: Int get() = if (width < 480) 24 else 0
    }

    private val smallest = listOf(320 to 568, 568 to 320).flatMap { (w, h) ->
        listOf(1f, 2f, 3.1f).flatMap { scale ->
            listOf(false, true).flatMap { arabic ->
                listOf(
                    Setup(w, h, scale, arabic),
                    Setup(w, h, scale, arabic, credit = true),
                    Setup(w, h, scale, arabic, simple = true),
                    Setup(w, h, scale, arabic, cached = true),
                    Setup(w, h, scale, arabic, property = "humidity"),
                )
            }
        }
    }

    private val properties: List<FeedProperty> = run {
        AirFamily.install()
        DiscoverCollection.BUNDLED.describe(
            listOf(
                FeedProperty("pm25", "PM2.5", "µg/m³", "Air"),
                FeedProperty("pm10", "PM10", "µg/m³", "Air"),
                FeedProperty("humidity", "Humidity", "%", "Weather"),
                FeedProperty("co2", "CO2", "ppm", "Air"),
            ),
        )
    }

    private fun state(setup: Setup): DiscoverUiState {
        val property = properties.single { it.id == setup.property }
        return DiscoverUiState(
            loading = false,
            publicSensors = true,
            dictionary = properties,
            chips = properties.take(3),
            property = property,
            scale = CellScale.of(property, listOf(12.0, 40.0, 61.0)),
            windows = listOf(FeedWindow.DAY, FeedWindow.WEEK),
            daily = true,
            dataDate = LocalDate(2026, 10, 8),
            cachedAtEpochMs = if (setup.cached) 0L else null,
        )
    }

    private var overlay by mutableStateOf(IntSize.Zero)
    private var peek = 0.dp

    @Composable
    private fun Scene(setup: Setup) {
        CompositionLocalProvider(
            LocalDensity provides Density(1f, setup.fontScale),
            LocalLayoutDirection provides if (setup.arabic) LayoutDirection.Rtl else LayoutDirection.Ltr,
            LocalMapNetwork provides true,
        ) {
            OpenSensorTheme(darkTheme = false, typography = rememberBrandTypography(arabicScript = setup.arabic), reduceMotion = true) {
                Column(Modifier.requiredSize(setup.width.dp, setup.height.dp).testTag(SCENE)) {
                    // A status bar, none on a phone on its side.
                    Box(Modifier.weight(1f).padding(top = setup.statusBar.dp).onSizeChanged { overlay = it }) {
                        peek = peekHeight(with(LocalDensity.current) { overlay.height.toDp() } + setup.statusBar.dp, setup.fontScale)
                        MapOverlay(
                            state = state(setup), strings = discoverStrings(thisYear = 2026), now = 7_200_000L, simple = setup.simple, attributionOpen = setup.credit,
                            infoButton = { info, m -> DefaultInfoButton(info, m) }, sources = emptyList(),
                            onAddSensor = {}, onPlace = {}, onProperty = {}, onMore = {}, onWindow = {},
                            zoom = { ZoomPair({}, {}) },
                            nearMe = { FloatingIconButton(onClick = {}, contentDescription = NEAR_ME) { Icon(DiscoverIcons.Sensors, contentDescription = null) } },
                            peek = peek,
                        )
                    }
                    val icons = listOf(AppIcons.Outlined.Map, AppIcons.Outlined.Sensors, AppIcons.Outlined.Settings)
                    val labels = if (setup.arabic) ARABIC_TABS else TABS
                    BrandBottomBar(labels.zip(icons) { label, icon -> BottomBarTab(label, label, icon) }, labels.first(), {}, Modifier.fillMaxWidth())
                }
            }
        }
    }

    /** Runs [block] with the app language set to Arabic for this process only, nothing is saved. */
    private fun inLanguage(arabic: Boolean, block: () -> Unit) {
        val defaults = NSUserDefaults.standardUserDefaults
        val before = defaults.volatileDomainForName(NSArgumentDomain)
        if (arabic) defaults.setVolatileDomain(before + ("AppleLanguages" to listOf("ar")), NSArgumentDomain)
        try {
            block()
        } finally {
            defaults.setVolatileDomain(before, NSArgumentDomain)
        }
    }

    private val SemanticsNode.name: String
        get() = config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString() ?: config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }.orEmpty()

    /** Every control and label over the map, as a screen reader finds them, the bottom bar left out. */
    private fun ComposeUiTest.controls(): List<SemanticsNode> =
        onAllNodes(SemanticsMatcher("has a name") { it.name.isNotEmpty() }).fetchSemanticsNodes()
            .filter { SemanticsProperties.Selected !in it.config || it.name !in TABS + ARABIC_TABS }

    private fun ComposeUiTest.show(setup: Setup) {
        setContent { Scene(setup) }
        waitForIdle()
    }

    /** The map above the sheet, in px, one per dp here. */
    private fun mapArea(setup: Setup): Rect {
        val top = setup.statusBar.toFloat()
        return Rect(0f, top, overlay.width.toFloat(), top + overlay.height - peek.value)
    }

    private fun problems(setup: Setup): List<String> {
        val out = mutableListOf<String>()
        inLanguage(setup.arabic) {
            runComposeUiTest {
                show(setup)
                val area = mapArea(setup)
                val nodes = controls()
                for ((i, a) in nodes.withIndex()) {
                    val r = a.boundsInRoot
                    // A chip scrolled out at the side.
                    if (r.width <= 0f) continue
                    if (r.top < area.top || r.bottom > area.bottom || r.left < area.left || r.right > area.right) out += "${a.name.take(24)} $r leaves the map $area"
                    for (b in nodes.drop(i + 1)) if (r.deflate(0.5f).overlaps(b.boundsInRoot)) out += "${a.name.take(24)} $r covers ${b.name.take(24)} ${b.boundsInRoot}"
                    val button = SemanticsActions.OnClick in a.config
                    val touch = a.touchBoundsInRoot
                    if (button && touch.height < 48f) out += "${a.name.take(24)} is ${touch.height} high to touch"
                    // A chip cut by the side of the screen scrolls in.
                    if (button && touch.width < 48f && r.left > area.left && r.right < area.right && !chip(a)) out += "${a.name.take(24)} is ${touch.width} wide to touch"
                }
                val free = freeShare(area, nodes.map { it.boundsInRoot })
                if (setup !in short && free < 0.35f) out += "only ${(free * 100).toInt()} percent of the map is free"
            }
        }
        return out
    }

    private fun chip(node: SemanticsNode) = SemanticsProperties.Selected in node.config

    /** Split screens and other short windows, where some controls give way. */
    private val short = listOf(320 to 280, 360 to 240, 360 to 320, 360 to 360, 360 to 400, 412 to 300, 412 to 440, 568 to 240, 800 to 300)
        .flatMap { (w, h) -> listOf(1f, 1.3f, 2f, 3.1f).flatMap { scale -> listOf(false, true).flatMap { arabic -> listOf(false, true).map { credit -> Setup(w, h, scale, arabic, credit = credit) } } } }

    /** How much of [area] no control covers, sampled every 4 dp. */
    private fun freeShare(area: Rect, controls: List<Rect>): Float {
        val points = (area.top.toInt() until area.bottom.toInt() step 4).flatMap { y -> (0 until area.right.toInt() step 4).map { x -> Offset(x.toFloat(), y.toFloat()) } }
        return points.count { p -> controls.none { it.contains(p) } } / points.size.toFloat()
    }

    private fun assertNoProblems(setups: List<Setup>) {
        val failed = setups.associateWith { problems(it) }.filterValues { it.isNotEmpty() }
        for ((setup, lines) in failed) println("$setup\n  ${lines.joinToString("\n  ")}")
        assertTrue(failed.isEmpty(), "${failed.size} of ${setups.size} fail, first ${failed.entries.firstOrNull()}")
    }

    @Test
    fun noControlCoversAnotherOnTheSmallestPhone() = assertNoProblems(smallest)

    @Test
    fun noControlCoversAnotherInAShortWindow() = assertNoProblems(short)

    @Test
    fun controlsGiveWayInOneOrderAndTheCreditNever() {
        // From the last to give way to the first. The time pill, Near me and the credit never do.
        val firstRow = setOf("Search places", "Add your sensor", "PM10")
        val legendAndZoom = setOf("PM2.5 raw µg/m³", "Zoom in", "Zoom out")
        val feed = setOf("OpenAQ, data to 8 Oct")
        val always = setOf("Time window", NEAR_ME, "Data OpenAQ")
        val steps = listOf(always, always + firstRow, always + firstRow + legendAndZoom, always + firstRow + legendAndZoom + feed)
        val seen = mutableListOf<Int>()
        for (height in 200..500 step 10) {
            runComposeUiTest {
                show(Setup(360, height, 1f))
                val names = controls().map { it.name }
                val shown = steps.last().filter { want -> names.any { it.startsWith(want) } }.toSet()
                assertTrue(shown in steps, "$shown at 360 x $height")
                seen += steps.indexOf(shown)
            }
        }
        assertEquals(seen.sorted(), seen, "a taller window never shows less")
        assertEquals(listOf(0, 1, 2, 3), seen.distinct())
    }

    @Test
    fun aNormalPhoneAtNormalTextLooksAsBefore() = runComposeUiTest {
        show(Setup(412, 915, 1f))
        val nodes = controls()
        // The phone is taller than the test's own window, so read places from its corner, not cut by the window.
        val corner = onNodeWithTag(SCENE).fetchSemanticsNode().positionInRoot
        fun SemanticsNode.place() = Rect(positionInRoot - corner, size.toSize())
        fun bounds(name: String) = nodes.first { it.name.startsWith(name) }.place()
        // Halfway down the map, the part behind the sheet included.
        assertEquals(24f + overlay.height / 2f, bounds("Time window").center.y, 1f)
        val area = mapArea(Setup(412, 915, 1f))
        val credit = nodes.filter { it.name.startsWith("More about") }.map { it.place() }.maxBy { it.bottom }
        assertEquals(area.right - 4f, credit.right, 1f)
        assertEquals(area.bottom - 8f, credit.bottom, 1f)
        assertEquals(area.right - 12f, bounds(NEAR_ME).right)
        assertEquals(emptySet(), setOf("Search places", "OpenAQ, data", "PM2.5 raw µg/m³", "Zoom in").filter { want -> nodes.none { it.name.startsWith(want) } }.toSet())
    }

    @Test
    fun eachNumberOfTheRelativeLegendSitsUnderItsColour() {
        val ramp = SequentialRamp.stops.map { Color(it) }
        for (arabic in listOf(false, true)) {
            runComposeUiTest {
                setContent {
                    CompositionLocalProvider(LocalDensity provides Density(1f, 1f), LocalLayoutDirection provides if (arabic) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                        OpenSensorTheme(darkTheme = false, reduceMotion = true) {
                            Box(Modifier.requiredSize(200.dp, 60.dp).testTag(RAMP)) { RampScale(ramp, "12.0", "61.0") }
                        }
                    }
                }
                val box = onNodeWithTag(RAMP)
                val left = box.fetchSemanticsNode().boundsInRoot.left
                val pixels = box.captureToImage().toPixelMap()
                fun colourAbove(text: String): Color = pixels[(onNodeWithText(text).fetchSemanticsNode().boundsInRoot.center.x - left).toInt(), 4]
                fun Color.near(other: Color) = abs(red - other.red) + abs(green - other.green) + abs(blue - other.blue)
                val low = colourAbove("12.0")
                val high = colourAbove("61.0")
                assertTrue(low.near(ramp.first()) < low.near(ramp.last()), "the lowest value is under $low, arabic $arabic")
                assertTrue(high.near(ramp.last()) < high.near(ramp.first()), "the highest value is under $high, arabic $arabic")
            }
        }
    }

    @Test
    fun aScreenReaderFindsEveryControlInOneOrder() {
        for ((w, h) in listOf(320 to 568, 568 to 320, 390 to 760)) {
            runComposeUiTest {
                show(Setup(w, h, 2f))
                // Each control in the group that sets its place in the order.
                fun SemanticsNode.place(): Float = generateSequence(this) { it.parent }.firstNotNullOf { it.config.getOrNull(SemanticsProperties.TraversalIndex) }
                val spoken = controls().sortedBy { it.place() }.map { it.name }
                val first = listOf("Search places", "Add your sensor", "PM2.5", "OpenAQ, data to 8 Oct", "Time window", "PM2.5", "Zoom in", NEAR_ME, "Data OpenAQ")
                var from = 0
                for (name in first) {
                    val at = spoken.drop(from).indexOfFirst { it.startsWith(name) }
                    assertTrue(at >= 0, "$name is not after ${spoken.take(from)} in $spoken")
                    from += at + 1
                }
            }
        }
    }

    @Test
    fun aFoldedLegendIsAButtonThatOpensTheWholeLegend() = runComposeUiTest {
        show(Setup(320, 568, 2f))
        val legend = onNode(SemanticsMatcher("legend") { it.name.contains(WHOLE_LEGEND) })
        assertEquals(Role.Button, legend.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Role))
        legend.performClick()
        waitForIdle()
        // The sheet draws the edges and the caption under its heading.
        val sheet = onAllNodes(SemanticsMatcher("legend") { it.name.contains(WHOLE_LEGEND) }).fetchSemanticsNodes()
        assertEquals(2, sheet.size, "the sheet shows the legend too")
    }

    @Test
    fun aFoldedLegendKeepsTheStepsOfItsScale() {
        val steps = (CellScale.of(properties.first(), emptyList()) as CellScale.Steps).scale.colors
        for (simple in listOf(false, true)) {
            runComposeUiTest {
                show(Setup(320, 568, 2f, simple = simple))
                val pixels = onNode(SemanticsMatcher("legend") { SemanticsActions.OnClick in it.config && it.name.startsWith("PM2.5 raw") && it.name.length > 20 }).captureToImage().toPixelMap()
                val counts = steps.map { color -> (0 until pixels.width).sumOf { x -> (0 until pixels.height).count { y -> pixels[x, y] == Color(color) } } }
                assertEquals(6, counts.size)
                // Each swatch is a flat block about 11 by 8 px. A gradient shows a step's exact colour in a column or two.
                assertTrue(counts.all { it >= 40 }, "pixels per step $counts")
            }
        }
    }

    @Test
    fun everyTimeWindowNameStaysInsideItsStop() {
        // windowShort in English and Arabic. DiscoverLabelsLocaleTest checks the Arabic catalogue still says this.
        for ((arabic, names) in listOf(false to listOf("1h", "24h", "7d", "Day"), true to listOf("1 س", "24 س", "7 أيام", "يوم"))) {
            for (scale in listOf(1f, 2f, 3.1f)) {
                for (name in names) {
                    runComposeUiTest {
                        setContent {
                            CompositionLocalProvider(LocalLayoutDirection provides if (arabic) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                                OpenSensorTheme(darkTheme = false, typography = rememberBrandTypography(arabicScript = arabic), reduceMotion = true) {
                                    Column {
                                        CompositionLocalProvider(LocalDensity provides Density(4f, scale)) { StopLabel(name, selected = true) }
                                        // The same name with all the room it wants at 100 percent.
                                        CompositionLocalProvider(LocalDensity provides Density(4f, 1f)) {
                                            Text(name, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        }
                        val (stop, natural) = onAllNodesWithText(name).fetchSemanticsNodes().map { node ->
                            mutableListOf<TextLayoutResult>().also { node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(it) }.single()
                        }
                        fun TextLayoutResult.lineWidth() = (getLineRight(0) - getLineLeft(0)) / 4f
                        assertEquals(1, stop.lineCount, "$name at $scale")
                        assertFalse(stop.hasVisualOverflow, "$name is cut at $scale")
                        assertTrue(stop.lineWidth() <= 40.5f, "$name is ${stop.lineWidth()} dp wide in a 48 dp thumb at $scale")
                        assertTrue(stop.lineWidth() >= natural.lineWidth() - 0.5f, "$name at $scale is ${stop.lineWidth()} dp, under ${natural.lineWidth()} dp at 100 percent")
                    }
                }
            }
        }
    }

    @Test
    fun withRoomNothingOverlapsEither() {
        for (scale in listOf(1f, 2f)) {
            for (arabic in listOf(false, true)) {
                for (cached in listOf(false, true)) {
                    assertEquals(emptyList(), problems(Setup(390, 760, scale, arabic, cached = cached)))
                }
            }
        }
    }

    @Test
    fun withRoomTheLegendIsWholeAndTheControlsKeepTheirColumn() = runComposeUiTest {
        show(Setup(390, 760, 1f))
        val nodes = controls()
        fun bounds(name: String) = nodes.first { it.name.startsWith(name) }.boundsInRoot
        val legend = nodes.single { it.name.contains(WHOLE_LEGEND) }
        assertTrue(SemanticsActions.OnClick !in legend.config, "the whole legend is no button")
        assertTrue(legend.boundsInRoot.height > 60f, "the legend is whole")
        assertEquals(bounds("Zoom in").left, bounds(NEAR_ME).left)
        assertTrue(bounds("Zoom out").bottom < bounds(NEAR_ME).top)
        assertTrue(bounds("OpenAQ, data").top > bounds("PM10").bottom, "the feed label has its own line")
        assertEquals(PEEK_HEIGHT, peek)
    }

    @Test
    fun anOpenTimeWindowCoversNoButton() {
        for ((w, h) in listOf(320 to 568, 568 to 320)) {
            for (scale in listOf(1f, 2f)) {
                runComposeUiTest {
                    show(Setup(w, h, scale))
                    onNodeWithContentDescription("Time window").performClick()
                    waitForIdle()
                    val nodes = controls()
                    val pill = nodes.single { it.name == "Time window" }.boundsInRoot
                    assertTrue(pill.height >= 96f, "the pill is open")
                    // The legend steps aside, so its node may still be listed without a place.
                    val covered = nodes.filter { it.name != "Time window" && it.layoutInfo.isPlaced && it.boundsInRoot.width > 0f && pill.deflate(0.5f).overlaps(it.boundsInRoot) }
                    assertEquals(emptyList(), covered.map { it.name }, "$w x $h at $scale")
                }
            }
        }
    }

    private companion object {
        const val NEAR_ME = "Near me"
        const val RAMP = "ramp"
        const val SCENE = "scene"
        val TABS = listOf("Discover", "My devices", "Settings")
        val ARABIC_TABS = listOf("استكشاف", "أجهزتي", "الإعدادات")

        /** Only the legend speaks its caption, the info button names its topic. */
        const val WHOLE_LEGEND = "WHO 24-hour guideline. "
    }
}
