package space.opensensor.map

import kotlinx.io.files.Path
import org.maplibre.compose.ExperimentalMaplibreComposeApi
import org.maplibre.compose.map.MapRuntime
import org.maplibre.compose.map.MapRuntimeOptions
import org.maplibre.compose.map.RenderOptions
import org.maplibre.compose.offline.offlineStorage

/** Metal, the one renderer on iOS. */
internal actual val mapRenderOptions: RenderOptions = RenderOptions.Standard

/** The Metal layer is clear until its first frame, so what is behind the map shows. */
internal actual val mapOpensBlack = false

@OptIn(ExperimentalMaplibreComposeApi::class)
internal actual fun MapRuntimeOptions.Builder.keepTiles(file: Path, maxBytes: Long) {
    cacheFile = file
    maximumCacheSizeBytes = maxBytes
}

internal actual suspend fun MapRuntime.dropTiles() = offlineStorage.clearAmbientCache()
