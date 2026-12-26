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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import org.maplibre.compose.map.MapEvent
import org.maplibre.compose.map.MapState
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.StyleLoadState

internal const val FIRST_FRAME_COVER = "map-first-frame-cover"

/**
 * Hides the black hole of a map with no frame yet ([mapOpensBlack]). The library's `loadColor` ends when
 * the style is read, a tenth of a second before the engine's first frame. A map whose style failed has no
 * cover, so a failure is never hidden.
 */
@Composable
internal fun FirstFrameCover(map: MapState) {
    if (!mapOpensBlack || map.style.loadState is StyleLoadState.Failed) return
    val style = (map.style.baseStyle as? BaseStyle.Json)?.json
    val ground = remember(style) { style?.let(MapStyles::ground) } ?: MaterialTheme.colorScheme.surface
    val shown = remember(map) { shown(map.events, { it is MapEvent.FrameRendered }, { it is MapEvent.Idle }) }
    FirstFrameCover(map, shown, ground)
}

/**
 * Emits once the first frame is on its way to the screen. The engine reports a frame just before it hands it
 * over, so this waits for what comes after it, the next [frame], or [idle] when there is nothing more to draw.
 */
internal fun <T> shown(events: Flow<T>, frame: (T) -> Boolean, idle: (T) -> Boolean): Flow<T> =
    events.dropWhile { !frame(it) }.drop(1).filter { frame(it) || idle(it) }

/** [ground] over the whole of [map] until [shown] emits. It takes no touches. */
@Composable
internal fun FirstFrameCover(map: Any, shown: Flow<Any>, ground: Color) {
    var covered by remember(map) { mutableStateOf(true) }
    LaunchedEffect(map) {
        shown.first()
        covered = false
    }
    if (covered) Box(Modifier.fillMaxSize().background(ground).testTag(FIRST_FRAME_COVER))
}
