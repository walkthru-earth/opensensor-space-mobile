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
private const val BUSY = 503
private const val APP = "${FILES}opensensor.js"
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

    /** Every try of the files whose address holds [part] ends with [status]. */
    private suspend fun StartPage.failAll(part: String, status: Int) {
        for (wait in listOf(1_000, 3_000, 0)) {
            answer(part, status)
            settled().await<JsAny?>()
            passTime(wait)
            settled().await<JsAny?>()
        }
    }

    @Test
    fun aFileOfTheStartIsAskedForThreeTimesWithAGrowingWait() = runTest {
        for (status in listOf(0, BROKEN, BUSY)) {
            for (file in listOf("${SETTINGS}values-ar/strings.wasmJsMain.cvr", "/cairo.ttf")) {
                val page = start("ar")
                for (wait in listOf(1_000, 3_000)) {
                    page.answer(file, status)
                    page.settled().await<JsAny?>()
                    page.passTime(wait - 1)
                    page.settled().await<JsAny?>()
                    assertEquals(0, page.open(file), "$status $file waits $wait ms")
                    page.passTime(1)
                    page.settled().await<JsAny?>()
                    assertEquals(1, page.open(file), "$status $file after $wait ms")
                    assertEquals("جارٍ التحميل", page.text())
                }
                page.ready()
                page.arrive()
                assertTrue(page.hidden(), "$status $file")
            }
        }
    }

    @Test
    fun theSlowMessageDoesNotWaitForTheTries() = runTest {
        val page = start()
        page.answer("/values/", 0)
        page.settled().await<JsAny?>()
        page.passTime(19_999)
        assertEquals("Loading", page.text())
        page.passTime(1)
        assertTrue("Still loading" in page.text(), page.text())
    }

    @Test
    fun theAppIsLoadedAgainWithAnElementOfItsOwn() = runTest {
        for (status in listOf(200, 0, BUSY)) {
            val page = start()
            for ((failures, wait) in listOf(1_000, 3_000).withIndex()) {
                page.scriptFails()
                page.answer(APP, status)
                page.settled().await<JsAny?>()
                page.passTime(wait - 1)
                page.settled().await<JsAny?>()
                assertEquals(failures + 1, page.scripts(), "$status")
                page.passTime(1)
                page.settled().await<JsAny?>()
                assertEquals(failures + 2, page.scripts(), "$status")
                assertEquals(APP, page.script())
                assertEquals("Loading", page.text())
            }
            page.scriptFails()
            assertEquals(FAILED, page.text(), "$status")
            assertEquals(3, page.scripts())
        }
    }

    @Test
    fun anAppThatIsGoneIsNotAskedForAgain() = runTest {
        val page = start()
        page.scriptFails()
        page.answer(APP, 404)
        page.settled().await<JsAny?>()
        assertEquals(FAILED, page.text())
        page.passTime()
        assertEquals(1, page.scripts())
    }

    @Test
    fun aWasmFileThatBreaksOffIsCompiledAgainAndStartedOnce() = runTest {
        for (failures in 0..3) {
            val page = start()
            val opened = page.open()
            val module = page.instantiate("${FILES}map.wasm")
            repeat(failures) { failure ->
                page.answer("map.wasm", if (failure == 0) BROKEN else 0)
                page.settled().await<JsAny?>()
                page.passTime(3_000)
                page.settled().await<JsAny?>()
            }
            page.answer("map.wasm", 200)
            assertEquals(if (failures < 3) "started" else "TypeError", module.await<JsString>().toString(), "$failures")
            assertEquals(if (failures < 3) 1 else 0, page.instances(), "$failures")
            assertEquals(opened, page.open())
        }
    }

    /** A worker without its script says nothing, and the map would stay empty. */
    @Test
    fun theMapEngineStartsOnlyWithTheScriptOfItsWorkers() = runTest {
        for (status in listOf(200, 404, BROKEN)) {
            val page = start()
            page.isMapEngine()
            val engine = page.instantiate("${FILES}map.wasm")
            page.answer("map.wasm", 200)
            page.settled().await<JsAny?>()
            assertEquals(0, page.instances(), "the script is on its way")
            page.failAll("/map-worker.js", status)
            assertEquals(if (status == 200) 1 else 0, page.instances(), "$status")
            assertEquals(status == 200, engine.await<JsString>().toString() == "started", "$status")
            page.ready()
            page.arrive()
            assertTrue(page.hidden(), "the app opens without a map, $status")
        }
    }

    @Test
    fun aWasmFileThatIsGoneIsAskedForOnceAndOneThatDoesNotCompileThreeTimes() = runTest {
        for ((status, error, times) in listOf(Triple(404, "TypeError", 1), Triple(299, "CompileError", 3))) {
            val page = start()
            val asked = page.asked()
            val module = page.instantiate("${FILES}map.wasm")
            page.failAll("map.wasm", status)
            assertEquals(error, module.await<JsString>().toString())
            assertEquals(asked + times, page.asked())
            assertEquals(0, page.instances())
        }
    }

    @Test
    fun aDownloadThatFailsLateIsStillSaid() = runTest {
        val page = start()
        page.passTime()
        page.scriptFails()
        page.answer(APP, 404)
        page.settled().await<JsAny?>()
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
        for (status in listOf(404, 0, BROKEN, BUSY)) {
            for (file in listOf("${DISCOVER}values/", "${SETTINGS}values-ar/strings.wasmJsMain.cvr")) {
                val page = start()
                val asked = page.asked()
                page.failAll(file, status)
                assertEquals(if (status == 404) 0 else 2, page.asked() - asked, "$status $file")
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
    fun theLookOfTheMapAndThePicturesAreTriedAgain() = runTest {
        for (path in listOf("${FILES}composeResources/space.opensensor.map.resources/files/basemap/dark.json", "${DISCOVER}drawable/peacock.webp")) {
            val page = start()
            page.arrive()
            page.ready()
            val read = page.read(path)
            page.answer(path, BROKEN)
            page.settled().await<JsAny?>()
            page.passTime(1_000)
            page.settled().await<JsAny?>()
            page.answer(path, 200)
            assertEquals("200 x", read.await<JsString>().toString(), path)
            assertEquals("", page.lost())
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
        for ((file, status) in listOf("basemap/dark.json" to 404, "places/countries.parquet" to 200)) {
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
    /** The address of the newest script element, and how many there were. */
    fun script(): String
    fun scripts(): Int
    fun files(): String
    fun theme(): String
    fun text(): String
    fun lost(): String
    fun close()
    fun offersReload(): Boolean
    fun hidden(): Boolean

    /** Moves the clock and runs what is due by then. */
    fun passTime(ms: Int = definedExternally)
    fun ready()
    fun scriptFails()

    /** Asks for [url] as the app does. The answer is its status and text, or `lost`. */
    fun read(url: String): Promise<JsString>

    /** Answers every open request whose address holds [part]. A status of 0 is no connection, [BROKEN] one that broke halfway. */
    fun answer(part: String, status: Int)

    /** The open requests whose address holds [part]. */
    fun open(part: String = definedExternally): Int

    /** Starts a .wasm file as the app does, `started` or the name of the error. An answer of 299 is no WebAssembly. */
    fun instantiate(url: String): Promise<JsString>
    fun instances(): Int

    /** From now on a .wasm file is the map engine, which starts workers. */
    fun isMapEngine()
    fun asked(): Int

    /** Until every body is read and what waits for it has run, however long the browser takes. */
    fun settled(): Promise<JsAny?>
}

/** Runs [code] with a document, window and clock of its own. */
private fun startPage(code: String, address: String, language: String, runs: Boolean, theme: String?): StartPage = js(
    """{
    const element = () => ({ hidden: false, textContent: '', className: '', addEventListener(_, run) { this.click = run; }, getContext: () => ({}) });
    const parts = {};
    for (const id of ['start', 'start-text', 'start-reload', 'lost', 'lost-text', 'lost-reload', 'lost-close']) parts[id] = element();
    parts['lost'].hidden = true;
    const scripts = [];
    let timers = [], open = [], asked = 0, clock = 0, instances = 0, mapEngine = false;
    // Counts the bodies that are being read, for the page and for the test.
    let reading = 0;
    const counted = async (read) => {
        reading++;
        try { return await read(); } finally { reading--; }
    };
    class Response extends globalThis.Response {
        arrayBuffer() { return counted(() => super.arrayBuffer()); }
        text() { return counted(() => super.text()); }
    }
    const named = (name) => Object.assign(new Error(name), { name });
    const assembly = {
        validate: () => runs,
        compileStreaming: async (response) => {
            if (!response.ok) throw new TypeError('status');
            await response.arrayBuffer();
            if (response.status === 299) throw named('CompileError');
            return 'module';
        },
        instantiate: async (module) => { instances++; return module; },
        Module: { exports: () => [{ name: mapEngine ? 'mlnWebConfigureTileWorkers' : 'other' }] },
    };
    // A Response made by hand has no address.
    const from = (url, response) => Object.defineProperty(response, 'url', { value: url });
    const send = (url) => new Promise((resolve, reject) => {
        asked++;
        open.push({ url, answer: (status) => status === -1 ? resolve(from(url, new Response(new ReadableStream({ start: (it) => it.error(new TypeError('broken')) }))))
            : status ? resolve(from(url, new Response('x', { status }))) : reject(new TypeError('no connection')) });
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
    new Function('document', 'window', 'navigator', 'location', 'setTimeout', 'WebAssembly', 'localStorage', 'Response', code)(
        document, window, { languages: [language] }, {}, (run, ms) => timers.push({ run, at: clock + ms }), assembly, localStorage, Response);
    return {
        script: () => scripts.at(-1).src,
        scripts: () => scripts.length,
        files: () => window.openSensorFiles,
        theme: () => document.documentElement.dataset.theme ?? 'system',
        text: () => parts['start-text'].textContent,
        lost: () => parts['lost'].hidden ? '' : parts['lost-text'].textContent + ' ' + parts['lost-reload'].textContent,
        close: () => parts['lost-close'].click(),
        offersReload: () => !parts['start-reload'].hidden,
        hidden: () => parts['start'].hidden,
        passTime: (ms = 20000) => {
            clock += ms;
            const due = timers.filter((it) => it.at <= clock);
            timers = timers.filter((it) => it.at > clock);
            due.forEach((it) => it.run());
        },
        ready: () => window.openSensorReady(),
        scriptFails: () => scripts.at(-1).onerror(),
        read: (url) => window.fetch(url, {}).then(async (it) => it.status + ' ' + await it.text(), () => 'lost'),
        answer: (part, status) => {
            const now = open.filter((it) => it.url.includes(part));
            open = open.filter((it) => !it.url.includes(part));
            now.forEach((it) => it.answer(status));
        },
        open: (part = '') => open.filter((it) => it.url.includes(part)).length,
        instantiate: (url) => assembly.instantiateStreaming(window.fetch(url), {}).then(({ instance }) => instance === 'module' ? 'started' : 'other', (error) => error.name),
        instances: () => instances,
        isMapEngine: () => { mapEngine = true; },
        asked: () => asked,
        settled: async () => {
            do await new Promise((resolve) => setTimeout(resolve)); while (reading);
            return null;
        },
    };
    }""",
)
