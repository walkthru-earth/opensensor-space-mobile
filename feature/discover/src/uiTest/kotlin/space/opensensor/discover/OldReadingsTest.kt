package space.opensensor.discover

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlinx.datetime.LocalDate
import space.opensensor.publicfeed.CellRow
import space.opensensor.publicfeed.CellStat
import space.opensensor.publicfeed.FeedProperty
import space.opensensor.publicfeed.FeedWindow
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Readings of 8 Oct 2026 opened on 23 Dec 2026, as the live feed was that day. The credit, the
 * map's spoken name, the area list and both cell sheets each carry the date, and none has a word that
 * makes them current. The screen is shared, so this holds for Android too.
 */
@OptIn(ExperimentalTestApi::class)
class OldReadingsTest {
    private val now = LocalDate(2026, 12, 23).toEpochDays() * DAY_MS
    private val endOf8Oct = LocalDate(2026, 10, 9).toEpochDays() * DAY_MS
    private val pm25 = FeedProperty("pm25", "PM2.5", "µg/m³", "Air")
    private val rows = listOf(8.0, 12.0, 22.0).mapIndexed { i, v ->
        CellRow(i.toLong(), devices = 1, updatedEpochMs = endOf8Oct, stats = mapOf("pm25" to CellStat(1, v, null, null)))
    }
    private val inView = DiscoverUiState(
        loading = false,
        publicSensors = true,
        daily = true,
        windows = listOf(FeedWindow.DAY, FeedWindow.WEEK),
        dataDate = LocalDate(2026, 10, 8),
        dictionary = listOf(pm25),
        ranked = listOf(pm25),
        property = pm25,
        rows = rows,
        newestUpdateEpochMs = endOf8Oct,
    )
    private val cell = inView.copy(selected = rows[0], selectedWindows = mapOf(FeedWindow.DAY to rows[0], FeedWindow.WEEK to rows[0]))
    private val weekOnly = cell.copy(selectedWindows = mapOf(FeedWindow.DAY to null, FeedWindow.WEEK to rows[0]))

    private fun ComposeUiTest.count(text: String) = onAllNodesWithText(text, substring = true, ignoreCase = true, useUnmergedTree = true).fetchSemanticsNodes().size

    private fun ComposeUiTest.assertDated(date: String) {
        assertTrue(count(date) > 0, "$date is on screen")
        for (word in listOf("Updated", "within the hour", "just now", "right now", "today", "Live", "24 hours", "Last hour")) {
            assertEquals(0, count(word), "$word makes an old reading look current")
        }
    }

    @Composable
    private fun Sheet(state: DiscoverUiState, simple: Boolean) = SheetContent(
        state, discoverStrings(thisYear = 2026), simple = simple, showAll = false, infoButton = { _, _ -> },
        onAddSensor = {}, onExplore = {}, onPickProperty = {}, onShowProperty = {}, onRetry = {}, onRetryLoad = {}, onTurnOn = {},
        onPickCell = {}, onPickOwn = {}, highlight = null, clearSignal = 0, onHighlight = {}, now = now,
    )

    private suspend fun ComposeUiTest.show(content: @Composable () -> Unit) {
        setContent { MaterialTheme { Column(Modifier.width(360.dp)) { content() } } }
        awaitContent()
    }

    @Test
    fun aDateGainsItsYearWhenTheScreenStaysOpenOverNewYear() = runComposeUiTest {
        // Midday, so the local year is the same in every time zone.
        var time = LocalDate(2026, 12, 31).toEpochDays() * DAY_MS + DAY_MS / 2
        mainClock.autoAdvance = false
        show {
            val (at, strings) = datedStrings { time }
            Text(dataCredits(inView, strings, at).first())
        }
        // With the clock held, words that arrive show with the next frame.
        suspend fun frames() = repeat(3) {
            mainClock.advanceTimeByFrame()
            awaitContent()
        }
        frames()
        assertEquals(1, count("8 Oct"))
        assertEquals(0, count("8 Oct 2026"))
        time += 2 * DAY_MS
        mainClock.advanceTimeBy(61_000)
        frames()
        assertEquals(1, count("8 Oct 2026"))
    }

    @Test
    fun theAreaListIsDatedAtEveryLevel() = renderTests {
        for (simple in listOf(false, true)) {
            render {
                show { Sheet(inView, simple) }
                assertDated("Data to 8 Oct")
            }
        }
    }

    @Test
    fun theCellSheetsAreDated() = renderTests {
        for ((state, simple) in listOf(cell to false, cell to true, weekOnly to true)) {
            render {
                show { Sheet(state, simple) }
                assertDated("Data to 8 Oct")
            }
        }
    }

    @Test
    fun theCreditNamesTheDataDay() = runComposeUiTest {
        show { Text(dataCredits(inView, discoverStrings(thisYear = 2026), now).first()) }
        assertDated("OpenAQ, data to 8 Oct")
    }

    @Test
    fun theCreditOfAKeptCopyNamesTheDataDayBeforeTheCopysAge() = runComposeUiTest {
        show { Text(dataCredits(inView.copy(cachedAtEpochMs = now - 2 * HOUR_MS), discoverStrings(thisYear = 2026), now).first()) }
        assertDated("OpenAQ, data to 8 Oct, cached 2")
    }

    @Test
    fun aReadingOfAnotherYearShowsItsYear() = runComposeUiTest {
        show { Text(dataCredits(inView, discoverStrings(thisYear = 2027), now).first()) }
        assertDated("OpenAQ, data to 8 Oct 2026")
    }

    @Test
    fun theMapsSpokenNameCarriesTheDate() = runComposeUiTest {
        show { Text(mapName(inView, discoverStrings(thisYear = 2026))) }
        assertDated("Data to 8 Oct")
    }

    private companion object {
        const val HOUR_MS = 3_600_000L
        const val DAY_MS = 86_400_000L
    }
}
