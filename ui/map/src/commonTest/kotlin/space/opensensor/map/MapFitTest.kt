package space.opensensor.map

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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

    /** A map of [height] dp under Discover's insets. Its fit is skipped when they leave no room. */
    private inner class FakeMap(scope: TestScope, height: Int, movable: Boolean = true) {
        val height = MutableStateFlow(height)
        var fitted = false
        var fits = 0

        init {
            scope.backgroundScope.launch {
                MapFit.whenRoom(
                    sizes = this@FakeMap.height,
                    due = { MapFit.due(town, movable, fitted, if (fitted) town else null) },
                    fit = { (this@FakeMap.height.value > INSETS).also { if (it) fits++ } },
                    onFitted = { fitted = true },
                )
            }
        }
    }

    @Test
    fun aFitWithNoRoomStaysDueUntilTheMapGrows() = runTest {
        for (movable in listOf(true, false)) {
            val map = FakeMap(this, height = INSETS, movable)
            runCurrent()
            assertFalse(map.fitted, "no room, so not fitted")
            map.height.value = INSETS - 20
            runCurrent()
            assertFalse(map.fitted, "still no room")
            map.height.value = 800
            runCurrent()
            assertTrue(map.fitted, "fitted once there is room")
            assertEquals(1, map.fits)
        }
    }

    @Test
    fun aFitThatRanIsNotRepeatedWhenTheMapChangesSize() = runTest {
        val map = FakeMap(this, height = 800)
        runCurrent()
        assertEquals(1, map.fits)
        for (height in listOf(INSETS, 700, 800)) {
            map.height.value = height
            runCurrent()
        }
        assertEquals(1, map.fits)
    }

    private companion object {
        /** 120 dp over the map and 200 dp under it. */
        const val INSETS = 320
    }
}
