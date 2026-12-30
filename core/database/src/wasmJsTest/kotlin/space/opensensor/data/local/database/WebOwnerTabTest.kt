@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package space.opensensor.data.local.database

import androidx.room3.withWriteTransaction
import kotlinx.coroutines.await
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import space.opensensor.storage.DatabaseProblem
import space.opensensor.storage.DatabaseState
import space.opensensor.storage.OpfsFiles
import space.opensensor.storage.WebStorageException
import space.opensensor.storage.WebStorageProblem
import kotlin.js.Promise
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * One tab has the archive and the database. Two tabs here are two [OpfsFiles] with a [WebDatabase] each, since the lock does
 * not ask which page it is for. A tab made after the page went to sleep is awake.
 */
class WebOwnerTabTest {
    private val file = ArchivedFile(thing = "thing", name = "one", bytes = 1, crc32 = 1, sha256 = "a", syncedAtEpochMs = 1, sourceDevice = "s")
    private val other = file.copy(name = "two", sha256 = "b")

    private inner class Tab(url: String = WORKER, start: () -> JsWorker = ::startWorker) {
        val files = OpfsFiles(url)
        val database = WebDatabase(files, {}, start)
        val rows get() = database.daos.archivedFiles

        fun end() = database.close()
    }

    private val tabs = ArrayList<Tab>()
    private fun tab(url: String = WORKER, start: () -> JsWorker = ::startWorker) = Tab(url, start).also { tabs += it }

    @AfterTest
    fun endTabs() {
        wake()
        tabs.forEach { it.end() }
    }

    private suspend fun Tab.whenOpen(): Tab = apply { eventually { database.gate.tryOpen() } }

    /** A tab with only [file] in its database. */
    private suspend fun first(start: () -> JsWorker = ::startWorker) = tab(start = start).whenOpen().apply {
        rows.observeAll().first().forEach { rows.delete(it.thing, it.name) }
        rows.upsert(file)
    }

    private suspend fun Tab.names() = rows.observeAll().first().map { it.name }

    private suspend fun eventually(what: suspend () -> Boolean) {
        repeat(400) { if (what()) return else sleep(20).await<JsAny?>() }
        assertTrue(what())
    }

    @Test
    fun aSecondTabGetsNeitherHalfUntilTheFirstEnds() = runTest {
        val first = first()
        val second = tab()
        assertFalse(second.database.gate.tryOpen())
        assertEquals(DatabaseState.Opening, second.database.gate.state.value, "busy is no failure")
        assertEquals(WebStorageProblem.IN_USE, runCatching { second.files.open() }.exceptionOrNull().let { (it as WebStorageException).problem })
        first.end()
        second.whenOpen()
        assertEquals(listOf("one"), second.names())
        assertTrue(second.files.isOpen)
    }

    /** Room reads once more by itself after a change, also when the tab ended meanwhile. */
    @Test
    fun aTabThatEndedNeverTakesTheLockAgain() = runTest {
        val tab = first()
        tab.end()
        assertFails { tab.database.database.archivedFileDao().things() }
        assertEquals(WebStorageProblem.CLOSED, runCatching { tab.files.open() }.exceptionOrNull().let { (it as WebStorageException).problem })
        assertFalse(tab.files.isOpen)
        tab().whenOpen()
    }

    /** The files of the database alone would let it in. */
    @Test
    fun aTabWithOnlyTheArchiveKeepsTheDatabaseToo() = runTest {
        val first = tab()
        first.files.open()
        val second = tab()
        assertFalse(second.database.gate.tryOpen())
        first.end()
        second.whenOpen()
    }

    @Test
    fun theDatabaseEndsBeforeTheLockGoes() = runTest {
        noteEnds()
        try {
            val tab = first { databaseWorker() }
            hide()
            assertEquals("database,archive", ends())
            assertFalse(tab.files.isOpen)
        } finally {
            forgetEnds()
        }
    }

    /** A read that fails asks for the stored version, and a list tries again. Neither may wake a page on its way to sleep. */
    @Test
    fun aSleepingPageKeepsNobodyOutAndItsListsSeeWhatWasWritten() = runTest {
        val asleep = first()
        val seen = Channel<List<String>>(Channel.UNLIMITED)
        val list = launch { asleep.rows.observeAll().collect { files -> seen.send(files.map { it.name }.sorted()) } }
        assertEquals(listOf("one"), seen.receive())
        val read = launch { runCatching { asleep.rows.things() } }
        testScheduler.runCurrent()
        freeze()
        read.join()
        assertFails { asleep.rows.things() }

        val second = tab().whenOpen()
        second.rows.upsert(other)
        assertFalse(asleep.files.isOpen)
        assertEquals(DatabaseState.Open, asleep.database.gate.state.value, "sleep is no failure")
        second.end()

        wake()
        var last = seen.receive()
        while (last != listOf("one", "two")) last = seen.receive()
        list.cancelAndJoin()
    }

