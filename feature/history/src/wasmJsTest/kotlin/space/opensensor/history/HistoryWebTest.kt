package space.opensensor.history

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.datetime.TimeZone
import org.jetbrains.compose.resources.getString
import space.opensensor.data.history.HistoryRange
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics
import space.opensensor.settings.DetailLevel
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.awaitUntil
import space.opensensor.uitest.inLanguage
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import space.opensensor.units.UnitFormatter
import space.opensensor.units.UnitSystem
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The two dates of a span keep their words together with it. */
private const val NO_BREAK_SPACE = '\u00A0'

/** History in a browser reads its own words, and its dates in the zone of the browser. */
@OptIn(ExperimentalTestApi::class)
class HistoryWebTest {
    init {
        AirFamily.install()
    }

    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)

    @AfterTest
    fun tearDown() = scope.cancel()

    private fun ComposeUiTest.words(): String = listOf(SemanticsProperties.Text, SemanticsProperties.ContentDescription).flatMap { key ->
        onAllNodes(SemanticsMatcher.keyIsDefined(key), useUnmergedTree = true).fetchSemanticsNodes().map { it.config[key].joinToString() }
    }.joinToString("\n").replace(NO_BREAK_SPACE, ' ')

    private fun namesNoPhone(language: String, forbidden: List<String>) = renderTests {
        inLanguage(language) {
            render {
                setContent { OpenSensorTheme { ArchiveCard(HistoryUiState(metric = AirMetrics.PM25), DetailLevel.DEVELOPER) } }
                awaitContent()
                val card = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true).fetchSemanticsNodes()
                    .joinToString("\n") { node -> node.config[SemanticsProperties.Text].joinToString() }
                // The title of a card shows in capitals.
                assertTrue(card.contains(getString(historyCopy.archive), ignoreCase = true), card)
                val shown = listOf(card, getString(historyCopy.noThing), getString(historyCopy.trackSource)).joinToString("\n")
                assertEquals(emptyList(), forbidden.filter { shown.contains(it, ignoreCase = true) }, shown)
            }
        }
    }

    /** The whole screen over a real controller, every range at every level. The map of the track is left out. */
    private fun theScreenNamesNoPhone(language: String, forbidden: List<String>) = renderTests {
        inLanguage(language) {
            for (level in DetailLevel.entries) {
                render {
                    val history = historyOf(scope)
                    setContent { OpenSensorTheme { Box(Modifier.requiredHeight(4_000.dp)) { HistoryScreen(history, UnitFormatter(UnitSystem.METRIC), level) { HistoryTopBar(onBack = {}) } } } }
                    awaitContent()
                    for (range in HistoryRange.entries) {
                        history.setRange(range)
                        awaitUntil { history.state.value.let { it.range == range && !it.initializing && it.series != null } }
                        waitForIdle()
                        val shown = words()
                        val pattern = when (range) {
                            HistoryRange.DAY -> "EEEE d MMMM"
                            HistoryRange.WEEK, HistoryRange.MONTH -> "d MMM"
                            HistoryRange.YEAR -> "MMM yyyy"
                        }
                        val lastDay = formatEpoch(history.state.value.window.toS - 1, TimeZone.UTC, pattern)
                        assertTrue(lastDay in shown, "$range $lastDay\n$shown")
                        assertTrue(shown.contains(getString(historyCopy.archive), ignoreCase = true), shown)
                        // The ten days hold twelve rounds of the hourly means 10 to 29.
                        if (range == HistoryRange.MONTH || range == HistoryRange.YEAR) assertTrue("19.5" in shown.lines(), "$range\n$shown")
                        assertEquals(emptyList(), forbidden.filter { shown.contains(it, ignoreCase = true) }, shown)
                    }
                }
            }
            render {
                val history = historyOf(scope, empty = true)
                setContent { OpenSensorTheme { HistoryScreen(history, UnitFormatter(UnitSystem.METRIC), DetailLevel.DETAILED) { HistoryTopBar(onBack = null) } } }
                awaitContent()
                assertEquals(emptyList(), forbidden.filter { words().contains(it, ignoreCase = true) }, words())
            }
        }
    }

    @Test
    fun theWholeScreenInEnglish() = theScreenNamesNoPhone("en", listOf("phone", "connect", "sync"))

    @Test
    fun theWholeScreenInArabic() = theScreenNamesNoPhone("ar", listOf("موبايل", "اتصال", "مزامنة"))

    @Test
    fun inEnglish() = namesNoPhone("en", listOf("phone", "connect", "sync"))

    @Test
    fun inArabic() = namesNoPhone("ar", listOf("موبايل", "اتصال", "مزامنة"))

    /** Accra keeps UTC, Cairo is two hours ahead in December and three in summer. */
    @Test
    fun timesFollowTheZone() = inLanguage("en") {
        val winter = 1_798_146_000L // 2026-12-24T21:00Z
        val summer = 1_782_334_800L // 2026-06-24T21:00Z
        val pattern = "EEE d MMM HH:mm"
        assertEquals("Thu 24 Dec 21:00", formatEpoch(winter, TimeZone.of("Africa/Accra"), pattern))
        assertEquals("Thu 24 Dec 23:00", formatEpoch(winter, TimeZone.of("Africa/Cairo"), pattern))
        assertEquals("Thu 25 Jun 00:00", formatEpoch(summer, TimeZone.of("Africa/Cairo"), pattern))
    }
}
