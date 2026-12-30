@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import org.maplibre.compose.location.LocationEvent
import org.maplibre.compose.location.LocationMeasurement
import org.maplibre.compose.location.LocationProvider
import org.maplibre.compose.location.LocationRequest
import org.maplibre.compose.location.LocationUnavailableReason
import org.maplibre.spatialk.geojson.Position
import org.maplibre.spatialk.units.extensions.meters
import space.opensensor.permissions.AccessHooks
import space.opensensor.permissions.AccessKind
import space.opensensor.permissions.AccessStatus
import space.opensensor.permissions.RuntimeAccess
import kotlin.time.Clock
import kotlin.time.TimeSource

/**
 * The browser asks with the first position a page wants, so the tap asks for one and drops it. The
 * answer is not kept. A later tap asks again, and the browser decides whether it shows its question.
 */
@Composable
internal actual fun rememberApproximateLocationAccess(): RuntimeAccess {
    val access = remember { RuntimeAccess(AccessKind.APPROX_LOCATION) }
    val question = remember(access) { LocationQuestion(access::onPermissionResult) }
    DisposableEffect(question) { onDispose { question.close() } }
    access.bind(
        AccessHooks.statusBased(
            status = { if (question.granted) AccessStatus.GRANTED else AccessStatus.NOT_DETERMINED },
            requestPermission = question::ask,
            openSettings = {},
        ),
    )
    return access
}

/**
 * The newest question counts, answered through [onAnswer] unless the map is gone by then. A browser may
 * close its question without an answer, so a tap never waits for an earlier one.
 */
private class LocationQuestion(private val onAnswer: () -> Unit) {
    var granted = false
        private set
    private var newest = 0

    fun ask() {
        val asked = ++newest
        askForLocation { allowed ->
            if (asked == newest) {
                granted = allowed
                onAnswer()
            }
        }
    }

    fun close() {
        newest++
    }
}

/** A browser has no page for its location settings that a web page could open. */
internal actual val locationSettingsLink: Boolean = false

@Composable
internal actual fun rememberCoarseLocationProvider(): LocationProvider? = CoarseWebLocation

/** The accuracy circle of a position rounded to [watchCoarse]'s 0.01 degrees, about 1.1 km. */
private const val COARSE_METERS = 1_000.0

/**
 * The browser's location with high accuracy off, rounded before Kotlin sees it. A browser has no
 * permission for an approximate location, so a computer on Wi-Fi could answer with the house. The
 * library's own provider asks with high accuracy on and passes the exact position.
 */
private object CoarseWebLocation : LocationProvider {
    override fun updates(request: LocationRequest): Flow<LocationEvent> = callbackFlow {
        val watch = watchCoarse(
            onPosition = { lat, lng, accuracy ->
                val measurement = LocationMeasurement(
                    position = Position(longitude = lng, latitude = lat),
                    measuredAt = Clock.System.now(),
                    horizontalAccuracy = maxOf(accuracy, COARSE_METERS).meters,
                )
                trySend(LocationEvent.Update(measurement, TimeSource.Monotonic.markNow()))
            },
            onError = { refused ->
                trySend(LocationEvent.Unavailable(if (refused) LocationUnavailableReason.PermissionDenied else LocationUnavailableReason.TemporarilyUnavailable))
            },
        )
        awaitClose { stopWatch(watch) }
    }
}

/** Calls [onAnswer] with false only when the person or the browser refused. The position itself is dropped here. */
private fun askForLocation(onAnswer: (Boolean) -> Unit): Unit = js(
    """{
    if (!navigator.geolocation) { onAnswer(false); return; }
    navigator.geolocation.getCurrentPosition(
        () => onAnswer(true),
        error => onAnswer(error.code !== error.PERMISSION_DENIED),
        { enableHighAccuracy: false, maximumAge: 600000, timeout: 1000 },
    );
    }""",
)

private fun watchCoarse(onPosition: (Double, Double, Double) -> Unit, onError: (Boolean) -> Unit): Int = js(
    """navigator.geolocation.watchPosition(
        ({ coords }) => onPosition(Math.round(coords.latitude * 100) / 100, Math.round(coords.longitude * 100) / 100, coords.accuracy),
        error => onError(error.code === error.PERMISSION_DENIED),
        { enableHighAccuracy: false, maximumAge: 600000 },
    )""",
)

private fun stopWatch(id: Int): Unit = js("navigator.geolocation.clearWatch(id)")
