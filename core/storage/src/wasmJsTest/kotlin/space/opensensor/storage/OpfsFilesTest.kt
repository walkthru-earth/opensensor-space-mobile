@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.storage

import kotlinx.coroutines.async
import kotlinx.coroutines.await
import kotlinx.coroutines.test.runTest
import space.opensensor.webtest.webFixtureBytes
import kotlin.js.Promise
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The real worker over the real storage of Chrome. Two [OpfsFiles] with one folder are two tabs, since each has a worker of
 * its own and the lock does not ask which page it is for. [OpfsFiles.close] ends a worker at once, as a dead tab does.
 */
class OpfsFilesTest {
    private val folder = "test-${Random.nextLong()}"
    private val opened = ArrayList<OpfsFiles>()

    private fun tab(url: String = WORKER, silenceMs: Int = 30_000) = OpfsFiles(url, folder, silenceMs).also { opened += it }

    private suspend fun OpfsFiles.put(path: String, bytes: ByteArray) {
        val writer = start(path, "$path.meta", "note", keep = false)
        writer.write(0, bytes)
        writer.sync()
        writer.close()
    }

    private suspend fun problemOf(block: suspend () -> Unit): WebStorageProblem = assertFailsWith<WebStorageException> { block() }.problem

    @AfterTest
    fun endWorkers() = opened.forEach { it.close() }

    @Test
    fun bytesOfEveryLengthComeBackAsTheyWere() = runTest {
        val files = tab()
        for (size in (0..9) + 65_537) {
            val bytes = Random(size).nextBytes(size)
            files.put("a/b/$size", bytes)
            assertContentEquals(bytes, files.read("a/b/$size"), "$size bytes")
        }
    }

    @Test
    fun filesStayAfterTheWorkerEnds() = runTest {
        tab().run {
            put("a/one", byteArrayOf(1, 2, 3))
            assertTrue(commit("a/one", "b/c/one", "a/one.meta"))
            close()
        }
        val next = tab()
        assertContentEquals(byteArrayOf(1, 2, 3), next.read("b/c/one"))
        assertEquals(mapOf("c/one" to 3L), next.list("b"))
        assertEquals(emptyMap(), next.list("a"), "the partial and its note are gone")
        assertEquals(emptyMap(), next.list("no/such/folder"))
    }

    @Test
    fun aCommitNeverReplacesAFileOrAFolder() = runTest {
        val files = tab()
        files.put("p", byteArrayOf(1))
        assertTrue(files.commit("p", "final/one", "p.meta"))
        files.put("p", byteArrayOf(2))
        assertFalse(files.commit("p", "final/one", "p.meta"))
        assertFalse(files.commit("p", "final", "p.meta"), "a folder is in the way")
        assertContentEquals(byteArrayOf(1), files.read("final/one"))
        assertContentEquals(byteArrayOf(2), files.read("p"))
    }

    @Test
    fun aSecondTabIsKeptOutAndTakesOverWhenTheFirstEnds() = runTest {
        val first = tab()
        val second = tab()
        assertEquals(emptyMap(), first.list("a"))
        repeat(2) { assertEquals(WebStorageProblem.IN_USE, problemOf { second.open() }) }
        assertEquals(WebStorageProblem.IN_USE, problemOf { second.list("a") })
        first.close()
        // The browser gives a lock back a moment after its worker ended.
        eventually { second.open() }
        assertEquals(WebStorageProblem.IN_USE, problemOf { first.open() })
    }

    @Test
    fun aReloadedPageWaitsForItsOldWorker() = runTest {
        val old = tab().apply { open() }
        val waiting = async { tab().open() }
        realDelay(500)
        assertTrue(waiting.isActive)
        old.close()
        waiting.await()
    }

    @Test
    fun aPageThatSleepsLetsGoAndOpensAgainLater() = runTest {
        val files = tab()
        val writer = files.start("p", "p.meta", "note", keep = false)
        writer.write(0, byteArrayOf(1, 2))
        writer.sync()
        val inFlight = async { runCatching { files.list("a") } }
        testScheduler.runCurrent()
        freezePage()
        assertEquals(WebStorageProblem.CLOSED, (inFlight.await().exceptionOrNull() as WebStorageException).problem)
        assertEquals(WebStorageProblem.CLOSED, problemOf { writer.write(2, byteArrayOf(3)) })
        writer.close()
        eventually { assertEquals(2L, files.peek("p", "p.meta").size) }
    }

