package space.opensensor.map

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.DpSize
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.interaction.MapInteractions
import org.maplibre.compose.map.CameraConstraints
import org.maplibre.compose.map.MapState
import org.maplibre.compose.map.MaplibreMap
import org.maplibre.compose.map.rememberMapState
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.util.MaplibreComposable
import org.maplibre.spatialk.geojson.BoundingBox
import org.maplibre.spatialk.geojson.Position
import space.opensensor.publicfeed.GeoBounds
import space.opensensor.publicfeed.LatLng
import kotlin.math.abs

/** Where the camera came to rest. [bounds] is the visible area, [lat] and [lng] its centre. */
data class CameraRest(val bounds: GeoBounds, val zoom: Double, val lat: Double, val lng: Double)

/**
 * The caller's sources and layers, drawn above the style. One line, because ktlint's annotation and
 * function type spacing rules disagree on how to wrap two annotations on a function type.
 */
@Suppress("ktlint:standard:annotation")
typealias MapContent = @Composable @MaplibreComposable () -> Unit

/**
 * The state of one map. It opens on [style] (a style JSON, [MapStyles] or [rememberMapStyle]) at
 * [center] and [zoom]. [content] is the caller's own sources and layers (maplibre-compose
 * `rememberGeoJsonSource`, `FillLayer`, `LineLayer` and the like, plus [NearMeLayer] last). It draws
 * above the style and recomposes like any composable, so a changed GeoJSON string updates its source.
 */
@Composable
fun rememberBaseMapState(
    style: String,
    center: LatLng,
    zoom: Double,
    content: MapContent = {},
): MapState = rememberMapState(
    baseStyle = BaseStyle.Json(style),
    initialCameraPosition = CameraPosition(center = Position(longitude = center.lng, latitude = center.lat), zoom = zoom),
) { content() }

/**
 * The map every screen shows. Zoom stays inside [MapZoom], with no rotation and no tilt, so pinch and
 * [ZoomControls] agree. [fitOnce] is an area the camera fits the first time the map is ready and
 * [viewportInsets] leave room for it, never again after a rotation, so a rebuilt map keeps the
 * person's view. A fit skipped for want of room is tried again when the map's size or the insets
 * change ([MapFit.whenRoom]), unless the camera
 * moved in between, by hand or by a search or a button, because that view is the person's. [onCameraRest] runs each time
 * the camera settles, [onMoved] on every rest after the first. [onMapClick] runs for a tap that no
 * layer of the caller consumed. Attribution is the caller's, drawn over the map. With [movable]
 * false the camera stays where the caller put it, so a map inside a scrolling list leaves drags to
 * the list. Such a map has no view of the person's to keep, so it fits [fitOnce] again each time
 * the area changes ([MapFit.due]).
 */
@Composable
fun BaseMap(
    state: MapState,
    modifier: Modifier = Modifier,
    viewportInsets: PaddingValues = PaddingValues(),
    fitOnce: GeoBounds? = null,
    onCameraRest: (CameraRest) -> Unit = {},
    onMoved: () -> Unit = {},
    onMapClick: () -> Unit = {},
    movable: Boolean = true,
) {
    val onRest by rememberUpdatedState(onCameraRest)
    val onMove by rememberUpdatedState(onMoved)
    // A map the person moves fits once, kept across a rotation, so a rebuilt map never refits over
    // their view. A still map fits each new area, so cells that arrive later stay in sight.
    var fitted by rememberSaveable { mutableStateOf(false) }
    var fittedTo by remember { mutableStateOf<GeoBounds?>(null) }
    LaunchedEffect(state, fitOnce, movable, viewportInsets) {
        val area = fitOnce ?: return@LaunchedEffect
        MapFit.whenRoom(
            views = snapshotFlow { state.viewport?.let { MapFit.View(it.size, it.cameraPosition) } }.filterNotNull(),
            due = { MapFit.due(area, movable, fitted, fittedTo) },
            // Null when the insets leave no room. An unready map counts as that too. Cancellation propagates.
            cameraFor = {
                catchingNonCancel {
                    state.cameraForBounds(BoundingBox(west = area.west, south = area.south, east = area.east, north = area.north))
                }.getOrNull()
            },
            move = state::setCameraPosition,
            onFitted = {
                fitted = true
                fittedTo = area
            },
            // The view is the person's now. A still map has no view of theirs, so its fit stays due.
            onMovedAway = { if (movable) fitted = true },
        )
    }
    LaunchedEffect(state) {
        var first = true
        snapshotFlow { state.viewport }.filterNotNull().collectLatest { vp ->
            val bounds = vp.visibleBounds
            val center = vp.cameraPosition.center
            onRest(CameraRest(GeoBounds(bounds.west, bounds.south, bounds.east, bounds.north), vp.cameraPosition.zoom, center.latitude, center.longitude))
            if (!first) onMove()
            first = false
        }
    }
    MaplibreMap(
        modifier = modifier,
        state = state,
        viewportInsets = viewportInsets,
        cameraConstraints = CameraConstraints {
            minZoom = MapZoom.MIN
            maxZoom = MapZoom.MAX
        },
        interactions = MapInteractions {
            camera {
                rotate { enabled = false }
                pitch { enabled = false }
                if (!movable) {
                    pan { enabled = false }
                    zoom { enabled = false }
                }
            }
            callbacks {
                click {
                    onUnhandled {
                        onMapClick()
                        ClickResult.Consume
                    }
                }
            }
        },
        overlay = {},
    )
}

/** When [BaseMap] fits its area. */
object MapFit {
    /**
     * True when the camera should fit [target]. A [movable] map fits once, until [fitted]. A still
     * map fits whenever [target] differs from the area it last fitted, [fittedTo].
     */
    fun due(target: GeoBounds, movable: Boolean, fitted: Boolean, fittedTo: GeoBounds?): Boolean =
        if (movable) !fitted else target != fittedTo

    /** Less than a pixel at [MapZoom.MAX], in degrees and in zoom, so engine rounding is no move. */
    private const val STILL = 1e-6

    private fun moved(from: CameraPosition, to: CameraPosition): Boolean =
        abs(to.center.latitude - from.center.latitude) > STILL ||
            abs(to.center.longitude - from.center.longitude) > STILL ||
            abs(to.zoom - from.zoom) > STILL

    /** The size of the map and the camera it shows. */
    internal data class View(val size: DpSize, val camera: CameraPosition)

    /**
     * Fits the map when it first has a size and again on each new size, while the fit is still [due].
     * [cameraFor] is the camera that shows the area. It is null when nothing fits, for example with no
     * room between the insets. `fitCameraToBounds` skips such a fit without saying so, so this asks for
     * the camera and only one given to [move] reaches [onFitted]. After a skipped fit, a camera that
     * moves while the size stays the same reaches [onMovedAway], whatever moved it. A new size cancels
     * a fit still running for the old one.
     */
    internal suspend fun whenRoom(
        views: Flow<View>,
        due: () -> Boolean,
        cameraFor: suspend () -> CameraPosition?,
        move: (CameraPosition) -> Unit,
        onFitted: () -> Unit,
        onMovedAway: () -> Unit,
    ) {
        views.map { it.size }.distinctUntilChanged().collectLatest { size ->
            if (!due()) return@collectLatest
            val camera = cameraFor()
            if (camera != null) {
                move(camera)
                onFitted()
                return@collectLatest
            }
            // Read after the skip, so the camera the insets settled on is where the watch starts.
            val skippedAt = views.first()
            val next = views.first { it.size != size || moved(skippedAt.camera, it.camera) }
            if (next.size == size) onMovedAway()
        }
    }
}
