package space.opensensor.discover

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import space.opensensor.publicfeed.CellRow
import space.opensensor.publicfeed.LatLng
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.inLanguage
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The first open says what the map really has, and the card's actions stay inside the peek. */
@OptIn(ExperimentalTestApi::class)
class FirstRunCardTest {
    private val first = DiscoverUiState(firstRun = true, publicSensors = true, loading = false)
    private val areas = listOf(CellRow(1L, devices = 1, updatedEpochMs = 0L, stats = emptyMap()))

    private var shownData: LatLng? = null

    private suspend fun ComposeUiTest.show(state: DiscoverUiState, onAddSensor: (() -> Unit)? = {}) {
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1f)) {
                MaterialTheme {
                    Column(Modifier.width(360.dp).testTag(PEEK)) {
                        val strings = discoverStrings()
                        SheetHandle(open = false, strings = strings, onToggle = {})
                        SheetContent(
                            state, strings, simple = true, showAll = false, infoButton = { _, _ -> },
                            onAddSensor = onAddSensor, onExplore = {}, onPickProperty = {}, onShowProperty = {}, onRetry = {}, onRetryLoad = {}, onTurnOn = {},
                            onPickCell = {}, onPickOwn = {}, highlight = null, clearSignal = 0, onHighlight = {}, now = 0L, onShowData = { shownData = it },
                        )
                    }
                }
            }
        }
        awaitContent()
    }

    private fun ComposeUiTest.count(text: String) = onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().size

    private fun ComposeUiTest.assertActionsInsideThePeek() {
        val top = onNodeWithTag(PEEK).fetchSemanticsNode().boundsInRoot.top
        val end = with(density) { (onNodeWithText("Explore").fetchSemanticsNode().boundsInRoot.bottom - top).toDp() }
        assertTrue(end <= PEEK_HEIGHT, "Explore ends at $end, below the $PEEK_HEIGHT peek")
    }

    @Test
    fun whileItLoadsItSaysSo() = runComposeUiTest {
        show(first.copy(loading = true))
        assertEquals(1, count("Loading"))
        assertEquals(0, count("Public sensors"))
        assertActionsInsideThePeek()
    }

    @Test
    fun anAreaWithNoDataSaysSoAndWhereTheDataIs() = runComposeUiTest {
        show(first.copy(covered = listOf("GH", "EG")))
        assertEquals(1, count("No public data in this area yet"))
        assertEquals(1, count("Data covers Ghana, Egypt"))
        assertEquals(0, count("near you"))
        assertActionsInsideThePeek()
    }

    @Test
    fun whereNoSensorCanBeAddedTheListShowsAtOnce() = runComposeUiTest {
        show(first.copy(rows = areas), onAddSensor = null)
        assertEquals(0, count("Add your sensor"))
        assertEquals(0, count("Explore"))
        assertEquals(1, count("1 sensor area in view"))
    }

    /** The card and the empty view under it both lead to the data. */
    @Test
    fun aViewWithNoDataOffersTheWayToSome() = renderTests {
        for (firstRun in listOf(true, false)) {
            render {
                shownData = null
                show(first.copy(firstRun = firstRun, covered = listOf("GH"), dataAt = LatLng(5.6, -0.2)))
                assertEquals(0, count("Explore"))
                onNodeWithText("Show where data is").performClick()
                assertEquals(LatLng(5.6, -0.2), shownData)
            }
        }
    }

    @Test
    fun noWayIsOfferedToDataThatIsNotKnown() = runComposeUiTest {
        show(first.copy(firstRun = false))
        assertEquals(1, count("No public data in this area yet"))
        assertEquals(0, count("Show where data is"))
    }

    @Test
    fun manyCountriesAreCutToThree() = runComposeUiTest {
        show(first.copy(covered = listOf("GH", "EG", "KE", "NG")))
        assertEquals(1, count("Data covers Ghana, Egypt, Kenya and more"))
    }

    @Test
    fun afterTheCardIsGoneAnEmptyViewStillSaysWhereTheDataIs() = runComposeUiTest {
        show(first.copy(firstRun = false, covered = listOf("GH", "EG")))
        assertEquals(1, count("No public data in this area yet"))
        assertEquals(1, count("Data covers Ghana, Egypt"))
    }

    @Test
    fun aFailedReadShowsRetry() = runComposeUiTest {
        show(first.copy(loadFailed = true))
        assertEquals(1, count("Could not load public sensors"))
        assertEquals(1, count("Retry"))
        assertEquals(0, count("near you"))
    }

    @Test
    fun nearYouIsSaidOnlyWhenAnAreaIsNear() = runComposeUiTest {
        show(first.copy(rows = areas))
        assertEquals(1, count("Public sensors, shown as areas"))
        assertEquals(0, count("near you"))
    }

    @Test
    fun anAreaNearThePhoneIsNamedSo() = runComposeUiTest {
        show(first.copy(rows = areas, nearYou = true))
        assertEquals(1, count("Public sensors near you, shown as areas"))
        assertActionsInsideThePeek()
    }

    /** The app in Arabic, so the line, its comma and the country names all come out as a user sees them. */
    @Test
    fun theCountryLineRendersInArabic() = renderTests {
        inLanguage("ar") {
            render {
                show(first.copy(covered = listOf("GH", "EG")))
                assertEquals(1, count("لا توجد بيانات عامة في هذه المنطقة بعد"))
                assertEquals(1, count("تغطي البيانات غانا، مصر"))
            }
        }
    }

    private companion object {
        const val PEEK = "peek"
    }
}
