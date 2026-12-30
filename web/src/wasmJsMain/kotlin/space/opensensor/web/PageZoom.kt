@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.web

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect

/**
 * Lets two fingers enlarge the page, as on any website, while [allowed]. On the map they zoom the map
 * instead, so it is not allowed there. A page that is already enlarged always lets go again.
 */
@Composable
internal fun PageZoom(allowed: Boolean) = DisposableEffect(allowed) {
    val apply: (JsAny) -> Unit = { setTouchAction(if (allowed || pageScale() > 1.01) "pinch-zoom" else "none") }
    apply(noEvent())
    listenToZoom(apply)
    onDispose { stopListeningToZoom(apply) }
}

private fun noEvent(): JsAny = js("({})")

private fun pageScale(): Double = js("window.visualViewport ? window.visualViewport.scale : 1")

/** The element of `index.html` the app draws in. The browser intersects this with what Compose asks for on its canvas. */
private fun setTouchAction(value: String): Unit = js("{ const app = document.getElementById('app'); if (app) app.style.touchAction = value; }")

private fun listenToZoom(listener: (JsAny) -> Unit): Unit = js("{ window.visualViewport?.addEventListener('resize', listener); }")

private fun stopListeningToZoom(listener: (JsAny) -> Unit): Unit = js("{ window.visualViewport?.removeEventListener('resize', listener); }")

/** Loads the page again, with the files the browser does not have. */
internal fun reloadPage(): Unit = js("location.reload()")
