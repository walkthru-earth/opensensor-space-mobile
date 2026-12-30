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
import kotlin.time.Clock

/**
 * The real worker over the real storage of Chrome. Two [OpfsFiles] with one folder are two tabs, since each has a worker of
 * its own and the lock does not ask which page it is for. [OpfsFiles.close] ends a worker at once, as a dead tab does.
 */
class OpfsFilesTest {
    private val folder = "test-${Random.nextLong()}"
    private val opened = ArrayList<OpfsFiles>()

    private fun tab(url: String = WORKER, silenceMs: Int = 30_000, now: Long = Clock.System.now().toEpochMilliseconds()) =
        OpfsFiles(url, folder, "$folder-db", silenceMs, clock = { now }).also { opened += it }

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
        // What the calls that failed do next must not take the lock again on the way to sleep.
        assertEquals(WebStorageProblem.CLOSED, problemOf { files.open() })
        tab().run {
            eventually { open() }
            close()
        }
        wakePage()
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
    fun aTabWhoseLockWasStolenStopsWriting() = runTest {
        val files = tab()
        files.put("checked", byteArrayOf(1))
        assertTrue(files.read("checked", toCommit = true)!!.isNotEmpty())
        // Of another file, since a read closes the writer of its own.
        val writer = files.start("p", "p.meta", "note", keep = false)
        stealLock(folder).await<JsAny?>()
        try {
            // The word of the browser to the old worker can come a moment after the lock went.
            var problem: WebStorageProblem? = null
            repeat(100) {
                if (problem == null) problem = runCatching { writer.sync() }.exceptionOrNull()?.let { (it as WebStorageException).problem }
                realDelay(10)
            }
            assertEquals(WebStorageProblem.CLOSED, problem)
            assertEquals(WebStorageProblem.CLOSED, problemOf { files.commit("checked", "final", "checked.meta") })
            assertEquals(WebStorageProblem.IN_USE, problemOf { files.open() })
        } finally {
            giveLockBack()
        }
        eventually { assertFalse(files.exists("final")) }
    }

    @Test
    fun aCommitNeedsTheWorkerThatReadThePartial() = runTest {
        val files = tab()
        files.put("p", byteArrayOf(1))
        assertContentEquals(byteArrayOf(1), files.read("p", toCommit = true))
        files.close()
        // This tab opened again meanwhile, for another file.
        eventually { files.open() }
        assertEquals(WebStorageProblem.CLOSED, problemOf { files.commit("p", "final", "p.meta") })
        assertFalse(files.exists("final"))
        assertContentEquals(byteArrayOf(1), files.read("p", toCommit = true))
        assertTrue(files.commit("p", "final", "p.meta"))
    }

    @Test
    fun aFaultThatPassesIsNotARefusal() = runTest {
        val source = webFixtureBytes("opfs-worker.js").decodeToString()
        fun failing(error: String) = blobUrl("navigator.storage.getDirectory = async () => { throw new DOMException('', '$error'); };$source")
        assertEquals(WebStorageProblem.FAILED, problemOf { tab(failing("UnknownError")).open() })
        eventually { assertEquals(WebStorageProblem.REFUSED, problemOf { tab(failing("SecurityError")).open() }) }
        eventually { tab().open() }
    }

    @Test
    fun openingSweepsOldPartialsAndNotesWithoutOne() = runTest {
        val old = "${OpfsFiles.PARTIALS}/a/old"
        val noteOld = "${OpfsFiles.PARTIALS}/a/note-old"
        val fresh = "${OpfsFiles.PARTIALS}/b/fresh"
        val lone = "${OpfsFiles.PARTIALS}/b/lone"
        val bareOld = "${OpfsFiles.PARTIALS}/c/bare-old"
        val bareFresh = "${OpfsFiles.PARTIALS}/c/bare-fresh"
        val limit: Long
        tab().run {
            put(old, byteArrayOf(1))
            start(noteOld, "$noteOld.meta", "note", keep = false).close()
            start(lone, "$lone.meta", "note", keep = false).close()
            remove(lone)
            put(bareOld, byteArrayOf(1))
            remove("$bareOld.meta")
            put("final/old", byteArrayOf(1))
            // Safari tells whole seconds, Chrome milliseconds. Both sides of the limit are far enough for either.
            realDelay(1_100)
            limit = Clock.System.now().toEpochMilliseconds()
            realDelay(1_100)
            put(fresh, byteArrayOf(1))
            put(bareFresh, byteArrayOf(1))
            remove("$bareFresh.meta")
            // The bytes came long after the note.
            start(noteOld, "$noteOld.meta", "note", keep = true).run {
                write(0, byteArrayOf(1))
                sync()
                close()
            }
            close()
        }
        val files = tab(now = limit + OpfsFiles.STALE_PARTIAL_MS)
        assertEquals(setOf("a/note-old", "a/note-old.meta", "b/fresh", "b/fresh.meta", "c/bare-fresh"), files.list(OpfsFiles.PARTIALS).keys)
        assertTrue(files.exists("final/old"), "a file outside the partials is never swept")
    }

