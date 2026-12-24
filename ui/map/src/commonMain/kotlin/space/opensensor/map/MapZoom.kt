package space.opensensor.map

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import org.maplibre.compose.camera.CameraUpdate
import org.maplibre.compose.map.MapState
import org.maplibre.spatialk.geojson.Position
import space.opensensor.designsystem.FloatingControl
import space.opensensor.designsystem.FloatingSurface
import space.opensensor.designsystem.LocalReduceMotion
import space.opensensor.map.resources.Res
import space.opensensor.map.resources.map_zoom_in
import space.opensensor.map.resources.map_zoom_out

/** The zoom range of every map, for pinch ([BaseMap]) and the buttons ([ZoomControls]) alike. */
object MapZoom {
    /** The widest view the buttons and pinch allow. */
    const val MIN = 1.0

    /** The closest view. Basemap tiles run to about 16, past that the H3 cells are all the map shows. */
    const val MAX = 16.0

    /**
     * The zoom a button press lands on, one step from [zoom] toward the basemap's range and never
     * past it. A camera already outside the range, from an older saved view, only moves the way pressed.
     */
    fun stepped(zoom: Double, step: Int): Double = (zoom + step).coerceIn(minOf(zoom, MIN), maxOf(zoom, MAX))
}

/**
 * The zoom each button press aims at. A press while the camera still eases toward an earlier press
 * steps from that target, not from the zoom the camera passes through, so quick taps add up. Once
 * the last move ends the next press starts from the camera again.
 */
internal class ZoomSteps {
    private var pending: Double? = null
    private var latest = 0

    /** One press, the zoom it aims at and the token that names it. */
    data class Step(val target: Double, val token: Int)

    fun next(current: Double, step: Int): Step {
        val target = MapZoom.stepped(pending ?: current, step)
        pending = target
        latest += 1
        return Step(target, latest)
    }

    /** The move of press [token] ended. A newer press keeps its own target, even an equal one. */
    fun settled(token: Int) {
        if (token == latest) pending = null
    }
}

/**
 * Moves the camera to [center] (kept when null) at [zoom] (kept when null). With reduce motion on it
 * snaps there, otherwise it eases. A map that is not ready yet keeps its view.
 */
suspend fun MapState.moveCamera(center: Position? = null, zoom: Double? = null, reduceMotion: Boolean) {
    catchingNonCancel {
        if (reduceMotion) {
            val now = cameraPosition
            setCameraPosition(now.copy(center = center ?: now.center, zoom = zoom ?: now.zoom))
        } else {
            animateCamera(CameraUpdate(center = center, zoom = zoom))
        }
    }
}

/**
 * Zoom in and zoom out, one compact floating pair, so the map never needs a pinch. Each half is a
 * full touch target with its own spoken name.
 */
@Composable
fun ZoomControls(mapState: MapState, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    val reduce = LocalReduceMotion.current
    val steps = remember { ZoomSteps() }
    fun zoomBy(step: Int) {
        val press = steps.next(mapState.cameraPosition.zoom, step)
        scope.launch {
            try {
                mapState.moveCamera(zoom = press.target, reduceMotion = reduce)
            } finally {
                steps.settled(press.token)
            }
        }
    }
    ZoomPair(onZoomIn = { zoomBy(1) }, onZoomOut = { zoomBy(-1) }, modifier = modifier)
}

/**
 * The two buttons alone, apart from any map, so they render in tests. They stand one over the other,
 * or lie side by side with zoom out first where the height given is too short for both.
 */
@Composable
fun ZoomPair(onZoomIn: () -> Unit, onZoomOut: () -> Unit, modifier: Modifier = Modifier) {
    FloatingSurface(modifier.semantics { isTraversalGroup = true }) {
        Layout(
            content = {
                ZoomHalf(stringResource(Res.string.map_zoom_in), MapIcons.Add, onZoomIn)
                ZoomHalf(stringResource(Res.string.map_zoom_out), MapIcons.Remove, onZoomOut)
                Box(Modifier.background(MaterialTheme.colorScheme.outlineVariant))
            },
        ) { (zoomIn, zoomOut, divider), constraints ->
            val half = FloatingControl.Size.roundToPx()
            val line = 1.dp.roundToPx()
            val inset = (FloatingControl.Inset * 2).roundToPx()
            val long = 2 * half + line
            val stands = constraints.maxHeight >= long
            val buttons = listOf(zoomIn, zoomOut).map { it.measure(Constraints.fixed(half, half)) }
            if (stands) {
                val rule = divider.measure(Constraints.fixed(half - 2 * inset, line))
                layout(half, long) {
                    buttons[0].placeRelative(0, 0)
                    rule.placeRelative(inset, half)
                    buttons[1].placeRelative(0, half + line)
                }
            } else {
                val rule = divider.measure(Constraints.fixed(line, half - 2 * inset))
                layout(long, half) {
                    buttons[1].placeRelative(0, 0)
                    rule.placeRelative(half, inset)
                    buttons[0].placeRelative(half + line, 0)
                }
            }
        }
    }
}

@Composable
private fun ZoomHalf(label: String, icon: ImageVector, onClick: () -> Unit) {
    Box(
        Modifier.size(FloatingControl.Size)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null)
    }
}
