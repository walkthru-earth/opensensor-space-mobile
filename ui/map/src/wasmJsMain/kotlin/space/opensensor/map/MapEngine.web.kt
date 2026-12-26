package space.opensensor.map

import org.maplibre.compose.map.RenderOptions

/** WebGL 2, the one renderer in a browser. */
internal actual val mapRenderOptions: RenderOptions = RenderOptions.Standard

/** The canvas is clear until its first frame, so what is behind the map shows. */
internal actual val mapOpensBlack = false
