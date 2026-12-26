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
import kotlinx.coroutines.withTimeoutOrNull
import org.maplibre.compose.MaplibreComposable
import org.maplibre.compose.camera.CameraConstraints
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.interaction.GestureOptions
import org.maplibre.compose.interaction.MapInteractions
import org.maplibre.compose.map.MapState
import org.maplibre.compose.map.MaplibreMap
import org.maplibre.compose.map.rememberMapState
import org.maplibre.compose.style.BaseStyle
import org.maplibre.spatialk.geojson.BoundingBox
import org.maplibre.spatialk.geojson.Position
import space.opensensor.publicfeed.GeoBounds
import space.opensensor.publicfeed.LatLng
import kotlin.math.abs

/**
 * Where the camera came to rest. [bounds] is the visible area, [lat] and [lng] its centre.
 * [fitPending] is true while the first fit of the map was not made yet and nobody moved the map, so
 * this is not a view to come back to.
 */
data class CameraRest(val bounds: GeoBounds, val zoom: Double, val lat: Double, val lng: Double, val fitPending: Boolean = false)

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
    val hand = remember(state) { HandMoves(gestureGoesOn = { state.cameraMotion.gestureInProgress }) }
    FitAndRestEffects(
        map = state,
        shown = {
            state.viewport?.let { view ->
                view.visibleBounds()?.let { MapFit.View(view.size, view.cameraPosition, GeoBounds(it.west, it.south, it.east, it.north)) }
            }
        },
        // The engine runs its commands in order, so this fit reads the insets given just before it.
        cameraOver = { area -> state.cameraForBounds(BoundingBox(west = area.west, south = area.south, east = area.east, north = area.north)) },
        moveMap = { state.moveCamera(it.toCameraUpdate()) },
        hand = hand,
        viewportInsets = viewportInsets,
        fitOnce = fitOnce,
        movable = movable,
        onCameraRest = onCameraRest,
        onMoved = onMoved,
    )
    MaplibreMap(
        modifier = modifier,
        state = state,
        viewportInsets = viewportInsets,
        cameraConstraints = CameraConstraints {
            minZoom = MapZoom.MIN
            maxZoom = MapZoom.MAX
        },
        renderOptions = mapRenderOptions,
        gestureOptions = GestureOptions {
            rotate { enabled = false }
            pitch { enabled = false }
            // Both stop at their limit, with no spring past it, so a pinch never shows a zoom the buttons cannot.
            pan {
                enabled = movable
                elasticity { enabled = false }
            }
            zoom {
                enabled = movable
                elasticity { enabled = false }
            }
        },
        interactions = MapInteractions {
            onGestureStart(hand::gestureStarted)
            onUnhandledClick {
                onMapClick()
                ClickResult.Consume
            }
        },
        overlay = { FirstFrameCover(state) },
    )
}

/**
 * Fits [fitOnce] and reports each rest of the camera, for [BaseMap]. [map] is the map they belong to.
 * It is reached only through [shown], [cameraOver], [moveMap] and [hand], which hears of its gestures, so a
 * test runs this without an engine.
 */
@Composable
internal fun FitAndRestEffects(
    map: Any,
    shown: () -> MapFit.View?,
    cameraOver: suspend (GeoBounds) -> CameraPosition?,
    moveMap: (CameraPosition) -> Unit,
    hand: HandMoves,
    viewportInsets: PaddingValues,
    fitOnce: GeoBounds?,
    movable: Boolean,
    onCameraRest: (CameraRest) -> Unit,
    onMoved: () -> Unit,
) {
    val onRest by rememberUpdatedState(onCameraRest)
    val onMove by rememberUpdatedState(onMoved)
    val view by rememberUpdatedState(shown)
    val fit by rememberUpdatedState(cameraOver)
    val moveTo by rememberUpdatedState(moveMap)
    // A map the person moves fits once, kept across a rotation, so a rebuilt map never refits over
    // their view. A still map fits each new area, so cells that arrive later stay in sight.
    var fitted by rememberSaveable { mutableStateOf(false) }
    var fittedTo by remember { mutableStateOf<GeoBounds?>(null) }

    fun report(now: MapFit.View, pending: Boolean) {
        val center = now.camera.center
        onRest(CameraRest(now.bounds, now.camera.zoom, center.latitude, center.longitude, pending))
    }
    LaunchedEffect(map, fitOnce, movable, viewportInsets) {
        val area = fitOnce ?: return@LaunchedEffect
        MapFit.whenRoom(
            views = snapshotFlow { view() }.filterNotNull(),
            due = { MapFit.due(area, movable, fitted, fittedTo) },
            // Null when the insets leave no room. An unready map counts as that too. Cancellation propagates.
            cameraFor = { catchingNonCancel { fit(area) }.getOrNull() },
            move = { moveTo(it) },
            hand = hand,
            // Reported before it counts, so a rotation at any moment finds this view or fits again.
            onFitted = { seen ->
                report(seen, pending = false)
                fitted = true
                fittedTo = area
            },
            // The view is the person's now. A still map has no view of theirs, so its fit stays due.
            onMovedAway = { seen ->
                if (movable) {
                    report(seen, pending = false)
                    fitted = true
                }
            },
        )
    }
    val fitArea by rememberUpdatedState(fitOnce)
    val canMove by rememberUpdatedState(movable)
    LaunchedEffect(map) {
        var last: MapFit.View? = null
        // A fit that is no longer pending is reported again, also when the camera stays where it is.
        snapshotFlow { view()?.let { it to MapFit.pending(fitArea, canMove, fitted, fittedTo) } }.filterNotNull().collectLatest { (now, pending) ->
            report(now, pending)
            if (last != null && last != now) onMove()
            last = now
        }
    }
}

