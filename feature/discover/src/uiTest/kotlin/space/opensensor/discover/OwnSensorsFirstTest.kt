package space.opensensor.discover

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import space.opensensor.publicfeed.CellRow
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The sheet lists the user's own sensors before the public areas, and a tap opens the sensor. */
@OptIn(ExperimentalTestApi::class)
class OwnSensorsFirstTest {
    private val roof = OwnPin(OwnThing("thing-roof", "Roof", "8828308281fffff", 0L), lat = 5.6, lng = -0.2, cell = 1L)
    private val row = CellRow(1L, devices = 1, updatedEpochMs = 0L, stats = emptyMap())
    private val inView = DiscoverUiState(publicSensors = true, loading = false, rows = listOf(row), own = listOf(roof))
    private val calls = mutableListOf<String>()

    private suspend fun ComposeUiTest.show(state: DiscoverUiState, opens: Boolean = true, fontScale: Float = 1f) {
        calls.clear()
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
                MaterialTheme {
                    Column(Modifier.width(320.dp)) {
                        SheetContent(
                            state, discoverStrings(thisYear = 2026), simple = true, showAll = false, infoButton = { _, _ -> },
                            onAddSensor = {}, onExplore = {}, onPickProperty = {}, onShowProperty = {}, onRetry = {}, onRetryLoad = {}, onTurnOn = {},
                            onPickCell = {}, onPickOwn = { calls += "map ${it.thing.key}" }, highlight = null, clearSignal = 0, onHighlight = {}, now = 0L,
                            onOpenOwn = if (opens) ({ calls += "open ${it.thing.key}" }) else null,
                        )
                    }
                }
            }
        }
        awaitContent()
    }

    private fun ComposeUiTest.top(text: String) = onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().positionInRoot.y

    @Test
    fun theOwnSensorsComeBeforeWhateverTheSheetSays() = renderTests {
        val under = mapOf(
            inView to "1 sensor area in view",
            inView.copy(rows = emptyList()) to "No public data in this area yet",
            inView.copy(loadFailed = true) to "Could not load public sensors",
            inView.copy(firstRun = true) to "Public sensors, shown as areas",
        )
        for ((state, text) in under) {
            render {
                show(state)
                assertTrue(top("Your sensors") < top("Roof"), text)
                assertTrue(top("Roof") < top(text), text)
            }
        }
    }

    @Test
    fun aTapOpensTheSensorAndTheMapHasAButtonOfItsOwn() = renderTests {
        for (fontScale in listOf(1f, 3.1f)) {
            render {
                show(inView, fontScale = fontScale)
                onNodeWithText("Roof").performClick()
                val map = onNodeWithContentDescription("Show Roof on the map")
                val bounds = map.fetchSemanticsNode().touchBoundsInRoot
                assertTrue(bounds.width >= 48f && bounds.height >= 48f && bounds.right <= 320f, "$bounds at $fontScale")
                map.performClick()
                assertEquals(listOf("open thing-roof", "map thing-roof"), calls)
            }
        }
    }

    @Test
    fun whereNoSensorPageExistsTheRowStillMovesTheMap() = runComposeUiTest {
        show(inView, opens = false)
        onNodeWithContentDescription("Show Roof on the map").assertDoesNotExist()
        onNodeWithText("Roof").performClick()
        assertEquals(listOf("map thing-roof"), calls)
    }

    @Test
    fun withManySensorsThePublicPartStaysInReach() = runComposeUiTest {
        val many = List(30) { OwnPin(OwnThing("thing-$it", "Sensor $it", "8828308281fffff", 0L), 5.6, -0.2, 1L) }
        show(inView.copy(own = many))
        onNodeWithText("1 sensor area in view").performScrollTo()
        awaitContent()
        onNodeWithText("1 sensor area in view").assertIsDisplayed()
    }
}
