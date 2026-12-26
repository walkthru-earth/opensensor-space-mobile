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
private const val DISCOVER = "${FILES}composeResources/space.opensensor.discover.resources/"
private const val SETTINGS = "${FILES}composeResources/space.opensensor.settings.resources/"
private const val BROKEN = -1
private const val FAILED = "opensensor.space did not load. Check your connection and try again."

/** `start.js` on a stand-in page. The test answers its downloads and moves its clock. */
class StartPageTest {
    private fun start(language: String = "en-GB", runs: Boolean = true, theme: String? = null): StartPage =
        startPage(webFixtureBytes("start.js").decodeToString(), "${FILES}start.js", language, runs, theme)

    @Test
    fun theAppComesFromTheFolderOfItsBuild() {
        val page = start()
        assertEquals("${FILES}opensensor.js", page.script())
        assertEquals(FILES, page.files())
        assertEquals("Loading", page.text())
        assertFalse(page.offersReload())
    }

    /** `null` is a browser that refuses storage. */
    @Test
    fun thePageStartsInTheThemeOfTheLastVisit() {
        for ((kept, theme) in listOf("dark" to "dark", "light" to "light", "" to "system", "other" to "system", null to "system")) {
            assertEquals(theme, start(theme = kept).theme(), "$kept")
        }
    }

    /** All words and fonts arrive. */
    private suspend fun StartPage.arrive() {
        answer("composeResources/", 200)
        settled().await<JsAny?>()
    }

    @Test
    fun aLongDownloadSaysSoAndOffersToTryAgain() = runTest {
        for ((language, words) in mapOf("en" to "Still loading. A slow connection can take a few minutes.", "ar-EG" to "ما زال التحميل جاريًا. قد يستغرق بضع دقائق مع اتصال بطيء.")) {
            val page = start(language)
            page.passTime()
            assertEquals(words, page.text())
            assertTrue(page.offersReload())
            page.ready()
            page.arrive()
            assertTrue(page.hidden(), "it still opens when the files arrive after all")
        }
    }

