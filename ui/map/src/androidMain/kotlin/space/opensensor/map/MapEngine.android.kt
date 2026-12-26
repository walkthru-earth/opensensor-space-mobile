package space.opensensor.map

import kotlinx.io.files.Path
import org.maplibre.compose.ExperimentalMaplibreComposeApi
import org.maplibre.compose.map.MapRuntime
import org.maplibre.compose.map.MapRuntimeOptions
import org.maplibre.compose.map.RenderBackend
import org.maplibre.compose.map.RenderOptions
import org.maplibre.compose.offline.offlineStorage

/** OpenGL ES on every phone. The engine's own choice is Vulkan, and it does not fall back when a driver fails. */
internal actual val mapRenderOptions: RenderOptions = RenderOptions { renderBackend = RenderBackend.OpenGl }

/** The map draws behind a hole cut in the window, which is black while the hole is empty. */
internal actual val mapOpensBlack = true

@OptIn(ExperimentalMaplibreComposeApi::class)
internal actual fun MapRuntimeOptions.Builder.keepTiles(file: Path, maxBytes: Long) {
    cacheFile = file
    maximumCacheSizeBytes = maxBytes
}

internal actual suspend fun MapRuntime.dropTiles() = offlineStorage.clearAmbientCache()
