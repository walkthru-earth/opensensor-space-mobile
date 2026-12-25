@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.designsystem

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/** The browser's `prefers-reduced-motion`, which follows the setting of the system while the page is open. */
@Composable
actual fun rememberSystemReduceMotion(): Boolean {
    val query = remember { matchMedia("(prefers-reduced-motion: reduce)") }
    var reduceMotion by remember(query) { mutableStateOf(query.matches) }
    DisposableEffect(query) {
        val listener: (JsAny) -> Unit = { reduceMotion = query.matches }
        query.addEventListener("change", listener)
        reduceMotion = query.matches
        onDispose { query.removeEventListener("change", listener) }
    }
    return reduceMotion
}

private external interface MediaQueryList : JsAny {
    val matches: Boolean

    fun addEventListener(type: String, listener: (JsAny) -> Unit)

    fun removeEventListener(type: String, listener: (JsAny) -> Unit)
}

private external fun matchMedia(query: String): MediaQueryList
