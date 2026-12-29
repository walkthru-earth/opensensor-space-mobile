package space.opensensor.history

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import space.opensensor.archive.ArchiveRecord
import space.opensensor.data.history.FileTemplates
import space.opensensor.data.history.MetricCatalog
import space.opensensor.family.air.AirFamily
import space.opensensor.model.BundledCatalog
import space.opensensor.settings.DetailLevel
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The History of the whole phone on iOS, whose chips are every sensor of the archive ([archiveThings]). */
@OptIn(ExperimentalTestApi::class)
class SeveralSensorsChipsTest {
    init {
        AirFamily.install()
    }

    private val board = BundledCatalog.templates.first { " with " in it.title.orEmpty() }

    private fun record(thing: String, end: Long, desc: String? = board.key.desc) = ArchiveRecord(
        thing, "a.parquet", 1, 1, "s", 1, "d", indexedAtEpochMs = 1, purpose = "telemetry", utcRows = 1, firstUtcNs = end, lastUtcNs = end,
        dictionarySha256 = board.dict, templateSha256 = desc,
    )

    private suspend fun chips(level: DetailLevel, vararg records: ArchiveRecord, names: Map<String, SensorName> = emptyMap()): List<String> {
        val all = records.toList()
        val things = archiveThings(all)
        val state = HistoryUiState(metric = MetricCatalog.shared.union.value.first(), thing = things.last(), things = things, boards = boardNames(all, FileTemplates.BUNDLED), sensorNames = names)
        var said = emptyList<String>()
        render {
            setContent { MaterialTheme { ThingChips(state, level, onSelect = {}) } }
            awaitContent()
            said = onAllNodes(hasClickAction()).fetchSemanticsNodes().map { node -> node.config[SemanticsProperties.Text].joinToString() }
        }
        return said
    }

    @Test
    fun differentSensorsAreNamedByTheirBoard() = renderTests {
        val name = checkNotNull(boardName(board.title))
        assertEquals(listOf("Sensor · aaaaaaaa", name), chips(DetailLevel.SIMPLE, record("aaaaaaaa1111", 1, desc = "0".repeat(64)).copy(dictionarySha256 = "0".repeat(64)), record("bbbbbbbb2222", 2)))
    }

    @Test
    fun twoOfOneBoardAreToldApartByTheirId() = renderTests {
        val name = checkNotNull(boardName(board.title))
        for (level in listOf(DetailLevel.SIMPLE, DetailLevel.DEVELOPER)) {
            assertEquals(listOf("$name · aaaaaaaa", "$name · bbbbbbbb"), chips(level, record("aaaaaaaa1111", 1), record("bbbbbbbb2222", 2)))
        }
    }

    /** A narrow screen shows two of the eight chips. */
    @Test
    fun theSelectedChipIsInViewAtTheStartAndAfterAChange() = renderTests {
        val things = List(8) { "$it-sensor" }
        val boards = things.associateWith { "Board number $it" }
        for (direction in LayoutDirection.entries) {
            render {
                var state by mutableStateOf(HistoryUiState(metric = MetricCatalog.shared.union.value.first(), thing = things.last(), things = things, boards = boards))
                setContent {
                    CompositionLocalProvider(LocalLayoutDirection provides direction) {
                        MaterialTheme { Box(Modifier.width(360.dp)) { ThingChips(state, DetailLevel.SIMPLE, onSelect = {}) } }
                    }
                }
                awaitContent()
                for (thing in listOf(things.last(), things.first(), things[4])) {
                    state = state.copy(thing = thing)
                    waitForIdle()
                    onNodeWithText("Board number $thing").assertIsDisplayed()
                    val shown = onNodeWithText("Board number $thing").getBoundsInRoot()
                    assertTrue(shown.left >= 0.dp && shown.right <= 361.dp && shown.width > 100.dp, "$direction $thing $shown")
                }
            }
        }
    }

    /** The chips are one item of the page. They must not hold the page or jump when a person scrolls back to them. */
    @Test
    fun theChipsMoveOnlyTheirOwnRow() = renderTests {
        val things = List(8) { "$it-sensor" }
        val state = HistoryUiState(metric = MetricCatalog.shared.union.value.first(), thing = things.last(), things = things, boards = things.associateWith { "Board number $it" })
        render {
            val page = LazyListState()
            setContent {
                MaterialTheme {
                    LazyColumn(Modifier.width(360.dp).height(300.dp), page) {
                        item { ThingChips(state, DetailLevel.SIMPLE, onSelect = {}) }
                        items(10) { Box(Modifier.height(200.dp)) }
                    }
                }
            }
            awaitContent()
            onNodeWithText("Board number ${things.last()}").assertIsDisplayed()
            val nearlyGone = page.layoutInfo.visibleItemsInfo.first().size - 4
            runOnIdle { page.requestScrollToItem(6) }
            waitForIdle()
            onNodeWithText("Board number ${things.last()}").assertDoesNotExist()
            runOnIdle { page.requestScrollToItem(0, nearlyGone) }
            waitForIdle()
            assertEquals(0 to nearlyGone, page.firstVisibleItemIndex to page.firstVisibleItemScrollOffset)
        }
    }

