package space.opensensor.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull
import org.maplibre.compose.map.DefaultMapRuntime
import org.maplibre.compose.map.MapState
import kotlin.time.Duration.Companion.seconds

/**
 * True once the map engine could not open, for example when a browser did not get its file. Compose reads
 * it as state. The engine opens once in the life of the app or the page, so it stays true, and a map must
 * not be made after that.
 */
val mapEngineFailed: Boolean get() = DefaultMapRuntime.instance.isClosed

/** How long a map may take to open before [rememberSlowToOpen] says so. */
internal val SlowToOpen = 20.seconds

/** True while [map] has taken longer than [SlowToOpen] to open. */
@Composable
fun rememberSlowToOpen(map: MapState): Boolean {
    val slow by remember(map) { slowTo { snapshotFlow { map.viewport != null }.first { it } } }.collectAsState(false)
    return slow
}

/** Emits true when [open] takes longer than [SlowToOpen], and false when it is done after all. */
internal fun slowTo(open: suspend () -> Unit): Flow<Boolean> = flow {
    if (withTimeoutOrNull(SlowToOpen) { open() } != null) return@flow
    emit(true)
    open()
    emit(false)
}
