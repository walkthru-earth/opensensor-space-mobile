package space.opensensor.discover

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.datetime.LocalDate
import space.opensensor.family.air.AirFamily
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
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Readings of 8 Oct 2026 opened on 23 Dec 2026, as the live feed was that day. The credit, the
 * map's spoken name, the area list and both cell sheets each carry the date, and none has a word that
 * makes them current. More than two days old, a sheet starts with the age and speaks in the past. The screen is shared, so this holds for Android too.
 */
@OptIn(ExperimentalTestApi::class)
class OldReadingsTest {
    init {
        AirFamily.install()
    }

    // Midday, so it is the same day in every time zone.
    private val now = LocalDate(2026, 12, 23).toEpochDays() * DAY_MS + DAY_MS / 2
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

    private fun cellOf(value: Double, updated: Long): DiscoverUiState {
        val row = CellRow(0, devices = 1, updatedEpochMs = updated, stats = mapOf("pm25" to CellStat(1, value, null, null)))
        val scale = checkNotNull(DiscoverCollection.BUNDLED.scale("pm25"))
        val steps = CellScale.Steps(checkNotNull(StepScale.of("pm25", scale)))
        return inView.copy(rows = listOf(row), property = pm25.copy(scale = scale), scale = steps, selected = row, selectedWindows = mapOf(FeedWindow.DAY to row, FeedWindow.WEEK to row))
    }

    /** How many texts have [text]. An age keeps its words together with no-break spaces, which count as spaces here. */
    private fun ComposeUiTest.texts(text: String) = onAllNodes(
        SemanticsMatcher("has $text") { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text.lowercase() in it.text.replace('\u00A0', ' ').lowercase() } },
        useUnmergedTree = true,
    ).fetchSemanticsNodes()

    private fun ComposeUiTest.count(text: String) = texts(text).size

    private fun ComposeUiTest.assertDated(date: String) {
        assertTrue(count(date) > 0, "$date is on screen")
        for (word in listOf("Updated", "within the hour", "just now", "right now", "today", "Live", "24 hours", "Last hour", "Latest day")) {
            assertEquals(0, count(word), "$word makes an old reading look current")
        }
    }

    @Composable
    private fun Sheet(state: DiscoverUiState, simple: Boolean, now: Long = this.now) = SheetContent(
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
                assertDated("Data to 8 Oct, 76 days ago")
                assertEquals(1, count("Data to"), "the date is said once")
            }
        }
    }

    @Test
    fun theAgeStandsOnTop() = renderTests {
        for ((state, simple) in listOf(inView to true, inView to false, cell to true, cell to false)) {
            render {
                show { Sheet(state, simple) }
                val age = texts("76 days ago").single().boundsInRoot
                val others = onAllNodes(SemanticsMatcher("text or spoken words") { SemanticsProperties.Text in it.config || SemanticsProperties.ContentDescription in it.config }, useUnmergedTree = true)
                    .fetchSemanticsNodes().map { it.boundsInRoot }.filter { it != age }
                assertTrue(others.isNotEmpty() && others.all { it.top >= age.bottom }, "$age is over $others")
            }
        }
    }

    /** A reading of each mood, with the words for that day and without the advice for now. */
    @Test
    fun anOldMoodSpeaksInThePastAndGivesNoAdvice() = renderTests {
        val words = mapOf(
            8.0 to "On 8 Oct the air was fresh",
            20.0 to "On 8 Oct the air was fair",
            30.0 to "On 8 Oct it was getting hazy",
            45.0 to "On 8 Oct the air was poor",
            60.0 to "On 8 Oct it was smoky",
            90.0 to "On 8 Oct there was thick smoke",
        )
        for ((value, sentence) in words) {
            render {
                show { Sheet(cellOf(value, endOf8Oct), simple = true) }
                assertEquals(1, onAllNodes(hasContentDescription(sentence, substring = true)).fetchSemanticsNodes().size, sentence)
                for (advice in ADVICE) assertEquals(0, count(advice), "$advice is for now")
                assertEquals(1, count("7 days to 8 Oct"))
            }
        }
    }

    /** At twice the text size on a small phone the measurement goes to a line of its own and keeps its words whole. */
    @Test
    fun theMeasurementKeepsItsWordsAtLargeText() = renderTests {
        for (at in listOf(now, now - 74 * DAY_MS)) {
            render {
                setContent {
                    CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                        MaterialTheme { Column(Modifier.width(320.dp)) { Sheet(cellOf(30.0, endOf8Oct), simple = true, now = at) } }
                    }
                }
                awaitContent()
                val layouts = mutableListOf<TextLayoutResult>()
                onNode(hasText("PM2.5 raw"), useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
                val label = layouts.single()
                for (line in 0 until label.lineCount - 1) assertEquals(' ', label.layoutInput.text[label.getLineEnd(line) - 1], "line $line ends between words")
            }
        }
    }

    /** The limit. At 2 days the words are those of now. At 3 days, where a feed that runs well stands too, they are of the past. */
    @Test
    fun upToTwoDaysTheAirIsToldAsNow() = renderTests {
        val two = now - 74 * DAY_MS
        render {
            show { Sheet(cellOf(30.0, endOf8Oct), simple = true, now = two) }
            assertEquals(1, onAllNodes(hasContentDescription("Getting hazy", substring = true) and hasContentDescription("PM2.5", substring = true)).fetchSemanticsNodes().size)
            assertEquals(1, count("Sensitive people may notice it."))
            assertEquals(1, count("Latest day"))
            assertEquals(1, count("Data to 8 Oct"))
            assertEquals(0, count("ago"))
        }
        render {
            show { Sheet(cellOf(30.0, endOf8Oct), simple = true, now = two + DAY_MS) }
            assertEquals(1, count("3 days ago"))
            assertEquals(0, count("Latest day"))
        }
    }

    /** A feed that is up to date can still have an area that stopped weeks ago. */
    @Test
    fun anAreaThatStoppedSpeaksInThePastOnItsOwn() = runComposeUiTest {
        val feedDay = LocalDate(2026, 12, 22)
        show { Sheet(cellOf(30.0, endOf8Oct).copy(dataDate = feedDay), simple = true) }
        assertEquals(1, onAllNodes(hasContentDescription("On 8 Oct it was getting hazy", substring = true)).fetchSemanticsNodes().size)
        assertEquals(0, count("Latest day"))
        assertEquals(1, count("7 days"), "the week is still the one of today")
        assertEquals(0, count("7 days to"))
    }

    @Test
    fun theTimePillNamesTheDaysItsDataIsFrom() = runComposeUiTest {
        show { WindowSlider(FeedWindow.DAY, inView.windows, discoverStrings(thisYear = 2026), onWindow = {}, daily = true, past = inView.pastFeedDay(LocalDate(2026, 12, 23))) }
        val pill = onNode(hasContentDescription("Time window")).fetchSemanticsNode().config
        assertEquals("8 Oct", pill[SemanticsProperties.StateDescription])
        assertEquals(listOf("7 days to 8 Oct"), pill[SemanticsActions.CustomActions].map { it.label })
    }

    @Test
    fun theCellSheetsAreDated() = renderTests {
        for ((state, simple) in listOf(cell to false, cell to true, weekOnly to true)) {
            render {
                show { Sheet(state, simple) }
                assertDated("8 Oct")
                assertEquals(1, count("76 days ago"))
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
        val ADVICE = listOf("good time", "Fine for most", "may notice", "effort easy", "Stay inside", "No reading")
    }
}
