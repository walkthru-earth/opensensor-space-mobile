@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.web

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import kotlin.test.Test
import kotlin.test.assertEquals

/** Two fingers enlarge the page everywhere but on the map. */
@OptIn(ExperimentalTestApi::class)
class PageZoomTest {
    @Test
    fun theMapKeepsItsGesturesAndTheOtherScreensCanBeEnlarged() = renderTests {
        addApp()
        var allowed by mutableStateOf(false)
        render {
            setContent { PageZoom(allowed) }
            waitForIdle()
            assertEquals("none", touchAction())
            allowed = true
            waitForIdle()
            assertEquals("pinch-zoom", touchAction())
            allowed = false
            waitForIdle()
            assertEquals("none", touchAction())
        }
        removeApp()
    }
}

private fun addApp(): Unit = js("{ const app = document.createElement('div'); app.id = 'app'; document.body.appendChild(app); }")

private fun removeApp(): Unit = js("document.getElementById('app').remove()")

private fun touchAction(): String = js("document.getElementById('app').style.touchAction")
