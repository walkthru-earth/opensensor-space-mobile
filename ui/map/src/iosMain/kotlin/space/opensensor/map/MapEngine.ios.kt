package space.opensensor.map

import org.maplibre.compose.map.RenderOptions

/** Metal, the one renderer on iOS. */
internal actual val mapRenderOptions: RenderOptions = RenderOptions.Standard

/** The Metal layer is clear until its first frame, so what is behind the map shows. */
internal actual val mapOpensBlack = false