    @Test
    fun closingWhileItOpensEndsThatWorkerToo() = runTest {
        val files = tab()
        val opening = async { runCatching { files.open() } }
        testScheduler.runCurrent()
        files.close()
        assertEquals(WebStorageProblem.CLOSED, (opening.await().exceptionOrNull() as WebStorageException).problem)
        eventually { tab().open() }
    }

    @Test
    fun aBrowserThatRefusesStorageSaysSo() = runTest {
        // The browser gives a worker from a data address an origin of its own, without storage.
        val source = webFixtureBytes("opfs-worker.js").decodeToString()
        assertEquals(WebStorageProblem.REFUSED, problemOf { tab(dataUrl(source)).open() })
    }

    @Test
    fun aWorkerThatIsMissingOrSilentEndsEveryCall() = runTest {
        assertEquals(WebStorageProblem.NOT_LOADED, problemOf { tab("/fixtures/no-such-worker.js").open() })
        assertEquals(WebStorageProblem.CLOSED, problemOf { tab(dataUrl("onmessage = () => {}"), silenceMs = 200).open() })
    }

    @Test
    fun aFullStorageFailsTheWriteAndKeepsTheFilesThere() = runTest {
        val files = tab()
        files.put("p", byteArrayOf(1))
        assertTrue(files.commit("p", "final", "p.meta"))
        val writer = files.start("p", "p.meta", "note", keep = false)
        // No disk has room for a file that ends there.
        assertEquals(WebStorageProblem.FULL, problemOf { writer.write(1L shl 52, byteArrayOf(1)) })
        writer.close()
        assertContentEquals(byteArrayOf(1), files.read("final"))
    }

    @Test
    fun filesTheBrowserClearedAreGoneAndNewOnesCanBeWritten() = runTest {
        val files = tab()
        files.put("a/p", byteArrayOf(1))
        clearSite(folder).await<JsAny?>()
        assertNull(files.read("a/p"))
        assertFalse(files.exists("a/p"))
        assertEquals(emptyMap(), files.list("a"))
        files.put("a/p", byteArrayOf(2))
        assertContentEquals(byteArrayOf(2), files.read("a/p"))
    }

    @Test
    fun aFolderWhereAFileShouldBeIsAnError() = runTest {
        val files = tab()
        files.put("a/p", byteArrayOf(1))
        assertEquals(WebStorageProblem.FAILED, problemOf { files.read("a") })
        assertEquals(WebStorageProblem.FAILED, problemOf { files.start("a/p/q", "m", "", keep = false) })
    }

    @Test
    fun theBudgetReadsTheEstimateAndTheFiles() = runTest {
        val files = tab()
        val budget = WebStorageBudget(files, mapOf("a" to StorageClass.Durable, "b" to StorageClass.Scratch))
        assertTrue(budget.freeBytes(StorageClass.Durable) > 0)
        files.put("a/p", ByteArray(10))
        assertEquals(mapOf(StorageClass.Durable to 14L, StorageClass.Scratch to 0L), budget.usage())
        // Headless Chrome decides without asking anyone, and either answer is one.
        assertEquals(askToKeepStorage(), isStorageKept())
    }

    private suspend fun eventually(block: suspend () -> Unit) {
        repeat(50) {
            try {
                return block()
            } catch (e: WebStorageException) {
                if (e.problem != WebStorageProblem.IN_USE) throw e
                realDelay(20)
            }
        }
        block()
    }

    /** `delay` does not wait in `runTest`. */
    private suspend fun realDelay(ms: Int) {
        sleep(ms).await<JsAny?>()
    }

    private companion object {
        const val WORKER = "/fixtures/opfs-worker.js"
    }
}

private fun sleep(ms: Int): Promise<JsAny?> = js("new Promise((resolve) => setTimeout(() => resolve(null), ms))")

private fun freezePage(): Unit = js("{ document.dispatchEvent(new Event('freeze')); }")

private fun dataUrl(source: String): String = js("'data:text/javascript,' + encodeURIComponent(source)")

private fun clearSite(folder: String): Promise<JsAny?> =
    js("navigator.storage.getDirectory().then((root) => root.removeEntry(folder, { recursive: true })).then(() => null)")
