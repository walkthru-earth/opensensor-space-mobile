@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.web

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import org.jetbrains.compose.resources.stringResource
import space.opensensor.shell.TabNavigator
import space.opensensor.shell.TopTab
import space.opensensor.strings.resources.Res
import space.opensensor.strings.resources.nav_settings
import space.opensensor.strings.resources.tab_discover
import space.opensensor.web.resources.web_my_files
import space.opensensor.web.resources.Res as WebRes

/**
 * The address of each tab, after the `#`. A path would need a server that answers it with the page, and
 * the app's files are addressed from the page's own folder.
 */
internal object WebRoute {
    private const val DISCOVER = "#discover"
    private const val FILES = "#files"
    private const val SETTINGS = "#settings"

    /** An empty or unknown address is Discover. */
    fun tabOf(hash: String): TopTab = when (hash) {
        FILES -> TopTab.MY_DEVICES
        SETTINGS -> TopTab.SETTINGS
        else -> TopTab.DISCOVER
    }

    fun hashOf(tab: TopTab): String = when (tab) {
        TopTab.DISCOVER -> DISCOVER
        TopTab.MY_DEVICES -> FILES
        TopTab.SETTINGS -> SETTINGS
    }
}

/** Keeps the page's address, its title and the browser's Back and Forward in step with the tab of [nav]. */
@Composable
internal fun BrowserHistory(nav: TabNavigator) {
    val tab = nav.tab
    val name = when (tab) {
        TopTab.DISCOVER -> stringResource(Res.string.tab_discover)
        TopTab.MY_DEVICES -> stringResource(WebRes.string.web_my_files)
        TopTab.SETTINGS -> stringResource(Res.string.nav_settings)
    }
    LaunchedEffect(tab) { if (WebRoute.tabOf(pageHash()) != tab) pushHash(WebRoute.hashOf(tab)) }
    LaunchedEffect(name) { if (name.isNotEmpty()) titlePage("$name, opensensor.space") }
    DisposableEffect(nav) {
        val listener: (JsAny) -> Unit = {
            val target = WebRoute.tabOf(pageHash())
            // Selecting the open tab would take it back to its start.
            if (target != nav.tab) nav.select(target)
        }
        addPageListener("popstate", listener)
        onDispose { removePageListener("popstate", listener) }
    }
}

internal fun pageHash(): String = js("location.hash")

private fun pushHash(hash: String): Unit = js("history.pushState(null, '', hash)")

private fun titlePage(title: String): Unit = js("{ document.title = title; }")

@JsName("addEventListener")
private external fun addPageListener(type: String, listener: (JsAny) -> Unit)

@JsName("removeEventListener")
private external fun removePageListener(type: String, listener: (JsAny) -> Unit)
