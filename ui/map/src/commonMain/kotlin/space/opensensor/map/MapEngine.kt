package space.opensensor.map

import kotlinx.io.files.Path
import org.maplibre.compose.map.MapRuntime
import org.maplibre.compose.map.MapRuntimeOptions
import org.maplibre.compose.map.RenderOptions

/** How the map draws on this platform. */
internal expect val mapRenderOptions: RenderOptions

/** Whether a map shows black until its first frame, so [FirstFrameCover] hides it. */
internal expect val mapOpensBlack: Boolean

/** Keeps downloaded tiles in [file], at most [maxBytes] of them, for [MapCache]. */
internal expect fun MapRuntimeOptions.Builder.keepTiles(file: Path, maxBytes: Long)

/** Drops the tiles kept by [keepTiles]. Offline packs stay. Throws when the store could not open. */
internal expect suspend fun MapRuntime.dropTiles()