    @Test
    fun aPageThatNeverUsedTheDatabaseWakesWithoutTheLock() = runTest {
        val page = tab()
        hide()
        wake()
        sleep(500).await<JsAny?>()
        assertFalse(page.files.isOpen)
    }

    @Test
    fun aTransactionThePageLeftIsNotSaved() = runTest {
        val tab = first()
        assertFails {
            tab.database.database.withWriteTransaction {
                tab.database.database.archivedFileDao().upsert(other)
                hide()
                tab.database.database.archivedFileDao().upsert(other.copy(name = "three"))
            }
        }
        wake()
        eventually { runCatching { tab.rows.things() }.isSuccess }
        assertEquals(listOf("one"), tab.names())
    }

    /** The write failed for its caller, and the list shows that it is there after all. */
    @Test
    fun anOpenListShowsAWriteWhoseAnswerWasLost() = runTest {
        first().end()
        var starts = 0
        val tab = tab { faultyWorker(if (starts++ == 0) "lost commit" else "none") }.whenOpen()
        val seen = Channel<List<String>>(Channel.UNLIMITED)
        val list = launch { tab.rows.observeAll().collect { files -> seen.send(files.map { it.name }.sorted()) } }
        assertEquals(listOf("one"), seen.receive())
        assertTrue(mayBeSaved(assertFails { tab.rows.upsert(other) }))
        assertEquals(listOf("one", "two"), seen.receive())
        list.cancelAndJoin()
    }

    @Test
    fun eachProblemOfTheStorageReachesTheScreen() = runTest {
        suspend fun stateWith(url: String) = tab(url).database.gate.run { tryOpen(); state.value }
        fun answering(answer: String) = "data:text/javascript,onmessage=({data})=>postMessage({id:data.id,$answer})"
        assertEquals(DatabaseState.Failed(DatabaseProblem.NOT_LOADED), stateWith("/no-such-worker.js"))
        assertEquals(DatabaseState.Failed(DatabaseProblem.STORAGE_REFUSED), stateWith(answering("value:'refused'")))
        assertEquals(DatabaseState.Failed(DatabaseProblem.STORAGE_FULL), stateWith(answering("error:'QuotaExceededError'")))
        assertEquals(DatabaseState.Failed(DatabaseProblem.OTHER), stateWith(answering("error:'UnknownError'")))
        assertEquals(DatabaseState.Opening, stateWith(answering("value:'in-use'")))
        assertEquals(DatabaseState.Opening, stateWith(answering("error:'Closed'")))
    }

    @Test
    fun aDatabaseWorkerThatDoesNotLoadIsSaid() = runTest {
        val tab = tab { missingWorker() }
        eventually { tab.database.gate.tryOpen() || tab.database.gate.state.value != DatabaseState.Opening }
        assertEquals(DatabaseState.Failed(DatabaseProblem.NOT_LOADED), tab.database.gate.state.value)
    }

    /** Only these two say that the file itself is broken. The others can pass, and the rows are there again. */
    @Test
    fun onlyDamageIsCalledDamage() = runTest {
        for (code in listOf(7, 10, 11, 13, 14, 26)) {
            val tab = tab { failingWorker(code) }
            eventually { tab.database.gate.tryOpen() || tab.database.gate.state.value is DatabaseState.Failed }
            assertEquals(code == 11 || code == 26, tab.database.gate.isDamaged, "$code")
            tab.end()
        }
    }

    private companion object {
        const val WORKER = "/fixtures/opfs-worker.js"
    }
}

private fun sleep(ms: Int): Promise<JsAny?> = js("new Promise((resolve) => setTimeout(() => resolve(null), ms))")

private fun freeze(): Unit = js("{ document.dispatchEvent(new Event('freeze')); }")

private fun hide(): Unit = js("{ window.dispatchEvent(new Event('pagehide')); }")

private fun wake(): Unit = js("{ document.dispatchEvent(new Event('resume')); window.dispatchEvent(new Event('pageshow')); }")

private fun failingWorker(code: Int): JsWorker =
    js("""new Worker("data:text/javascript,onmessage=({data})=>postMessage({id:data.id,error:'x',code:" + code + "})")""")

private fun databaseWorker(): JsWorker = marked(startWorker())

private fun marked(worker: JsWorker): JsWorker = js("Object.assign(worker, { isDatabase: true })")

private fun noteEnds(): Unit = js(
    """{
    const terminate = Worker.prototype.terminate;
    globalThis.noted = { terminate, ends: [] };
    Worker.prototype.terminate = function () {
        noted.ends.push(this.isDatabase ? "database" : "archive");
        return terminate.call(this);
    };
    }""",
)

private fun ends(): String = js("noted.ends.join()")

private fun forgetEnds(): Unit = js("{ Worker.prototype.terminate = noted.terminate; delete globalThis.noted; }")
