package space.opensensor.map

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import org.maplibre.compose.map.MapEvent
import org.maplibre.compose.map.MapState
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.StyleLoadState

internal const val FIRST_FRAME_COVER = "map-first-frame-cover"
private const val IDLE_FRAMES = 2

/**
 * Hides the black hole of a map with no frame yet ([mapOpensBlack]). The library's `loadColor` ends when
 * the style is read, a tenth of a second before the engine's first frame. A map whose style failed has no
 * cover, so a failure is never hidden.
 */
@Composable
internal fun FirstFrameCover(map: MapState) {
    if (!mapOpensBlack) return
    val style = (map.style.baseStyle as? BaseStyle.Json)?.json
    val ground = remember(style) { style?.let(MapStyles::ground) } ?: MaterialTheme.colorScheme.surface
    val shown = remember(map) { shown(map.events, { it is MapEvent.FrameRendered }, { it is MapEvent.Idle }) }
    FirstFrameCover(map, shown, ground, failed = map.style.loadState is StyleLoadState.Failed)
}

/**
 * Emits when the first frame should be on the screen. No event says so, the engine reports a frame before it
 * hands it over. This waits for the next [frame], or for [idle] when there is nothing more to draw. The engine
 * sends [idle] together with the frame itself, so [IDLE_FRAMES] drawn frames of the app follow it.
 */
internal fun <T> shown(events: Flow<T>, frame: (T) -> Boolean, idle: (T) -> Boolean): Flow<T> =
    events.dropWhile { !frame(it) }.drop(1).filter { frame(it) || idle(it) }
        .onEach { if (idle(it)) repeat(IDLE_FRAMES) { withFrameNanos {} } }

/** [ground] over the whole of [map] until [shown] emits, and not while its style has [failed]. It takes no touches. */
@Composable
internal fun FirstFrameCover(map: Any, shown: Flow<Any>, ground: Color, failed: Boolean) {
    var covered by remember(map) { mutableStateOf(true) }
    LaunchedEffect(map) {
        shown.first()
        covered = false
    }
    if (covered && !failed) Box(Modifier.fillMaxSize().background(ground).testTag(FIRST_FRAME_COVER))
}
