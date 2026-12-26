package space.opensensor.map

import org.maplibre.compose.map.RenderBackend
import org.maplibre.compose.map.RenderOptions

/** OpenGL ES on every phone. The engine's own choice is Vulkan, and it does not fall back when a driver fails. */
internal actual val mapRenderOptions: RenderOptions = RenderOptions { renderBackend = RenderBackend.OpenGl }

/** The map draws behind a hole cut in the window, which is black while the hole is empty. */
internal actual val mapOpensBlack = true
