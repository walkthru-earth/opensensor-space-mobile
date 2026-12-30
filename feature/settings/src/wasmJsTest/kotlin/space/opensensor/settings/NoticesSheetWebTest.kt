@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import space.opensensor.uitest.awaitUntil
import space.opensensor.uitest.inLanguage
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The first tap on the notices with the real file reader of Compose. The headings arrive while the first file is on its
 * way, so that request is cancelled and the read starts again with them.
 */
@OptIn(ExperimentalTestApi::class)
class NoticesSheetWebTest {
    @Test
    fun theFirstTapShowsTheNotices() = renderTests {
        slowNotices()
        try {
            // Another test opens the notices in English, which leaves those headings in memory.
            inLanguage("ar") {
                render {
                    var failed = 0
                    setContent {
                        MaterialTheme { NoticesSheet({ "{}" }, onFailed = { failed++ }, onDismiss = {}) }
                    }
                    awaitUntil { failed > 0 || onAllNodesWithText("NOTICE").fetchSemanticsNodes().isNotEmpty() }
                    assertTrue(cancelledNotices() > 0, "no request was cancelled, so this test shows nothing")
                    assertEquals(0, failed)
                }
            }
        } finally {
            usualFetch()
        }
    }
}

/** The first notice comes from the server after 500 ms, never from the cache, and a string after 50 ms. */
private fun slowNotices(): Unit = js(
    """{
    const later = (ms, next) => new Promise((resolve) => setTimeout(resolve, ms)).then(next);
    const usual = { fetch: window.fetch, match: Cache.prototype.match, cancelled: 0 };
    window.usual = usual;
    window.fetch = (url, options) => {
        if (!String(url).endsWith('files/notices/NOTICE.txt')) return usual.fetch.call(window, url, options);
        options.signal.addEventListener('abort', () => { usual.cancelled++; });
        return later(500, () => usual.fetch.call(window, url, options));
    };
    Cache.prototype.match = function (path, options) {
        const match = () => usual.match.call(this, path, options);
        if (String(path).endsWith('files/notices/NOTICE.txt')) return Promise.resolve(undefined);
        return String(path).endsWith('.cvr') ? later(50, match) : match();
    };
    }""",
)

private fun cancelledNotices(): Int = js("window.usual.cancelled")

private fun usualFetch(): Unit = js("{ window.fetch = window.usual.fetch; Cache.prototype.match = window.usual.match; delete window.usual; }")
