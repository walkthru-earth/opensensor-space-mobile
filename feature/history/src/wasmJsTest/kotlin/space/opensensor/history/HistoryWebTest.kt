package space.opensensor.history

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import kotlinx.datetime.TimeZone
import org.jetbrains.compose.resources.getString
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics
import space.opensensor.settings.DetailLevel
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.inLanguage
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** History in a browser reads its own words, and its dates in the zone of the browser. */
@OptIn(ExperimentalTestApi::class)
class HistoryWebTest {
    init {
        AirFamily.install()
    }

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

    @Test
    fun inEnglish() = namesNoPhone("en", listOf("phone", "connect", "sync"))

    @Test
    fun inArabic() = namesNoPhone("ar", listOf("هاتف", "اتصل", "مزامنة"))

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
