package space.opensensor.map

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.stringResource
import org.maplibre.compose.MaplibreComposable
import org.maplibre.compose.location.LocationAccuracy
import org.maplibre.compose.location.LocationProvider
import org.maplibre.compose.location.LocationPuckLayer
import org.maplibre.compose.location.LocationPuckStyle
import org.maplibre.compose.location.LocationRequest
import org.maplibre.compose.location.LocationState
import org.maplibre.compose.location.rememberLocationState
import org.maplibre.compose.map.MapState
import org.maplibre.spatialk.geojson.Position
import org.maplibre.spatialk.units.extensions.meters
import space.opensensor.designsystem.FloatingControl
import space.opensensor.designsystem.FloatingIconButton
import space.opensensor.designsystem.FloatingSurface
import space.opensensor.designsystem.LocalReduceMotion
import space.opensensor.designsystem.MinTouchSpacing
import space.opensensor.map.resources.Res
import space.opensensor.map.resources.map_access_cancel
import space.opensensor.map.resources.map_access_continue
import space.opensensor.map.resources.map_access_not_now
import space.opensensor.map.resources.map_access_open_settings
import space.opensensor.map.resources.map_near_me
import space.opensensor.map.resources.map_near_me_access_body
import space.opensensor.map.resources.map_near_me_access_title
import space.opensensor.map.resources.map_near_me_none
import space.opensensor.map.resources.map_near_me_settings_body
import space.opensensor.map.resources.map_near_me_settings_title
import space.opensensor.permissions.AccessDialogTexts
import space.opensensor.permissions.AccessDialogs
import space.opensensor.permissions.RuntimeAccess
import space.opensensor.publicfeed.H3Grid
import space.opensensor.publicfeed.LatLng
import kotlin.time.Duration.Companion.seconds

/**
 * Approximate foreground location, asked only from the "Near me" tap (docs/devices-and-discovery.md,
 * "Centring the map and Near me"), through the shared permission policy (`:ui:permissions`).
 * Android asks for ACCESS_COARSE_LOCATION alone, iOS for When In Use with reduced accuracy as the
 * default (Info.plist). After a denial the system no longer asks, so the tap offers settings. A browser
 * asks for location with high accuracy off and has no settings page to offer.
 */
@Composable
internal expect fun rememberApproximateLocationAccess(): RuntimeAccess

/**
 * Whether a refused location can be changed on a settings page this app can open. Where it cannot, a
 * refused tap says that no location was found, so the button never stays silent.
 */
internal expect val locationSettingsLink: Boolean

/** The coarse location of this platform, null on a device without a location service. Called only after a granted tap. */
@Composable
internal expect fun rememberCoarseLocationProvider(): LocationProvider?

/**
 * "Near me" for one map session, from [rememberNearMe]. Its location stays null until the user taps
 * and grants, so no location provider exists before that. The fix only draws the puck
 * ([NearMeLayer]). The camera moves to the centre of a coarse cell of the fix ([NearMeButton]), so a
 * saved camera never holds the fix. The fix is never stored, logged or sent.
 */
class NearMe internal constructor(
    internal val location: LocationState?,
    internal val recenter: Int,
    internal val access: RuntimeAccess,
    internal val refused: Boolean = false,
    internal val onTap: () -> Unit,
)

// Low maps to Core Location's kilometre accuracy and Android's low-power fused request, which is
// enough for the resolution 6 cell of NEAR_ME_RES and works with a coarse grant.
private val NEAR_ME_REQUEST = LocationRequest {
    accuracy = LocationAccuracy.Low
    minimumInterval = 30.seconds
    minimumDistance = 200.meters
}

/**
 * One [NearMe] for the map on screen. Nothing asks for location until the first tap of
 * [NearMeButton]. Each later tap recentres on the next fix.
 */
@Composable
fun rememberNearMe(): NearMe {
    val access = rememberApproximateLocationAccess()
    var active by remember { mutableStateOf(false) }
    var recenter by remember { mutableIntStateOf(0) }
    var refused by remember { mutableStateOf(false) }
    val provider = if (active) rememberCoarseLocationProvider() else null
    val location = provider?.let { rememberLocationState(provider = it, request = NEAR_ME_REQUEST) }
    return NearMe(location, recenter, access, refused) {
        refused = false
        if (active) {
            recenter++
        } else {
            // A fresh "no" leaves the map as it is. A later tap offers settings once the system
            // stops asking (PermissionFlow).
            access.run(onDeclined = { refused = !locationSettingsLink }) {
                active = true
                recenter++
            }
        }
    }
}

/**
 * A blue puck and accuracy circle for [nearMe], nothing before the first granted tap. Call it last in
 * the map's content, so it draws above the caller's layers. [MapCache.configure] gives the engine the
 * plugin it draws with.
 */
@Composable
@MaplibreComposable
fun NearMeLayer(nearMe: NearMe) {
    val location = nearMe.location ?: return
    LocationPuckLayer(id = "map-near-me", locationState = location) { style = PUCK }
}

