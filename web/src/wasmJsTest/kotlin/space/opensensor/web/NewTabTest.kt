@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.web

import kotlin.test.Test
import kotlin.test.assertEquals

class NewTabTest {
    @Test
    fun aLinkGetsATabThatCannotReachThePage() {
        recordTabs()
        NewTab.openUri("https://host.test/")
        assertEquals("https://host.test/ _blank noopener", openedTabs())
    }
}

/** Takes the place of `window.open` until [openedTabs] is read. */
private fun recordTabs(): Unit = js("{ const open = window.open; window.openedTabs = ''; window.open = (...a) => { window.openedTabs += a.join(' '); window.open = open; return null; }; }")

private fun openedTabs(): String = js("window.openedTabs")