    @Test
    fun aDownloadThatFailsLateIsStillSaid() {
        val page = start()
        page.passTime()
        page.scriptFails()
        assertEquals(FAILED, page.text())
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
    fun thePageWaitsForTheWordsOfEveryScreen() = runTest {
        val page = start()
        page.ready()
        page.answer(DISCOVER, 200)
        page.answer("/font/", 200)
        page.settled().await<JsAny?>()
        assertFalse(page.hidden(), "Settings has no words yet")
        page.arrive()
        assertTrue(page.hidden())
    }

    @Test
    fun aScreenOpenedLaterHasItsWordsWithoutTheServer() = runTest {
        val page = start()
        page.arrive()
        page.ready()
        val asked = page.asked()
        for (folder in listOf("values", "values-ar")) {
            for (file in listOf("strings.commonMain.cvr", "strings.wasmJsMain.cvr")) assertEquals("200 x", page.read("$SETTINGS$folder/$file").await<JsString>().toString())
        }
        assertEquals(asked, page.asked(), "answered from memory")
    }

    @Test
    fun missingWordsAreAFailureAndNeverAScreenWithoutText() = runTest {
        for (status in listOf(404, 0)) {
            for (file in listOf("${DISCOVER}values/", "${SETTINGS}values-ar/strings.wasmJsMain.cvr")) {
                val page = start()
                page.answer(file, status)
                page.ready()
                page.arrive()
                assertFalse(page.hidden(), "$status $file")
                assertEquals(FAILED, page.text())
                assertTrue(page.offersReload())
            }
        }
    }

    @Test
    fun oneMissingFontStopsOnlyThePageThatHasNoOtherForItsLetters() = runTest {
        // Which fonts are missing, and whether the page opens in English and in Arabic.
        val cases = listOf(listOf("quicksand") to (true to true), listOf("cairo") to (true to false), listOf("quicksand", "cairo") to (false to false))
        for ((missing, opens) in cases) {
            for ((language, open) in listOf("en" to opens.first, "ar" to opens.second)) {
                val page = start(language)
                missing.forEach { page.answer("/$it.ttf", 404) }
                page.ready()
                page.arrive()
                assertEquals(open, page.hidden(), "$language without $missing")
                assertEquals(!open, page.offersReload(), "$language without $missing")
            }
        }
    }

    @Test
    fun aFileThatASheetNeedsAndDoesNotGetIsSaid() = runTest {
        for ((language, words) in mapOf("en" to "Some files did not load. Reload", "ar" to "لم يتم تحميل بعض الملفات. أعد التحميل")) {
            val page = start(language)
            page.arrive()
            page.ready()
            assertEquals("", page.lost())
            for ((status, answer) in listOf(404 to "404 x", 0 to "lost", BROKEN to "lost")) {
                val policy = page.read("${SETTINGS}files/privacy/privacy-policy-web.md")
                page.answer("privacy-policy-web", status)
                assertEquals(answer, policy.await<JsString>().toString())
                page.settled().await<JsAny?>()
                assertEquals(words, page.lost())
            }
            val again = page.read("${SETTINGS}files/privacy/privacy-policy-web.md")
            page.answer("privacy-policy-web", 200)
            again.await<JsString>()
            page.settled().await<JsAny?>()
            assertEquals("", page.lost(), "it goes away once the file arrives")
        }
    }

    @Test
    fun aFileLostDuringTheStartIsSaidOnceTheAppIsThere() = runTest {
        val page = start()
        val style = page.read("${FILES}composeResources/space.opensensor.map.resources/files/basemap/light.json")
        page.answer("light.json", 404)
        style.await<JsString>()
        page.settled().await<JsAny?>()
        assertEquals("", page.lost(), "the start page is still there")
        page.ready()
        page.arrive()
        assertTrue(page.hidden())
        assertEquals("Some files did not load. Reload", page.lost())
    }

    @Test
    fun theLineStaysWhileAFileIsMissingAndCanBeClosed() = runTest {
        val page = start()
        page.arrive()
        page.ready()
        for ((file, status) in listOf("basemap/dark.json" to 0, "places/countries.parquet" to 200)) {
            val read = page.read("${FILES}composeResources/space.opensensor.map.resources/files/$file")
            page.answer(file, status)
            read.await<JsString>()
            page.settled().await<JsAny?>()
        }
        assertEquals("Some files did not load. Reload", page.lost(), "another file arrived, not this one")
        page.close()
        assertEquals("", page.lost())
    }

    @Test
    fun aMissingPictureOrReadingIsNotSaid() = runTest {
        for (path in listOf("${DISCOVER}drawable/peacock.webp", "https://data.source.coop/files/x")) {
            val page = start()
            page.arrive()
            page.ready()
            val read = page.read(path)
            page.answer(path, 404)
            read.await<JsString>()
            page.settled().await<JsAny?>()
            assertTrue(page.hidden(), path)
            assertEquals("", page.lost(), path)
        }
    }
}

private external interface StartPage : JsAny {
    fun script(): String
    fun files(): String
    fun theme(): String
    fun text(): String
    fun lost(): String
    fun close()
    fun offersReload(): Boolean
    fun hidden(): Boolean
    fun passTime()
    fun ready()
    fun scriptFails()

    /** Asks for [url] as the app does. The answer is its status and text, or `lost`. */
    fun read(url: String): Promise<JsString>

    /** Answers every open request whose address holds [part]. A status of 0 is no connection, [BROKEN] one that broke halfway. */
    fun answer(part: String, status: Int)
    fun asked(): Int
    fun settled(): Promise<JsAny?>
}

/** Runs [code] with a document, window and clock of its own. */
private fun startPage(code: String, address: String, language: String, runs: Boolean, theme: String?): StartPage = js(
    """{
    const element = () => ({ hidden: false, textContent: '', className: '', addEventListener(_, run) { this.click = run; }, getContext: () => ({}) });
    const parts = {};
    for (const id of ['start', 'start-text', 'start-reload', 'lost', 'lost-text', 'lost-reload', 'lost-close']) parts[id] = element();
    parts['lost'].hidden = true;
    const scripts = [], timers = [];
    let open = [], asked = 0;
    const send = (url) => new Promise((resolve, reject) => {
        asked++;
        open.push({ url, answer: (status) => status === -1 ? resolve(new Response(new ReadableStream({ start: (it) => it.error(new TypeError('broken')) })))
            : status ? resolve(new Response('x', { status })) : reject(new TypeError('no connection')) });
    });
    const document = {
        currentScript: { src: address },
        documentElement: { dataset: {} },
        head: { appendChild: (it) => scripts.push(it) },
        getElementById: (id) => parts[id],
        createElement: element,
    };
    const window = { addEventListener() {}, fetch: send };
    const localStorage = { getItem: (key) => { if (theme === null) throw new Error('refused'); return key === 'opensensor.theme' && theme ? theme : null; } };
    new Function('document', 'window', 'navigator', 'location', 'setTimeout', 'WebAssembly', 'localStorage', code)(
        document, window, { languages: [language] }, {}, (run) => timers.push(run), { validate: () => runs }, localStorage);
    return {
        script: () => scripts[0].src,
        files: () => window.openSensorFiles,
        theme: () => document.documentElement.dataset.theme ?? 'system',
        text: () => parts['start-text'].textContent,
        lost: () => parts['lost'].hidden ? '' : parts['lost-text'].textContent + ' ' + parts['lost-reload'].textContent,
        close: () => parts['lost-close'].click(),
        offersReload: () => !parts['start-reload'].hidden,
        hidden: () => parts['start'].hidden,
        passTime: () => timers.forEach((run) => run()),
        ready: () => window.openSensorReady(),
        scriptFails: () => scripts[0].onerror(),
        read: (url) => window.fetch(url, {}).then(async (it) => it.status + ' ' + await it.text(), () => 'lost'),
        answer: (part, status) => {
            const now = open.filter((it) => it.url.includes(part));
            open = open.filter((it) => !it.url.includes(part));
            now.forEach((it) => it.answer(status));
        },
        asked: () => asked,
        settled: () => new Promise((resolve) => setTimeout(() => resolve(null), 20)),
    };
    }""",
)
