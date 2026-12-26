package space.opensensor.map

import org.maplibre.compose.map.RenderOptions

/** How the map draws on this platform. */
internal expect val mapRenderOptions: RenderOptions

/** Whether a map shows black until its first frame, so [FirstFrameCover] hides it. */
internal expect val mapOpensBlack: Boolean
