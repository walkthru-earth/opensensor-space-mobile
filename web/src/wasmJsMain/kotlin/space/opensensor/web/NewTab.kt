@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.web

import androidx.compose.ui.platform.UriHandler

/**
 * Opens a link in a tab of its own that cannot reach this page. Compose's own handler hands the page over as
 * `window.opener`, so the other site could send it elsewhere.
 */
internal object NewTab : UriHandler {
    override fun openUri(uri: String) = openTab(uri)
}

private fun openTab(uri: String): Unit = js("{ window.open(uri, '_blank', 'noopener'); }")
