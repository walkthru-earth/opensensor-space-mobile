package space.opensensor.map

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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

    private fun ComposeUiTest.show(area: GeoBounds?) {
        setContent {
            FitAndRestEffects(
                map = this@FitPendingTest,
                shown = { view },
                cameraOver = { fitted.takeIf { view.size.height > 320.dp } },
                moveMap = { view = view.copy(camera = it) },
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
    fun aMapWithNoAreaToFitIsNeverPending() = runComposeUiTest {
        show(null)
        assertFalse(rests.last().fitPending)
    }
}
