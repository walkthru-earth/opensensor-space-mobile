package space.opensensor.map

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.spatialk.geojson.Position
import space.opensensor.publicfeed.GeoBounds
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** When [BaseMap] fits its area, once for a map the person moves and on each new area for a still one. */
@OptIn(ExperimentalCoroutinesApi::class)
class MapFitTest {
    private val town = GeoBounds(west = -0.25, south = 5.55, east = -0.15, north = 5.65)
    private val wider = GeoBounds(west = -0.35, south = 5.55, east = -0.15, north = 5.70)

    @Test
    fun aMapThePersonMovesFitsOnceAndKeepsTheirView() {
        assertTrue(MapFit.due(town, movable = true, fitted = false, fittedTo = null))
        assertFalse(MapFit.due(town, movable = true, fitted = true, fittedTo = town))
        assertFalse(MapFit.due(wider, movable = true, fitted = true, fittedTo = town))
        // After a rotation the area is forgotten, the fit is not.
        assertFalse(MapFit.due(wider, movable = true, fitted = true, fittedTo = null))
    }

    @Test
    fun aStillMapFitsEachNewAreaAndOnlyThen() {
        assertTrue(MapFit.due(town, movable = false, fitted = false, fittedTo = null))
        assertFalse(MapFit.due(town, movable = false, fitted = true, fittedTo = town))
        assertTrue(MapFit.due(wider, movable = false, fitted = true, fittedTo = town))
        assertTrue(MapFit.due(town, movable = false, fitted = true, fittedTo = null))
    }

    @Test
    fun aFitIsPendingOnlyWithAnAreaThatIsStillDue() {
        assertTrue(MapFit.pending(town, movable = true, fitted = false, fittedTo = null))
        assertFalse(MapFit.pending(town, movable = true, fitted = true, fittedTo = null))
        assertFalse(MapFit.pending(null, movable = true, fitted = false, fittedTo = null))
    }

    /** A map of [height] dp under Discover's insets. No camera fits when they leave no room. */
    private inner class FakeMap(scope: TestScope, height: Int, movable: Boolean = true, private val engineLags: Boolean = false, private val asked: CompletableDeferred<Unit>? = null, areaKnown: Boolean = true) {
        private val area = CompletableDeferred<Unit>().apply { if (areaKnown) complete(Unit) }
        private val views = MutableStateFlow(MapFit.View(size(height), START, wider))
        val camera get() = views.value.camera
        var fitted = false
        var movedAway = 0
        var gestureGoesOn = false
        val hand = HandMoves { gestureGoesOn }

        /** The camera of a command the engine did not carry out yet, with [engineLags]. */
        var sent: CameraPosition? = null

        init {
            scope.backgroundScope.launch {
                area.await()
                MapFit.whenRoom(
                    views = views,
                    due = { MapFit.due(town, movable, fitted, if (fitted) town else null) },
                    cameraFor = {
                        asked?.await()
                        FITTED.takeIf { views.value.size.height > INSETS.dp }
                    },
                    move = { if (engineLags) sent = it else moveTo(it) },
                    hand = hand,
                    onFitted = { fitted = true },
                    onMovedAway = {
                        movedAway++
                        if (movable) fitted = true
                    },
                )
            }
        }

        /** The area to fit arrives, with [areaKnown] false until then. */
        fun nameArea() = area.complete(Unit)

        fun moveTo(camera: CameraPosition) = views.update { it.copy(camera = camera) }

        fun panTo(camera: CameraPosition) {
            hand.gestureStarted()
            moveTo(camera)
        }

        /** A new height, with the [camera] the engine reports for it in the same view. */
        fun resize(height: Int, camera: CameraPosition = this.camera) {
            views.value = MapFit.View(size(height), camera, wider)
        }

        private fun size(height: Int) = DpSize(400.dp, height.dp)
    }

    @Test
    fun aFitWithNoRoomStaysDueUntilTheMapGrows() = runTest {
        for (movable in listOf(true, false)) {
            val map = FakeMap(this, height = INSETS, movable)
            runCurrent()
            assertFalse(map.fitted, "no camera fits, so not fitted")
            assertEquals(START, map.camera)
            map.resize(INSETS - 20)
            runCurrent()
            assertFalse(map.fitted, "still no room")
            map.resize(800)
            runCurrent()
            assertTrue(map.fitted, "fitted once there is room")
            assertEquals(FITTED, map.camera)
        }
    }

    @Test
    fun aFitThatRanIsNotRepeatedWhenTheMapChangesSize() = runTest {
        val map = FakeMap(this, height = 800)
        runCurrent()
        assertEquals(FITTED, map.camera)
        map.moveTo(SEARCHED)
        for (height in listOf(INSETS, 700, 800)) {
            map.resize(height)
            runCurrent()
        }
        assertEquals(SEARCHED, map.camera)
        assertEquals(0, map.movedAway, "the app's own fit and later moves are not a skipped fit's")
    }

    @Test
    fun aViewChosenAfterASkippedFitIsKeptWhenTheMapGrows() = runTest {
        for (chosen in listOf(SEARCHED, START.copy(zoom = START.zoom + 1))) {
            val map = FakeMap(this, height = INSETS)
            runCurrent()
            map.moveTo(chosen)
            runCurrent()
            map.resize(800)
            runCurrent()
            assertEquals(chosen, map.camera)
        }
    }

