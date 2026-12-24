package space.opensensor.map

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.spatialk.geojson.Position
import space.opensensor.publicfeed.GeoBounds
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [BaseMap] tells its caller when a view is not one to save, over a map without an engine
 * ([FitAndRestEffects]). Rendered headless on the iOS simulator (verifyIos).
 */
@OptIn(ExperimentalTestApi::class)
class FitPendingTest {
    private val region = GeoBounds(west = -3.3, south = 4.7, east = 1.2, north = 11.2)
    private val opened = CameraPosition(center = Position(longitude = 0.0, latitude = 8.0), zoom = 3.0)
    private val fitted = CameraPosition(center = Position(longitude = -1.0, latitude = 7.9), zoom = 6.0)

    private var view by mutableStateOf(MapFit.View(DpSize(800.dp, 293.dp), opened, region))
    private val rests = mutableListOf<CameraRest>()
    private var moves = 0
    private var sent: CameraPosition? = null
    private var engineLags = false

    private fun ComposeUiTest.show(area: GeoBounds?) {
        setContent {
            FitAndRestEffects(
                map = this@FitPendingTest,
                shown = { view },
                cameraOver = { fitted.takeIf { view.size.height > 320.dp } },
                moveMap = {
                    sent = it
                    if (!engineLags) view = view.copy(camera = it)
                },
                lastMoveByHand = { false },
                viewportInsets = PaddingValues(top = 120.dp, bottom = 200.dp),
                fitOnce = area,
                movable = true,
                onCameraRest = { rests += it },
                onMoved = { moves++ },
            )
        }
        waitForIdle()
    }

    @Test
    fun aRestIsPendingUntilTheFitRuns() = runComposeUiTest {
        show(region)
        assertTrue(rests.last().fitPending, "no room, so the region is still to be fitted")
        view = view.copy(size = DpSize(390.dp, 700.dp))
        waitForIdle()
        assertEquals(6.0, rests.last().zoom)
        assertFalse(rests.last().fitPending)
    }

    @Test
    fun aViewThePersonMovedToIsNotPending() = runComposeUiTest {
        show(region)
        val before = moves
        view = view.copy(camera = opened.copy(zoom = 9.0))
        waitForIdle()
        assertEquals(9.0, rests.last().zoom)
        assertFalse(rests.last().fitPending)
        assertEquals(before + 1, moves, "one move, though the rest is reported again")
    }

    @Test
    fun anEarlyRestBeforeTheFittedViewIsPending() = runComposeUiTest {
        engineLags = true
        view = view.copy(size = DpSize(390.dp, 700.dp))
        show(region)
        assertEquals(fitted, sent)
        assertTrue(rests.all { it.fitPending }, "the view before the fit is not one to save")
        view = view.copy(camera = fitted)
        waitForIdle()
        assertEquals(6.0, rests.last().zoom)
        assertFalse(rests.last().fitPending)
    }

    @Test
    fun aRotationAtAnyMomentFindsTheFittedViewOrFitsAgain() = runComposeUiTest {
        engineLags = true
        view = view.copy(size = DpSize(390.dp, 700.dp))
        var registry by mutableStateOf(SaveableStateRegistry(null) { true })
        var built by mutableStateOf(true)
        var checked = 0

        // What the state saved right now would do to a map built again.
        fun keptOrDue() {
            val fitDone = registry.performSave().values.flatten().any { (it as? MutableState<*>)?.value == true }
            assertTrue(!fitDone || rests.any { !it.fitPending && it.zoom == 6.0 }, "fitted, and no view to come back to")
            checked++
        }
        fun rotate() {
            val saved = registry.performSave()
            built = false
            waitForIdle()
            registry = SaveableStateRegistry(saved) { true }
            built = true
            sent = null
            waitForIdle()
        }
        setContent {
            CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
                if (built) {
                    FitAndRestEffects(
                        map = this@FitPendingTest, shown = { view }, cameraOver = { fitted },
                        moveMap = { sent = it }, lastMoveByHand = { false }, viewportInsets = PaddingValues(), fitOnce = region, movable = true,
                        onCameraRest = {
                            keptOrDue()
                            rests += it
                        },
                        onMoved = {},
                    )
                }
            }
        }
        waitForIdle()
        keptOrDue()
        // Rotated before the fitted view is there, the map built again sends the fit once more.
        rotate()
        assertEquals(fitted, sent)
        view = view.copy(camera = fitted)
        waitForIdle()
        keptOrDue()
        // Rotated after it, the view is kept and no fit is sent.
        assertFalse(rests.last().fitPending)
        rotate()
        assertNull(sent)
        assertTrue(checked > 3)
    }

    @Test
    fun aMapWithNoAreaToFitIsNeverPending() = runComposeUiTest {
        show(null)
        assertFalse(rests.last().fitPending)
    }
}