    @Test
    fun onlyAFullStorageIsOutOfSpace() {
        for (problem in WebStorageProblem.entries) assertEquals(problem == WebStorageProblem.FULL, isOutOfSpace(WebStorageException(problem, "x")), "$problem")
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
        // A close does not wait, and Chrome refuses to remove a folder with an open file. This answer comes after it.
        assertTrue(files.exists("a/p"))
        clearSite(folder).await<JsAny?>()
        assertNull(files.read("a/p"))
        assertFalse(files.exists("a/p"))
        assertEquals(emptyMap(), files.list("a"))
        files.put("a/p", byteArrayOf(2))
        assertContentEquals(byteArrayOf(2), files.read("a/p"))
    }

    @Test
    fun removedFoldersGoWithTheirOpenFilesAndNothingElseDoes() = runTest {
        val files = tab()
        files.put("a/one/p", byteArrayOf(1))
        files.put("a/one-more/p", byteArrayOf(2))
        val writer = files.start("a/one/open", "a/one/open.meta", "note", keep = false)
        assertTrue(files.removeFolders("one", "a/one", "no/such/folder"))
        assertEquals(WebStorageProblem.FAILED, problemOf { writer.write(0, byteArrayOf(1)) })
        assertEquals(setOf("one-more/p", "one-more/p.meta"), files.list("a").keys)
        files.close()
        val next = tab()
        eventually { assertEquals(listOf("one"), next.deletions()) }
        next.endDeletion("one")
        assertEquals(emptyList(), next.deletions())
        next.start("a/one-more/open", "note", "note", keep = false)
        assertTrue(next.removeEverything())
        assertEquals(emptyMap(), next.list("a"))
        next.put("a/p", byteArrayOf(3))
        assertContentEquals(byteArrayOf(3), next.read("a/p"))
    }

    /** Another tab may have had the files since the caller looked at them. */
    @Test
    fun aRemovalForAnEarlierHoldOfTheLockDoesNotBegin() = runTest {
        val files = tab()
        files.put("a/one/p", byteArrayOf(1))
        val before = files.opened
        files.close()
        eventually { files.open() }
        assertFalse(files.removeFolders("one", "a/one", only = before))
        assertFalse(files.removeEverything(only = before))
        assertEquals(emptyList(), files.deletions())
        assertContentEquals(byteArrayOf(1), files.read("a/one/p"))
        assertTrue(files.removeFolders("one", "a/one", only = files.opened))
        assertEquals(emptyMap(), files.list("a"))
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

private fun wakePage(): Unit = js("{ document.dispatchEvent(new Event('resume')); }")

private fun dataUrl(source: String): String = js("'data:text/javascript,' + encodeURIComponent(source)")

private fun blobUrl(source: String): String = js("URL.createObjectURL(new Blob([source], { type: 'text/javascript' }))")

/** Takes the lock by force, as another page of this site could, and holds it until [giveLockBack]. */
private fun stealLock(name: String): Promise<JsAny?> = js(
    """new Promise((resolve) => navigator.locks.request(name, { steal: true }, () => {
        resolve(null);
        return new Promise((done) => { globalThis.lockDone = done; });
    }))""",
)

private fun giveLockBack(): Unit = js("{ globalThis.lockDone(); }")

private fun clearSite(folder: String): Promise<JsAny?> =
    js("navigator.storage.getDirectory().then((root) => root.removeEntry(folder, { recursive: true })).then(() => null, (e) => { throw new Error('clearing failed, ' + e.name); })")