    @Test
    fun aCameraThatMovesWithTheSizeOrOnlyByRoundingKeepsTheFitDue() = runTest {
        val map = FakeMap(this, height = INSETS)
        runCurrent()
        map.moveTo(START.copy(center = Position(longitude = 10.0 + 1e-9, latitude = 20.0), zoom = START.zoom - 1e-9))
        runCurrent()
        map.resize(INSETS - 20, camera = START.copy(zoom = START.zoom + 0.5))
        runCurrent()
        assertEquals(0, map.movedAway)
        map.resize(800)
        runCurrent()
        assertEquals(FITTED, map.camera)
    }

    @Test
    fun aFitCountsOnlyOnceItsViewIsSeen() = runTest {
        val map = FakeMap(this, height = 800, engineLags = true)
        runCurrent()
        assertEquals(FITTED, map.sent)
        assertFalse(map.fitted, "the command is only sent")
        // The insets settle the view a little before the fit lands.
        map.moveTo(START.copy(center = Position(longitude = 10.0, latitude = 19.5)))
        runCurrent()
        assertFalse(map.fitted, "another view is not the fitted one")
        map.moveTo(FITTED)
        runCurrent()
        assertTrue(map.fitted)
    }

    @Test
    fun aFitTheEngineRoundsStillCountsAfterAWhile() = runTest {
        val map = FakeMap(this, height = 800, engineLags = true)
        runCurrent()
        map.moveTo(FITTED.copy(zoom = FITTED.zoom - 0.5))
        runCurrent()
        assertFalse(map.fitted)
        advanceTimeBy(MapFit.SEEN_MS + 1)
        assertTrue(map.fitted)
    }

    @Test
    fun aMapThatNeverMovedIsNotFittedHoweverLongItTakes() = runTest {
        val map = FakeMap(this, height = 800, engineLags = true)
        advanceTimeBy(MapFit.SEEN_MS * 3)
        assertFalse(map.fitted)
        map.moveTo(FITTED)
        runCurrent()
        assertTrue(map.fitted)
    }

    @Test
    fun aPersonsPanWhileTheFitIsWorkedOutWins() = runTest {
        val asked = CompletableDeferred<Unit>()
        val map = FakeMap(this, height = 800, asked = asked)
        runCurrent()
        map.panTo(SEARCHED)
        runCurrent()
        asked.complete(Unit)
        runCurrent()
        assertEquals(SEARCHED, map.camera)
        assertTrue(map.fitted, "the view is the person's")
        map.resize(700)
        runCurrent()
        assertEquals(SEARCHED, map.camera)
    }

    @Test
    fun aPersonsPanBeforeTheFittedViewIsSeenIsTheirView() = runTest {
        val map = FakeMap(this, height = 800, engineLags = true)
        runCurrent()
        map.panTo(SEARCHED)
        runCurrent()
        assertTrue(map.fitted)
        map.resize(700)
        runCurrent()
        assertEquals(SEARCHED, map.camera)
    }

    @Test
    fun anAppMoveAfterAPersonsPanIsNotTheirs() = runTest {
        val map = FakeMap(this, height = 800, engineLags = true, areaKnown = false)
        runCurrent()
        // Panned before there was an area to fit, so the fit still comes.
        map.panTo(SEARCHED)
        map.nameArea()
        runCurrent()
        assertEquals(FITTED, map.sent)
        // The insets settle the view a little before the fit lands.
        map.moveTo(SEARCHED.copy(zoom = SEARCHED.zoom - 0.2))
        runCurrent()
        assertFalse(map.fitted, "an old pan does not make this view the person's")
        map.moveTo(FITTED)
        runCurrent()
        assertTrue(map.fitted)
    }

    @Test
    fun aPersonsPanAfterAnAppMoveIsTheirs() = runTest {
        val map = FakeMap(this, height = 800, engineLags = true)
        runCurrent()
        map.moveTo(START.copy(zoom = START.zoom - 0.2))
        runCurrent()
        assertFalse(map.fitted, "the app's move is not the fitted view")
        map.panTo(SEARCHED)
        runCurrent()
        assertTrue(map.fitted, "the pan is")
        assertEquals(SEARCHED, map.camera)
    }

    @Test
    fun aPanStillUnderWayWhenTheFitBeginsWins() = runTest {
        val asked = CompletableDeferred<Unit>()
        val map = FakeMap(this, height = 800, asked = asked, areaKnown = false)
        runCurrent()
        map.gestureGoesOn = true
        map.panTo(START.copy(zoom = START.zoom + 1))
        map.nameArea()
        runCurrent()
        // The same gesture goes on, and the engine does not name it again.
        map.moveTo(SEARCHED)
        asked.complete(Unit)
        runCurrent()
        assertEquals(SEARCHED, map.camera)
        assertTrue(map.fitted)
    }

    @Test
    fun aHandMoveCountsFromTheFitOnwards() {
        var goesOn = false
        val hand = HandMoves { goesOn }
        assertFalse(hand.sinceFit)
        hand.gestureStarted()
        assertTrue(hand.sinceFit)
        hand.fitBegins()
        assertFalse(hand.sinceFit, "a gesture that ended before the fit")
        goesOn = true
        hand.fitBegins()
        assertFalse(hand.sinceFit, "a finger that rests on the map moved nothing")
        hand.gestureStarted()
        hand.fitBegins()
        assertTrue(hand.sinceFit, "a gesture that goes on through the fit")
    }

    private companion object {
        /** 120 dp over the map and 200 dp under it. */
        const val INSETS = 320
        val START = CameraPosition(center = Position(longitude = 10.0, latitude = 20.0), zoom = 4.0)
        val FITTED = CameraPosition(center = Position(longitude = -0.2, latitude = 5.6), zoom = 10.0)
        val SEARCHED = CameraPosition(center = Position(longitude = 31.2, latitude = 30.0), zoom = 9.0)
    }
}