/**
 * Whether the person moved the map since its fit began, for [MapFit.whenRoom]. The engine names a gesture
 * once, when it starts to move the camera ([gestureStarted]), and gives no cause for any other move. So a fit
 * forgets the gestures before it ([fitBegins]), and the fit itself, a search or a button never counts as one.
 * A gesture from before the fit still counts while [gestureGoesOn], because it is not named again.
 */
internal class HandMoves(private val gestureGoesOn: () -> Boolean = { false }) {
    var sinceFit = false
        private set

    fun gestureStarted() {
        sinceFit = true
    }

    fun fitBegins() {
        sinceFit = sinceFit && gestureGoesOn()
    }
}

/** When [BaseMap] fits its area. */
object MapFit {
    /**
     * True when the camera should fit [target]. A [movable] map fits once, until [fitted]. A still
     * map fits whenever [target] differs from the area it last fitted, [fittedTo].
     */
    fun due(target: GeoBounds, movable: Boolean, fitted: Boolean, fittedTo: GeoBounds?): Boolean =
        if (movable) !fitted else target != fittedTo

    /** True while [target] is an area the map still has to fit. False with no area. */
    fun pending(target: GeoBounds?, movable: Boolean, fitted: Boolean, fittedTo: GeoBounds?): Boolean =
        target != null && due(target, movable, fitted, fittedTo)

    /** Less than a pixel at [MapZoom.MAX], in degrees and in zoom, so engine rounding is no move. */
    private const val STILL = 1e-6

    /** How long a fit may take to show before any other view the map moved to counts as it. */
    internal const val SEEN_MS = 1_000L

    private fun moved(from: CameraPosition, to: CameraPosition): Boolean =
        abs(to.center.latitude - from.center.latitude) > STILL ||
            abs(to.center.longitude - from.center.longitude) > STILL ||
            abs(to.zoom - from.zoom) > STILL

    /** The size of the map, the camera it shows and the area in sight. */
    internal data class View(val size: DpSize, val camera: CameraPosition, val bounds: GeoBounds)

    /**
     * Fits the map when it first has a size and again on each new size, while the fit is still [due].
     * [cameraFor] is the camera that shows the area. It is null when nothing fits, for example with no
     * room between the insets. `fitCameraToBounds` skips such a fit without saying so, so this asks for
     * the camera. [move] only sends it to the engine, so [onFitted] waits for the view it leads to. An
     * engine that shows it a little differently is taken at its word after [SEEN_MS]. A gesture, which
     * [hand] hears of, wins over a fit that is still worked out or not yet seen. After a skipped
     * fit, a camera that moves while the size stays the same reaches [onMovedAway], whatever moved it.
     * A new size cancels a fit still running for the old one.
     */
    internal suspend fun whenRoom(
        views: Flow<View>,
        due: () -> Boolean,
        cameraFor: suspend () -> CameraPosition?,
        move: (CameraPosition) -> Unit,
        hand: HandMoves,
        onFitted: (View) -> Unit,
        onMovedAway: (View) -> Unit,
    ) {
        views.map { it.size }.distinctUntilChanged().collectLatest { size ->
            if (!due()) return@collectLatest
            hand.fitBegins()
            val asked = views.first()
            val camera = cameraFor()
            if (camera != null) {
                val before = views.first()

                fun View.left() = size != before.size || moved(before.camera, this.camera)

                fun View.shows() = !moved(camera, this.camera)
                if (hand.sinceFit && moved(asked.camera, before.camera)) return@collectLatest onMovedAway(before)
                move(camera)
                val seen = withTimeoutOrNull(SEEN_MS) { views.first { it.shows() || (hand.sinceFit && it.left()) } }
                    ?: views.first { it.shows() || it.left() }
                // The next size runs its own fit.
                if (seen.size == size) onFitted(seen)
                return@collectLatest
            }
            // Read after the skip, so the camera the insets settled on is where the watch starts.
            val skippedAt = views.first()
            val next = views.first { it.size != size || moved(skippedAt.camera, it.camera) }
            if (next.size == size) onMovedAway(next)
        }
    }
}
