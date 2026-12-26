@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.web

import space.opensensor.webtest.webFixtureBytes
import kotlin.test.Test
import kotlin.test.assertEquals

/** `start.css` in a page of its own. One of the two themes is never the system's, so each has to come from the choice. */
class PageStyleTest {
    @Test
    fun theLineAboutLostFilesHasTheChosenTheme() {
        val css = webFixtureBytes("start.css").decodeToString()
        assertEquals("rgb(19, 31, 42) rgb(238, 248, 255)", coloursOfLine(css, "dark"))
        assertEquals("rgb(244, 250, 255) rgb(16, 47, 72)", coloursOfLine(css, "light"))
    }
}

private fun coloursOfLine(css: String, theme: String): String = js(
    """{
    const frame = document.body.appendChild(document.createElement('iframe'));
    const page = frame.contentDocument;
    page.documentElement.dataset.theme = theme;
    page.head.appendChild(page.createElement('style')).textContent = css;
    const line = page.body.appendChild(page.createElement('div'));
    line.id = 'lost';
    const style = frame.contentWindow.getComputedStyle(line);
    const colours = style.backgroundColor + ' ' + style.color;
    frame.remove();
    return colours;
    }""",
)
