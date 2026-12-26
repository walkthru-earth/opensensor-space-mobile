@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.web

import kotlinx.coroutines.await
import kotlinx.coroutines.test.runTest
import space.opensensor.webtest.webFixtureBytes
import kotlin.js.Promise
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val FILES = "https://host.test/app/builds/1.2.3-abc/"
private const val WORDS = "${FILES}composeResources/x/values/strings.commonMain.cvr"

/** `start.js` on a stand-in page. The test answers its downloads and moves its clock. */
class StartPageTest {
    private fun start(language: String = "en-GB", runs: Boolean = true): StartPage = startPage(webFixtureBytes("start.js").decodeToString(), "${FILES}start.js", language, runs)

    @Test
    fun theAppComesFromTheFolderOfItsBuild() {
        val page = start()
        assertEquals("${FILES}opensensor.js", page.script())
        assertEquals(FILES, page.files())
        assertEquals("Loading", page.text())
        assertFalse(page.offersReload())
    }

    @Test
    fun aLongDownloadSaysSoAndOffersToTryAgain() {
        for ((language, words) in mapOf("en" to "Still loading. A slow connection can take a few minutes.", "ar-EG" to "ما زال التحميل جاريًا. قد يستغرق بضع دقائق مع اتصال بطيء.")) {
            val page = start(language)
            page.passTime()
            assertEquals(words, page.text())
            assertTrue(page.offersReload())
            page.ready()
            assertTrue(page.hidden(), "it still opens when the files arrive after all")
        }
    }

    @Test
    fun aDownloadThatFailsLateIsStillSaid() {
        val page = start()
        page.passTime()
        page.scriptFails()
        assertEquals("opensensor.space did not load. Check your connection and try again.", page.text())
        assertTrue(page.offersReload())
    }

    @Test
    fun anOldBrowserIsNotSlow() {
        val page = start(runs = false)
        val said = page.text()
        assertTrue("Update it" in said, said)
        page.passTime()
        assertEquals(said, page.text())
        assertFalse(page.offersReload())
    }

    @Test
    fun thePageWaitsForItsWords() = runTest {
        val page = start()
        page.fetch(WORDS)
        page.ready()
        page.settled().await<JsAny?>()
        assertFalse(page.hidden())
        page.answer(200)
        page.settled().await<JsAny?>()
        assertTrue(page.hidden())
        assertTrue(page.fetchIsItsOwn(), "the page watches no request of the app after its start")
    }

    @Test
    fun missingWordsAreAFailureAndNeverAScreenWithoutText() = runTest {
        for (status in listOf(404, 0)) {
            for (path in listOf(WORDS, "${FILES}composeResources/x/font/cairo.ttf")) {
                val page = start()
                page.fetch(path)
                page.answer(status)
                page.settled().await<JsAny?>()
                page.ready()
                assertFalse(page.hidden(), "$status $path")
                assertEquals("opensensor.space did not load. Check your connection and try again.", page.text())
                assertTrue(page.offersReload())
            }
        }
    }

    @Test
    fun aMissingPictureOrReadingDoesNotStopThePage() = runTest {
        for (path in listOf("${FILES}composeResources/x/drawable/peacock.webp", "https://data.source.coop/x.cvr")) {
            val page = start()
            page.fetch(path)
            page.answer(404)
            page.settled().await<JsAny?>()
            page.ready()
            assertTrue(page.hidden(), path)
        }
    }
}

private external interface StartPage : JsAny {
    fun script(): String
    fun files(): String
    fun text(): String
    fun offersReload(): Boolean
    fun hidden(): Boolean
    fun passTime()
    fun ready()
    fun scriptFails()
    fun fetch(url: String)
    fun answer(status: Int)
    fun settled(): Promise<JsAny?>
    fun fetchIsItsOwn(): Boolean
}

/** Runs [code] with a document, window and clock of its own. A status of 0 is a connection that broke. */
private fun startPage(code: String, address: String, language: String, runs: Boolean): StartPage = js(
    """{
    const element = () => ({ hidden: false, textContent: '', className: '', addEventListener() {}, getContext: () => ({}) });
    const parts = { 'start': element(), 'start-text': element(), 'start-reload': element() };
    const scripts = [], timers = [], answers = [];
    const send = () => new Promise((resolve, reject) => answers.push((status) => status ? resolve(new Response('x', { status })) : reject(new TypeError('no connection'))));
    const document = {
        currentScript: { src: address },
        documentElement: {},
        head: { appendChild: (it) => scripts.push(it) },
        getElementById: (id) => parts[id],
        createElement: element,
    };
    const window = { addEventListener() {}, fetch: send };
    new Function('document', 'window', 'navigator', 'location', 'setTimeout', 'WebAssembly', code)(
        document, window, { languages: [language] }, {}, (run) => timers.push(run), { validate: () => runs });
    return {
        script: () => scripts[0].src,
        files: () => window.openSensorFiles,
        text: () => parts['start-text'].textContent,
        offersReload: () => !parts['start-reload'].hidden,
        hidden: () => parts['start'].hidden,
        passTime: () => timers.forEach((run) => run()),
        ready: () => window.openSensorReady(),
        scriptFails: () => scripts[0].onerror(),
        fetch: (url) => { window.fetch(url, {}).catch(() => {}); },
        answer: (status) => answers.shift()(status),
        settled: () => new Promise((resolve) => setTimeout(() => resolve(null), 20)),
        fetchIsItsOwn: () => window.fetch === send,
    };
    }""",
)
