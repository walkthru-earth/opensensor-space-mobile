package space.opensensor.discover

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.inLanguage
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import kotlin.test.Test
import kotlin.test.assertEquals

/** Without a map the sheet says so, and offers a new start only where the app can make one. */
@OptIn(ExperimentalTestApi::class)
class MapTroubleTest {
    private suspend fun ComposeUiTest.show(trouble: MapTrouble, onReload: (() -> Unit)?) {
        setContent {
            MaterialTheme {
                SheetContent(
                    DiscoverUiState(publicSensors = true, firstRun = true), discoverStrings(), simple = true, showAll = false, infoButton = { _, _ -> },
                    onAddSensor = null, onExplore = {}, onPickProperty = {}, onShowProperty = {}, onRetry = {}, onRetryLoad = {}, onTurnOn = {},
                    onPickCell = {}, onPickOwn = {}, highlight = null, clearSignal = 0, onHighlight = {}, now = 0L, mapTrouble = trouble, onReload = onReload,
                )
            }
        }
        awaitContent()
    }

    private fun ComposeUiTest.count(text: String) = onAllNodesWithText(text).fetchSemanticsNodes().size

    @Test
    fun aBrowserOffersToReload() = renderTests {
        val said = mapOf(
            "en" to listOf("Could not load the map", "The map is still loading", "Reload", "Loading"),
            "ar" to listOf("تعذّر تحميل الخريطة", "ما زالت الخريطة قيد التحميل", "أعد التحميل", "جارٍ التحميل"),
        )
        for ((language, words) in said) {
            inLanguage(language) {
                for ((trouble, message) in mapOf(MapTrouble.FAILED to words[0], MapTrouble.SLOW to words[1])) {
                    render {
                        var reloads = 0
                        show(trouble) { reloads++ }
                        assertEquals(1, count(message))
                        assertEquals(0, count(words[3]))
                        onNode(hasText(words[2]) and hasClickAction()).performClick()
                        assertEquals(1, reloads)
                    }
                }
            }
        }
    }

    @Test
    fun aPhoneOnlySaysThatTheMapFailed() = renderTests {
        inLanguage("en") {
            render {
                show(MapTrouble.FAILED, onReload = null)
                assertEquals(1, count("Could not load the map"))
                assertEquals(0, count("Reload"))
            }
        }
    }
}
