package space.opensensor.settings

import kotlin.test.Test
import kotlin.test.assertEquals

class BrowserDetailsTest {
    private fun details(userAgent: String, touchPoints: Int = 0) = browserDetails(userAgent, touchPoints).let { "${it.model} on ${it.system}" }

    @Test
    fun theDraftNamesTheBrowserAndTheSystem() {
        val chrome = "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0"
        assertEquals("Chrome 143 on macOS", details("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) $chrome Safari/537.36"))
        assertEquals("Edge 142 on Windows", details("Mozilla/5.0 (Windows NT 10.0; Win64; x64) $chrome Safari/537.36 Edg/142.0.0.0"))
        assertEquals("Chrome 143 on Android", details("Mozilla/5.0 (Linux; Android 10; K) $chrome Mobile Safari/537.36"))
        assertEquals("Firefox 146 on Linux", details("Mozilla/5.0 (X11; Linux x86_64; rv:146.0) Gecko/20100101 Firefox/146.0"))
        assertEquals("Safari 26 on iOS", details("Mozilla/5.0 (iPhone; CPU iPhone OS 18_6 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Mobile/15E148 Safari/604.1"))
        assertEquals("unknown on unknown", details("curl"))
    }

    @Test
    fun anIpadThatAsksForDesktopSitesIsNoMac() {
        val desktop = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15"
        assertEquals("Safari 26 on iPadOS", details(desktop, touchPoints = 5))
        assertEquals("Safari 26 on macOS", details(desktop, touchPoints = 0))
        assertEquals("Chrome 143 on Windows", details("Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/143.0.0.0", touchPoints = 10))
        assertEquals("Safari 26 on iPadOS", details("Mozilla/5.0 (iPad; CPU OS 18_6 like Mac OS X) Version/26.0 Mobile/15E148 Safari/604.1", touchPoints = 5))
    }

    @Test
    fun theDraftSaysBrowserInsteadOfPhone() = assertEquals(
        "mailto:help@example.org?subject=opensensor.space%20feedback&body=%0D%0A%0D%0AApp%201.2%0D%0ASystem%20macOS%0D%0ABrowser%20Chrome%20143",
        feedbackMailto("help@example.org", "1.2", PhoneDetails("macOS", "Chrome 143", "Browser")),
    )
}