private val PUCK = LocationPuckStyle(
    color = Color.Blue,
    shadowRadius = 13.dp,
    shadowColor = Color.Black.copy(alpha = 0.4f),
    bearingArrowColor = Color.Blue,
    bearingAccuracyRadius = 48.dp,
    bearingAccuracyColor = Color.Blue.copy(alpha = 0.35f),
    accuracyColor = Color.Blue.copy(alpha = 0.15f),
    accuracyBorderWidth = 0.5.dp,
    accuracyBorderColor = Color.Blue,
)

/**
 * Where "Near me" points the camera. The centre of the resolution [NEAR_ME_RES] cell holding the
 * fix, never the fix itself, because a resting camera may be saved (Discover keeps it in
 * `DiscoverPrefs`). Null when the platform has no H3 binding or the fix has no cell, and the map
 * then stays where it is.
 */
fun nearMeTarget(h3: H3Grid, lat: Double, lng: Double): LatLng? {
    if (!h3.available) return null
    val cell = runCatching { h3.latLngToCell(lat, lng, NEAR_ME_RES) }.getOrNull()?.takeIf { it != 0L } ?: return null
    return runCatching { h3.cellToLatLng(cell) }.getOrNull()
}

/**
 * The map button. After each granted tap, the camera moves to [target] of the next fix, usually
 * [nearMeTarget]. A fix that does not come within [NEAR_ME_WAIT] leaves the map where it is and
 * the miss is announced. The button shows the location dialogs of the shared permission policy.
 */
@Composable
fun NearMeButton(
    nearMe: NearMe,
    mapState: MapState,
    target: (lat: Double, lng: Double) -> LatLng?,
    modifier: Modifier = Modifier,
) {
    val label = stringResource(Res.string.map_near_me)
    val none = stringResource(Res.string.map_near_me_none)
    AccessDialogs(nearMe.access, nearMeAccessTexts())
    val location = nearMe.location
    val reduce = LocalReduceMotion.current
    var missed by remember { mutableStateOf(false) }
    val latestTarget by rememberUpdatedState(target)
    LaunchedEffect(nearMe.recenter, location) {
        missed = false
        if (nearMe.recenter == 0) return@LaunchedEffect
        // A granted tap has no location only without a location service, which is a miss at once.
        val fix = location?.let { withTimeoutOrNull(NEAR_ME_WAIT) { snapshotFlow { it.lastLocation }.filterNotNull().first() } }
        if (fix == null) {
            missed = true
            return@LaunchedEffect
        }
        val centre = latestTarget(fix.position.latitude, fix.position.longitude) ?: return@LaunchedEffect
        mapState.moveCamera(Position(longitude = centre.lng, latitude = centre.lat), NEAR_ME_ZOOM, reduce)
    }
    val noted = missed || nearMe.refused
    // The miss is shown beside the button as well as spoken. The note takes no width of its own, so
    // the legend beside the controls never shrinks for it. It goes on the next tap.
    Layout(
        content = {
            FloatingIconButton(
                onClick = nearMe.onTap,
                contentDescription = label,
                modifier = Modifier.semantics {
                    if (noted) stateDescription = none
                    liveRegion = LiveRegionMode.Polite
                },
            ) {
                Icon(MapIcons.MyLocation, contentDescription = null)
            }
            if (noted) {
                FloatingSurface(Modifier.clearAndSetSemantics {}, shape = FloatingControl.SmallShape) {
                    Text(none, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
                }
            }
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val button = measurables[0].measure(constraints.copy(minWidth = 0, minHeight = 0))
        val note = measurables.getOrNull(1)?.measure(Constraints(maxWidth = NOTE_MAX.roundToPx()))
        layout(button.width, button.height) {
            button.placeRelative(0, 0)
            // To the start of the button, over the map. placeRelative mirrors it in right to left.
            note?.placeRelative(-note.width - MinTouchSpacing.roundToPx(), (button.height - note.height) / 2)
        }
    }
}

/**
 * Near me's approximate location dialogs. The rationale shows only when Android says it is due,
 * the settings dialog only after the system stops asking. iOS never shows the rationale.
 */
@Composable
private fun nearMeAccessTexts() = AccessDialogTexts(
    rationaleTitle = stringResource(Res.string.map_near_me_access_title),
    rationaleBody = stringResource(Res.string.map_near_me_access_body),
    settingsTitle = stringResource(Res.string.map_near_me_settings_title),
    settingsBody = stringResource(Res.string.map_near_me_settings_body),
    continueLabel = stringResource(Res.string.map_access_continue),
    notNow = stringResource(Res.string.map_access_not_now),
    openSettings = stringResource(Res.string.map_access_open_settings),
    cancel = stringResource(Res.string.map_access_cancel),
    icon = MapIcons.MyLocation,
)

private val NOTE_MAX = 240.dp

// Long enough for a cold coarse fix indoors. Past it the map stays and the button says so.
private val NEAR_ME_WAIT = 15.seconds

// About a resolution 7 cell (edge about 1.4 km) across a few hundred pixels.
private const val NEAR_ME_ZOOM = 10.5

// Edge about 3.2 km. Coarse enough that the saved camera does not locate the user, fine enough
// that the puck stays in view at NEAR_ME_ZOOM.
internal const val NEAR_ME_RES = 6
