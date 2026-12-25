package space.opensensor.discover

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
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
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import kotlinx.datetime.LocalDate
import space.opensensor.designsystem.AppIcons
import space.opensensor.designsystem.BottomBarTab
import space.opensensor.designsystem.BrandBottomBar
import space.opensensor.designsystem.FloatingIconButton
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.designsystem.breaksInsideWord
import space.opensensor.designsystem.rememberBrandTypography
import space.opensensor.family.air.AirFamily
import space.opensensor.map.LocalMapNetwork
import space.opensensor.map.PlaceSearch
import space.opensensor.map.ZoomPair
import space.opensensor.publicfeed.CellScale
import space.opensensor.publicfeed.DiscoverCollection
import space.opensensor.publicfeed.FeedProperty
import space.opensensor.publicfeed.FeedWindow
import space.opensensor.publicfeed.SequentialRamp
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.awaitUntil
import space.opensensor.uitest.inLanguage
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The floating controls over the map on the smallest phone, 320 by 568 dp, in portrait and on its
 * side, at 100, 200 and 310 percent text, in English and in Arabic right to left (#114). No control
 * covers another, none leaves the map, and a part of the map stays free to pan. Rendered headless
 * on the iOS simulator, where the map itself cannot run, and in a browser.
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
        /** How high the software keyboard stands over the window, 0 while it is closed. */
        val keyboard: Int = 0,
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
    private var adds = 0
    private var canAdd = true

    // What the test's window has under the scene. A keyboard inset counts from the window's end.
    private var underScene by mutableStateOf(0)
    private val places = mutableListOf<String>()
    private var searching by mutableStateOf(false)

    @Composable
    private fun Scene(setup: Setup) {
        CompositionLocalProvider(
            LocalDensity provides Density(1f, setup.fontScale),
            LocalLayoutDirection provides if (setup.arabic) LayoutDirection.Rtl else LayoutDirection.Ltr,
            LocalMapNetwork provides true,
        ) {
            OpenSensorTheme(darkTheme = false, typography = rememberBrandTypography(arabicScript = setup.arabic), reduceMotion = true) {
                Column(Modifier.requiredSize(setup.width.dp, setup.height.dp).testTag(SCENE).onGloballyPositioned { underScene = it.findRootCoordinates().size.height - it.positionInRoot().y.toInt() - it.size.height }) {
                    // A status bar, none on a phone on its side.
                    Box(Modifier.weight(1f).padding(top = setup.statusBar.dp).onSizeChanged { overlay = it }) {
                        peek = peekHeight(with(LocalDensity.current) { overlay.height.toDp() } + setup.statusBar.dp, setup.fontScale, top = setup.statusBar.dp, searching = searching)
                        MapOverlay(
                            state = state(setup), strings = discoverStrings(thisYear = 2026), now = 7_200_000L, simple = setup.simple, attributionOpen = setup.credit,
                            searching = searching, onSearching = { searching = it },
                            infoButton = { info, m -> DefaultInfoButton(info, m) }, sources = emptyList(),
                            onAddSensor = { adds++; Unit }.takeIf { canAdd }, onPlace = { places += it.name }, onProperty = {}, onMore = {}, onWindow = {},
                            zoom = { ZoomPair({}, {}) },
                            nearMe = { FloatingIconButton(onClick = {}, contentDescription = NEAR_ME) { Icon(DiscoverIcons.Sensors, contentDescription = null) } },
                            peek = peek, keyboard = WindowInsets(bottom = if (setup.keyboard > 0) underScene + setup.keyboard else 0),
                        )
                    }
                    val icons = listOf(AppIcons.Outlined.Map, AppIcons.Outlined.Sensors, AppIcons.Outlined.Settings)
                    val labels = if (setup.arabic) ARABIC_TABS else TABS
                    BrandBottomBar(labels.zip(icons) { label, icon -> BottomBarTab(label, label, icon) }, labels.first(), {}, Modifier.fillMaxWidth())
                }
            }
        }
    }

    private val SemanticsNode.name: String
        get() = config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString() ?: config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text } ?: config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    /** Every control and label over the map, as a screen reader finds them, the bottom bar left out. */
    private fun ComposeUiTest.controls(): List<SemanticsNode> =
        onAllNodes(SemanticsMatcher("has a name") { it.name.isNotEmpty() }).fetchSemanticsNodes()
            .filter { SemanticsProperties.Selected !in it.config || it.name !in TABS + ARABIC_TABS }

    private suspend fun ComposeUiTest.show(setup: Setup) {
        setContent { Scene(setup) }
        awaitContent()
    }

    /** Reads the places first. A test that ends while it still reads them keeps their lock from the tests after it. */
    private suspend fun openSearch() {
        PlaceSearch.index()
        searching = true
    }

    /** The map above the sheet, in px, one per dp here. */
    private fun mapArea(setup: Setup): Rect {
        val top = setup.statusBar.toFloat()
        val keyboardTop = if (setup.keyboard > 0) (setup.height - setup.keyboard).toFloat() else Float.MAX_VALUE
        return Rect(0f, top, overlay.width.toFloat(), minOf(top + overlay.height - peek.value, keyboardTop))
    }

    private suspend fun problems(setup: Setup): List<String> {
        val out = mutableListOf<String>()
        inLanguage(if (setup.arabic) "ar" else "en") {
            render {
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

    private fun assertNoProblems(setups: List<Setup>) = renderTests {
        val failed = setups.associateWith { problems(it) }.filterValues { it.isNotEmpty() }
        for ((setup, lines) in failed) println("$setup\n  ${lines.joinToString("\n  ")}")
        assertTrue(failed.isEmpty(), "${failed.size} of ${setups.size} fail, first ${failed.entries.firstOrNull()}")
    }

    @Test
    fun noControlCoversAnotherOnTheSmallestPhone() = assertNoProblems(smallest)

    @Test
    fun noControlCoversAnotherInAShortWindow() = assertNoProblems(short)

    /** The place of the control that holds this node in the reading order, 0 the search, 8 the credit. */
    private fun SemanticsNode.slot(): Int? = generateSequence(this) { it.parent }.firstNotNullOfOrNull { it.config.getOrNull(SemanticsProperties.TraversalIndex) }?.toInt()

    /** The rules for any window. [searching] is true while the search field is open. */
    private fun ComposeUiTest.brokenRules(setup: Setup, searching: Boolean): List<String> {
        val out = mutableListOf<String>()
        val area = mapArea(setup)
        val nodes = controls().filter { it.slot() != null && it.boundsInRoot.width > 0f }
        for ((i, a) in nodes.withIndex()) {
            val r = a.boundsInRoot
            if (r.top < area.top - 1 || r.bottom > area.bottom + 1 || r.left < area.left || r.right > area.right) out += "${a.name.take(20)} $r leaves the map $area"
            for (b in nodes.drop(i + 1)) {
                // The clear button is part of the open field.
                if (a.slot() == SEARCH && b.slot() == SEARCH) continue
                if (r.deflate(0.5f).overlaps(b.boundsInRoot)) out += "${a.name.take(20)} $r covers ${b.name.take(20)} ${b.boundsInRoot}"
            }
        }
        val credit = onAllNodes(SemanticsMatcher("credit text") { SemanticsActions.GetTextLayoutResult in it.config && it.slot() == CREDIT }, useUnmergedTree = true).fetchSemanticsNodes()
        if (credit.none { "OpenAQ" in it.name }) out += "no credit"
        // An open search folds the map's credit only where both have no room beside or below each other.
        val below = maxOf(56f, 24 * setup.fontScale + 32) + 130
        val roomy = !searching || setup.width >= 480 || (area.height >= below && setup.width >= 280)
        if (setup.credit && roomy && credit.none { "OpenStreetMap" in it.name }) out += "no map credit"
        for (node in credit) {
            val text = mutableListOf<TextLayoutResult>().also { node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(it) }.single()
            if (text.hasVisualOverflow || breaksInsideWord(text) || (0 until text.lineCount).any { text.isLineEllipsized(it) }) out += "${node.name} is cut"
        }
        if (searching) {
            val field = nodes.singleOrNull { SemanticsActions.SetText in it.config }?.boundsInRoot
            if (field == null || field.height < 40f || field.width < 100f) out += "the open search is $field"
        }
        return out
    }

    @Test
    fun theRulesHoldInEveryWindow() = renderTests {
        val broken = mutableListOf<String>()
        var checked = 0
        for (arabic in listOf(false, true)) {
            inLanguage(if (arabic) "ar" else "en") {
                render(Size(920f, 1020f)) {
                    var setup by mutableStateOf(Setup(412, 900, 1f, arabic))
                    setContent { Scene(setup) }
                    awaitContent()
                    for (open in listOf(false, true)) {
                        if (open) openSearch() else searching = false
                        setup = Setup(412, 900, 1f, arabic)
                        awaitContent()
                        for (w in listOf(280, 360, 480, 640, 900)) {
                            for (h in listOf(180, 200, 240, 260, 320, 440, 640, 1000)) {
                                for (scale in if (arabic) listOf(1f, 3.1f) else listOf(1f, 2f, 3.1f)) {
                                    // The bottom bar alone leaves no 48 dp there at the largest text.
                                    if (scale > 3f && h < 240) continue
                                    setup = Setup(w, h, scale, arabic, credit = true)
                                    awaitContent()
                                    checked++
                                    broken += brokenRules(setup, open).map { "$w x $h at $scale arabic $arabic searching $open, $it" }
                                }
                            }
                        }
                        // The keyboard of an open search on phones both ways and on a tablet.
                        for ((w, h, keyboard) in KEYBOARDS) {
                            if (!open) continue
                            for (scale in listOf(1f, 2f, 3.1f)) {
                                setup = Setup(w, h, scale, arabic, credit = true, keyboard = keyboard)
                                awaitContent()
                                checked++
                                broken += brokenRules(setup, open).map { "$w x $h at $scale arabic $arabic keyboard $keyboard, $it" }
                            }
                        }
                    }
                }
            }
        }
        broken.forEach { println(it) }
        assertTrue(broken.isEmpty(), "${broken.size} broken in $checked windows, first ${broken.firstOrNull()}")
    }

    /** A browser cannot add a sensor. Nothing offers it and everything else stays. */
    @Test
    fun withoutAWayToAddASensorOnlyItsButtonGoes() = runComposeUiTest {
        canAdd = false
        val setup = Setup(390, 760, 1f)
        show(setup)
        assertEquals(emptyList(), brokenRules(setup, searching = false))
        val names = controls().map { it.name }
        assertTrue(names.none { it == "Add your sensor" }, "$names")
        assertEquals(emptyList(), listOf("Search places", "PM10", "Time window", "Zoom in", NEAR_ME).filter { it !in names })
    }

    @Test
    fun aControlThatIsNotShownHasNoFocus() = runComposeUiTest {
        var setup by mutableStateOf(Setup(412, 700, 1f))
        lateinit var input: InputModeManager
        setContent {
            input = LocalInputModeManager.current
            Scene(setup)
        }
        awaitContent()
        runOnIdle { input.requestInputMode(InputMode.Keyboard) }
        for (name in listOf("Add your sensor", "Zoom in", "Search places")) {
            setup = Setup(412, 700, 1f)
            awaitContent()
            onNodeWithContentDescription(name).requestFocus()
            onNodeWithContentDescription(name).assertIsFocused()
            setup = Setup(360, 240, 1f)
            awaitContent()
            assertTrue(controls().none { it.name == name }, "$name has no place here")
            val focused = onNode(isFocused())
            focused.assertExists("focus stayed on the hidden $name")
            // Once round, only shown controls and the tabs take the focus.
            repeat(12) {
                onNode(isFocused()).performKeyInput { pressKey(Key.Tab) }
                awaitContent()
                onNode(isFocused()).assertExists("a hidden control took the focus after $it more tabs from $name")
            }
        }
        assertEquals(0, adds)
    }

    @Test
    fun anOpenSearchFindsAPlaceInTheShortestWindow() = renderTests {
        val match = SemanticsMatcher("a match") { it.name.startsWith("Accra") && SemanticsActions.OnClick in it.config && SemanticsActions.SetText !in it.config }
        // A match fits under the field at 240, and at 180 the keyboard's search key picks the first.
        for (height in listOf(240, 180)) {
            render {
                openSearch()
                show(Setup(360, height, 1f, credit = true))
                val field = onNode(SemanticsMatcher("search field") { SemanticsActions.SetText in it.config })
                field.assertIsFocused()
                field.performTextInput("Accra")
                if (height == 240) {
                    awaitUntil { onAllNodes(match).fetchSemanticsNodes().isNotEmpty() }
                    assertEquals(emptyList(), brokenRules(Setup(360, height, 1f, credit = true), searching = true))
                    onAllNodes(match).onFirst().performClick()
                } else {
                    awaitUntil {
                        if (searching) field.performImeAction()
                        !searching
                    }
                }
                awaitContent()
                assertFalse(searching)
                assertEquals("Accra", places.removeLast())
            }
        }
    }

    @Test
    fun theLastMatchScrollsAboveTheKeyboard() = renderTests {
        val match = SemanticsMatcher("a match") { it.slot() == SEARCH && SemanticsActions.OnClick in it.config && SemanticsActions.SetText !in it.config && SemanticsProperties.Text in it.config }
        for (setup in listOf(Setup(844, 390, 1f, credit = true, keyboard = 209), Setup(412, 915, 2f, credit = true, keyboard = 335))) {
            render(Size(920f, 1020f)) {
                openSearch()
                show(setup)
                onNode(SemanticsMatcher("search field") { SemanticsActions.SetText in it.config }).performTextInput("San")
                awaitUntil { onAllNodes(match).fetchSemanticsNodes().size > 2 }
                onAllNodes(match).onLast().performScrollTo()
                awaitContent()
                val last = onAllNodes(match).fetchSemanticsNodes().last()
                assertTrue(last.boundsInRoot.height >= 48f, "$setup shows ${last.boundsInRoot} of the last match")
                assertEquals(emptyList(), brokenRules(setup, searching = true))
            }
        }
    }

    @Test
    fun theKeyboardMovesOnlyTheSearchAndTheCredit() = runSkikoComposeUiTest(size = Size(920f, 1020f)) {
        // Tall enough that Near me stays clear of the keyboard.
        var setup by mutableStateOf(Setup(800, 1000, 1f))
        setContent { Scene(setup) }
        awaitContent()
        openSearch()
        awaitContent()
        fun near() = onNodeWithContentDescription("Time window").fetchSemanticsNode().boundsInRoot
        val before = near() to peek
        setup = setup.copy(keyboard = 350)
        awaitContent()
        assertEquals(before, near() to peek)
    }

    @Test
    fun backAndEscapeCloseAnOpenSearchFirst() = renderTests {
        // On an iPhone the Escape key of a text field arrives as its focus being released.
        for (way in listOfNotNull("back", "escape", "released focus".takeIf { ESCAPE_RELEASES_FOCUS })) {
            val escape = way != "back"
            render {
                var left = 0
                val input = DirectNavigationEventInput()
                val owner = object : NavigationEventDispatcherOwner {
                    override val navigationEventDispatcher = NavigationEventDispatcher(onBackCompletedFallback = { left++ }).also { it.addInput(input) }
                }
                lateinit var mode: InputModeManager
                lateinit var focus: FocusManager
                openSearch()
                setContent {
                    mode = LocalInputModeManager.current
                    focus = LocalFocusManager.current
                    CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner) { Scene(Setup(412, 700, 1f)) }
                }
                awaitContent()
                runOnIdle { mode.requestInputMode(InputMode.Keyboard) }
                val field = onNode(SemanticsMatcher("search field") { SemanticsActions.SetText in it.config })
                field.assertIsFocused()
                when (way) {
                    "back" -> runOnIdle { input.backCompleted() }
                    "escape" -> field.performKeyInput { pressKey(Key.Escape) }
                    else -> runOnIdle { focus.clearFocus(force = true) }
                }
                awaitContent()
                assertFalse(searching, "$way leaves the search open")
                assertEquals(0, left)
                if (escape) onNodeWithContentDescription("Search places").assertIsFocused()
                // Opened with a key, the focus goes from the button to the field and the search stays open.
                if (escape) {
                    onNodeWithContentDescription("Search places").performKeyInput { pressKey(Key.Enter) }
                    awaitContent()
                    field.assertIsFocused()
                    field.performKeyInput { pressKey(Key.Tab) }
                    awaitContent()
                    assertTrue(searching, "a tab closed the search")
                    runOnIdle { input.backCompleted() }
                    awaitContent()
                    assertFalse(searching)
                    assertEquals(0, left)
                }
                runOnIdle { input.backCompleted() }
                assertEquals(1, left)
            }
        }
    }

    @Test
    fun aMapTapThatClearsTheFocusKeepsTheSearchOpen() = runComposeUiTest {
        lateinit var focus: FocusManager
        openSearch()
        setContent {
            focus = LocalFocusManager.current
            Scene(Setup(412, 700, 1f))
        }
        awaitContent()
        val field = onNode(SemanticsMatcher("search field") { SemanticsActions.SetText in it.config })
        field.assertIsFocused()
        // A plain clear, not the forced one Escape makes on an iPhone.
        runOnIdle { focus.clearFocus() }
        awaitContent()
        assertTrue(searching, "clearing the focus closed the search")
        field.assertIsNotFocused()
        // The field still hears Escape once it has the focus again.
        field.requestFocus()
        field.assertIsFocused()
        runOnIdle { focus.clearFocus(force = true) }
        awaitContent()
        assertEquals(!ESCAPE_RELEASES_FOCUS, searching)
    }

    @Test
    fun longNumbersOfTheRelativeLegendStayWhole() = renderTests {
        for (scale in listOf(1f, 2f, 3.1f)) {
            render {
                setContent {
                    CompositionLocalProvider(LocalDensity provides Density(2f, scale)) {
                        OpenSensorTheme(darkTheme = false, reduceMotion = true) {
                            Box(Modifier.width(212.dp)) { RampScale(SequentialRamp.stops.map { Color(it) }, "1,013.2", "1,021.7") }
                        }
                    }
                }
                awaitContent()
                for (text in listOf("1,013.2", "1,021.7")) {
                    val out = mutableListOf<TextLayoutResult>()
                    onNodeWithText(text).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(out)
                    assertEquals(1, out.single().lineCount, "$text at $scale")
                    assertFalse(out.single().hasVisualOverflow, "$text at $scale")
                }
            }
        }
    }

    @Test
    fun controlsGiveWayInOneOrderAndTheCreditNever() = renderTests {
        // From the last to give way to the first. The time pill, Near me and the credit never do.
        val firstRow = setOf("Search places", "Add your sensor", "PM10")
        val legendAndZoom = setOf("PM2.5 raw µg/m³", "Zoom in", "Zoom out")
        val feed = setOf("OpenAQ, data to 8 Oct")
        val always = setOf("Time window", NEAR_ME, "Data OpenAQ")
        val steps = listOf(always, always + firstRow, always + firstRow + legendAndZoom, always + firstRow + legendAndZoom + feed)
        val seen = mutableListOf<Int>()
        for (height in 200..500 step 10) {
            render {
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
    fun eachNumberOfTheRelativeLegendSitsUnderItsColour() = renderTests {
        val ramp = SequentialRamp.stops.map { Color(it) }
        for (arabic in listOf(false, true)) {
            render {
                setContent {
                    CompositionLocalProvider(LocalDensity provides Density(1f, 1f), LocalLayoutDirection provides if (arabic) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                        OpenSensorTheme(darkTheme = false, reduceMotion = true) {
                            Box(Modifier.requiredSize(200.dp, 60.dp).testTag(RAMP)) { RampScale(ramp, "12.0", "61.0") }
                        }
                    }
                }
                awaitContent()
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
    fun aScreenReaderFindsEveryControlInOneOrder() = renderTests {
        for ((w, h) in listOf(320 to 568, 568 to 320, 390 to 760)) {
            render {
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
        awaitContent()
        // The sheet draws the edges and the caption under its heading.
        val sheet = onAllNodes(SemanticsMatcher("legend") { it.name.contains(WHOLE_LEGEND) }).fetchSemanticsNodes()
        assertEquals(2, sheet.size, "the sheet shows the legend too")
    }

    @Test
    fun aFoldedLegendDrawsAllOfItselfInTheHeightItIsGiven() = renderTests {
        val steps = (CellScale.of(properties.first(), emptyList()) as CellScale.Steps).scale.colors.map { Color(it) }
        for (arabic in listOf(false, true)) {
            for (scale in listOf(1f, 2f, 3.1f)) {
                for ((width, height) in listOf(140 to 48, 270 to 48, 270 to 56, 270 to 64, 270 to 78)) {
                    val case = "$width x $height at $scale, arabic $arabic"
                    render {
                        setContent {
                            CompositionLocalProvider(LocalDensity provides Density(1f, scale), LocalLayoutDirection provides if (arabic) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                                OpenSensorTheme(darkTheme = false, typography = rememberBrandTypography(arabicScript = arabic), reduceMotion = true) {
                                    val state = state(Setup(width, height, scale, arabic))
                                    Box(Modifier.width(width.dp).heightIn(max = height.dp)) {
                                        MapLegend(state.property!!, state.scale!!, state.window, discoverStrings(thisYear = 2026), { info, m -> DefaultInfoButton(info, m) }, daily = true, simple = false)
                                    }
                                }
                            }
                        }
                        awaitContent()
                        val pixels = onNode(SemanticsMatcher("folded legend") { it.name.contains(WHOLE_LEGEND) && SemanticsActions.OnClick in it.config }).captureToImage().toPixelMap()
                        assertTrue(pixels.height in 48..height, "the legend is ${pixels.height} high, $case")
                        val bar = (0 until pixels.height).filter { y -> (0 until pixels.width).any { x -> pixels[x, y] == steps.first() } }
                        assertEquals(8, bar.size, "rows of the colours, $case")
                        assertTrue(bar.last() < pixels.height - 2, "the colours end at ${bar.last()} of ${pixels.height}, $case")
                        // The label is the only dark ink over the colours, away from the border of the card.
                        val ink = (1 until bar.first()).filter { y -> (20 until pixels.width - 20).any { x -> pixels[x, y].run { red + green + blue } < 1f } }
                        assertTrue(ink.isNotEmpty() && ink.first() >= 3, "the label starts at ${ink.firstOrNull()}, $case")
                    }
                }
            }
        }
    }

    @Test
    fun aFoldedLegendKeepsTheStepsOfItsScale() = renderTests {
        val steps = (CellScale.of(properties.first(), emptyList()) as CellScale.Steps).scale.colors
        for (simple in listOf(false, true)) {
            render {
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
    fun everyTimeWindowNameStaysInsideItsStop() = renderTests {
        // windowShort in English and Arabic. DiscoverLabelsLocaleTest checks the Arabic catalogue still says this.
        for ((arabic, names) in listOf(false to listOf("1h", "24h", "7d", "Day"), true to listOf("1 س", "24 س", "7 أيام", "يوم"))) {
            for (scale in listOf(1f, 2f, 3.1f)) {
                for (name in names) {
                    render {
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
                        awaitContent()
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
    fun withRoomNothingOverlapsEither() = renderTests {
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
    fun anOpenTimeWindowCoversNoButton() = renderTests {
        for ((w, h) in listOf(320 to 568, 568 to 320)) {
            for (scale in listOf(1f, 2f)) {
                render {
                    show(Setup(w, h, scale))
                    onNodeWithContentDescription("Time window").performClick()
                    awaitContent()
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
        const val SEARCH = 0

        /** Width, height and keyboard. */
        val KEYBOARDS = listOf(Triple(320, 568, 253), Triple(412, 915, 335), Triple(393, 852, 336), Triple(568, 320, 199), Triple(844, 390, 209), Triple(800, 1000, 350))
        const val CREDIT = 8
        const val RAMP = "ramp"
        const val SCENE = "scene"
        val TABS = listOf("Discover", "My devices", "Settings")
        val ARABIC_TABS = listOf("استكشاف", "أجهزتي", "الإعدادات")

        /** Only the legend speaks its caption, the info button names its topic. */
        const val WHOLE_LEGEND = "WHO 24-hour guideline. "
    }
}