    @Test
    fun theRowMovesNoMoreThanItHasTo() {
        assertEquals(0, scrollToShow(0..100, now = 0, viewport = 300))
        assertEquals(200, scrollToShow(400..500, now = 0, viewport = 300))
        assertEquals(100, scrollToShow(100..200, now = 150, viewport = 300))
        assertEquals(400, scrollToShow(400..900, now = 0, viewport = 300), "wider than the row, so its start")
    }

    @Test
    fun theOwnNameComesBeforeTheBoard() = renderTests {
        val name = checkNotNull(boardName(board.title))
        val records = arrayOf(record("aaaaaaaa1111", 1), record("bbbbbbbb2222", 2), record("cccccccc3333", 3))
        val names = mapOf("aaaaaaaa1111" to SensorName("OS-787b", earlier = true), "bbbbbbbb2222" to SensorName(" "), "cccccccc3333" to SensorName("OS-787b"))
        assertEquals(listOf("OS-787b · Earlier", name, "OS-787b"), chips(DetailLevel.SIMPLE, *records, names = names))
        assertEquals(listOf("OS-787b · Earlier · aaaaaaaa", "$name · bbbbbbbb", "OS-787b · cccccccc"), chips(DetailLevel.DEVELOPER, *records, names = names))
    }

    @Test
    fun twoSensorsOfOneNameAreToldApartByTheirId() = renderTests {
        val names = listOf("aaaaaaaa1111", "bbbbbbbb2222").associateWith { SensorName("Kitchen") }
        assertEquals(listOf("Kitchen · aaaaaaaa", "Kitchen · bbbbbbbb"), chips(DetailLevel.SIMPLE, record("aaaaaaaa1111", 1), record("bbbbbbbb2222", 2), names = names))
    }

    /** The ids and the ends of the board names tell the chips apart, so a chip has to show all of its words. */
    @Test
    fun everyWordOfALongNameIsInViewAtLargeFonts() = renderTests {
        val boards = BundledCatalog.templates.mapNotNull { boardName(it.title) }.distinct()
        val twoOfEach = boards.indices.flatMap { listOf("${it}aaaaaaa1111", "${it}bbbbbbb2222") }
        val named = listOf("aaaaaaaa1111", "bbbbbbbb2222")
        val things = twoOfEach + named
        val names = named.associateWith { SensorName("مستشعر غرفة المعيشة", earlier = true) }
        val state = HistoryUiState(metric = MetricCatalog.shared.union.value.first(), thing = things.last(), things = things, boards = twoOfEach.associateWith { boards[it.take(1).toInt()] }, sensorNames = names)
        for (direction in LayoutDirection.entries) {
            for (scale in listOf(1f, 2f, 3.1f)) {
                render {
                    var width = 0f
                    setContent {
                        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale), LocalLayoutDirection provides direction) {
                            width = with(LocalDensity.current) { ROW.toPx() }
                            MaterialTheme { Box(Modifier.width(ROW)) { ThingChips(state, DetailLevel.SIMPLE, onSelect = {}) } }
                        }
                    }
                    awaitContent()
                    val nodes = onAllNodes(hasClickAction()).fetchSemanticsNodes()
                    assertEquals(things.size, nodes.size)
                    nodes.forEach { node ->
                        val out = mutableListOf<TextLayoutResult>()
                        node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(out)
                        val text = out.single().layoutInput.text.text
                        val at = "$text, $direction, font ${scale}x"
                        val read = node.config[SemanticsProperties.Text].single().text
                        assertEquals(text.filterNot { it == '\u2068' || it == '\u2069' }, read, "$at: what is read")
                        // Each part has a direction of its own, else the dot ends up on the wrong side.
                        assertEquals(direction == LayoutDirection.Rtl && " · " in read, text.startsWith('\u2068'), at)
                        assertTrue(node.size.width <= width + 1, "$at: the chip is ${node.size.width} px on a row of $width")
                        val layout = out.single()
                        assertTrue(!layout.hasVisualOverflow && (0 until layout.lineCount).none(layout::isLineEllipsized), "$at: cut")
                        assertEquals(text.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = false), at)
                    }
                }
            }
        }
    }

    @Test
    fun theNameOfABoardLeavesItsSensorsOut() {
        assertEquals("M5Stack CoreS3", boardName("M5Stack CoreS3 with Plantower PMSA003, Bosch Sensortec BMI270"))
        assertEquals("A board", boardName("A board"))
        assertEquals(null, boardName(null))
    }

    private companion object {
        /** The chips on a 320 dp phone, inside the padding of the screen. */
        val ROW = 288.dp
    }
}
