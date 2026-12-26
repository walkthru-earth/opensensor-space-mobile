@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.archive

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.await
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.test.runTest
import space.opensensor.data.protocol.ParquetVerify
import space.opensensor.storage.OpfsFiles
import space.opensensor.storage.StorageException
import space.opensensor.storage.WebStorageException
import space.opensensor.storage.WebStorageProblem
import kotlin.js.Promise
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.TimeSource

/** The store of the web app against the real storage of Chrome. [OpfsFiles.close] ends its worker at once, as a dead tab does. */
class OpfsArchiveStoreTest : ArchiveStoreContract() {
    private val opened = ArrayList<OpfsFiles>()

    private fun files(folder: String) = OpfsFiles("/fixtures/opfs-worker.js", folder).also { opened += it }

    override fun newStore(): ArchiveStore = OpfsArchiveStore(files(newFolder()))
    override fun newIndex(): ArchiveIndex = InMemoryArchiveIndex()

    private val key = ArchiveKey("thing-a", "year=2026/month=10/data_1300.parquet")
    private val bytes = ParquetVerify.MAGIC + Random(1).nextBytes(1024 * 1024) + ParquetVerify.MAGIC
    private val meta = PartialMeta(bytes.size.toLong(), ParquetVerify.crc32(bytes))

    @AfterTest
    fun endWorkers() = opened.forEach { it.close() }

    /** What the engine does for one file. [step] runs each call, so a test can end the tab at any of them. */
    private suspend fun ArchiveStore.save(step: suspend (suspend () -> Unit) -> Unit = { it() }) {
        lateinit var writer: PartialWriter
        step { writer = openPartial(key, meta) }
        writer.use {
            var at = writer.resumeFrom.toInt()
            while (at < bytes.size) {
                val end = minOf(at + CHUNK, bytes.size)
                step { writer.writeAt(at.toLong(), bytes.copyOfRange(at, end)) }
                at = end
            }
            step { writer.sync() }
        }
        step { check(reader(key, partial = true).use { ArchiveVerifier.verify(it, meta) }.ok) }
        step { commit(key) }
    }

    private enum class Left { NOTHING, BYTES, WHOLE }

    /** Looks at what a dead tab left in [folder], ends with a whole file there, and says what it was. */
    private suspend fun recover(folder: String, what: String): Left {
        val files = files(folder)
        val next = OpfsArchiveStore(files)
        val left = if (next.exists(key)) {
            assertEquals(listOf(key), next.listFinal(), what)
            assertEquals(emptyMap(), next.partialLengths(key.thing), what)
            Left.WHOLE
        } else {
            assertEquals(emptyList(), next.listFinal(), what)
            if ((next.partialLengths(key.thing)[key.name] ?: 0) > 0) Left.BYTES else Left.NOTHING
        }
        if (left != Left.WHOLE) next.save()
        assertEquals(ParquetVerify.Result.Ok, next.reader(key).use { ArchiveVerifier.verify(it, meta) }, what)
        files.close()
        return left
    }

    /** Ends the tab before and during every single call of a save, so no run depends on how fast the computer is. */
    @Test
    fun aTabThatDiesAtAnyStepLeavesNoFinalThatIsNotWhole() = runTest {
        var steps = 0
        files(newFolder()).also { OpfsArchiveStore(it).save { call -> call().also { steps++ } } }.close()
        val writes = (bytes.size + CHUNK - 1) / CHUNK
        assertEquals(writes + 4, steps, "open, writes, sync, read and commit")

        for (cut in 0 until steps) {
            for (during in listOf(false, true)) {
                val folder = newFolder()
                val files = files(folder)
                var at = 0
                val end = runCatching {
                    OpfsArchiveStore(files).save { call ->
                        if (at++ != cut) return@save call()
                        coroutineScope {
                            val running = if (during) async(start = CoroutineStart.UNDISPATCHED) { runCatching { call() } } else null
                            files.close()
                            running?.await()
                            throw TabDied()
                        }
                    }
                }
                assertIs<TabDied>(end.exceptionOrNull(), "cut at step $cut")
                val left = recover(folder, "cut at step $cut, during $during")
                // A call that was running may have ended or not. Before it, what is left is known.
                if (cut < steps - 1) assertTrue(left != Left.WHOLE, "in the archive before its commit, step $cut")
                if (!during) {
                    if (cut == 0) assertEquals(Left.NOTHING, left)
                    // The last two steps follow the flush.
                    if (cut >= steps - 2) assertEquals(Left.BYTES, left)
                }
            }
        }
        val folder = newFolder()
        files(folder).also { OpfsArchiveStore(it).save() }.close()
        assertEquals(Left.WHOLE, recover(folder, "ended after the commit"))
    }

    /** Moments inside the calls too. Where they fall depends on the computer, so only what is left is checked. */
    @Test
    fun aTabThatDiesAtAnyMomentLeavesNoFinalThatIsNotWhole() = runTest {
        val start = TimeSource.Monotonic.markNow()
        files(newFolder()).also { OpfsArchiveStore(it).save() }.close()
        // From the first moment to a little after a save that nothing disturbs.
        val spread = start.elapsedNow().inWholeMilliseconds * 2
        val found = HashMap<Left, Int>()
        for (round in 0 until ROUNDS) {
            val folder = newFolder()
            val files = files(folder)
            val saving = async { runCatching { OpfsArchiveStore(files).save() } }
            testScheduler.runCurrent()
            sleep((spread * round / ROUNDS).toInt()).await<JsAny?>()
            files.close()
            saving.await()
            val left = recover(folder, "round $round")
            found[left] = (found[left] ?: 0) + 1
        }
        println("killed $ROUNDS tabs, $found")
    }

    /** Tab A checked its partial and slept. Meanwhile tab B took over and left other bytes under that name. */
    @Test
    fun aCommitNeverMovesBytesAnotherTabLeft() = runTest {
        for (stillThere in listOf(false, true)) {
            val folder = newFolder()
            val a = files(folder)
            val store = OpfsArchiveStore(a)
            val moved = runCatching {
                var calls = 0
                store.save { call ->
                    // The commit is the last call.
                    if (calls++ == (bytes.size + CHUNK - 1) / CHUNK + 3) {
                        a.close()
                        val b = files(folder)
                        OpfsArchiveStore(b).openPartial(key, PartialMeta(9_000, 7)).writeAt(0, ByteArray(4_000))
                        // Any answer comes after the write, so its bytes are there.
                        b.exists("x")
                        if (!stillThere) b.close()
                    }
                    call()
                }
            }
            assertEquals(WebStorageProblem.CLOSED, assertIs<WebStorageException>(moved.exceptionOrNull()).problem)
            opened.last().close()
            val next = OpfsArchiveStore(files(folder))
            assertEquals(emptyList(), next.listFinal())
            assertEquals(mapOf(key.name to 4_000L), next.partialLengths(key.thing), "the partial stays")
            next.save()
            assertContentEquals(bytes, next.reader(key).use { it.read(0, bytes.size) })
        }
    }

    @Test
    fun theSweepKnowsTheNamesOfTheLayout() {
        assertEquals(ArchiveLayout.PARTIAL, OpfsFiles.PARTIALS)
        assertEquals(ArchiveLayout.partialMetaPath(key), ArchiveLayout.partialPath(key) + OpfsFiles.NOTE)
    }

    @Test
    fun aNoteOfAnotherFileNeverVouchesForOldBytes() = runTest {
        val folder = newFolder()
        val files = files(folder)
        val store = OpfsArchiveStore(files)
        store.openPartial(key, meta).use { it.writeAt(0, bytes.copyOf(CHUNK)) }
        // The device now offers other bytes of the same size under that name.
        store.openPartial(key, meta.copy(crc32 = meta.crc32 xor 1)).use { assertEquals(0L, it.resumeFrom) }
        assertEquals(0L, store.partialLengths(key.thing)[key.name])
    }

    @Test
    fun aFileTheBrowserClearedIsMissingAndNotUnreadable() = runTest {
        val folder = newFolder()
        val store = OpfsArchiveStore(files(folder))
        store.save()
        clearSite(folder).await<JsAny?>()
        assertFailsWith<ArchiveFileMissingException> { store.reader(key) }
        assertEquals(emptyList(), store.listFinal())
        store.save()
        assertContentEquals(bytes, store.reader(key).use { it.read(0, bytes.size) })
    }

    @Test
    fun everyFailureIsAStorageFailureThatNamesNoPath() = runTest {
        val folder = newFolder()
        val owner = files(folder).apply { open() }
        val failure = assertFailsWith<StorageException> { OpfsArchiveStore(files(folder)).listFinal() }
        assertEquals(WebStorageProblem.IN_USE, (failure as WebStorageException).problem)
        val gone = assertFailsWith<StorageException> { OpfsArchiveStore(owner).commit(key) }
        for (part in listOf(key.thing, "data_1300", "archive/")) assertTrue(part !in gone.message.orEmpty())
        assertNull(gone.cause)
    }

    private companion object {
        const val CHUNK = 128 * 1024
        const val ROUNDS = 60
    }
}

private class TabDied : Exception()

private fun newFolder() = "test-${Random.nextLong()}"

private fun sleep(ms: Int): Promise<JsAny?> = js("new Promise((resolve) => setTimeout(() => resolve(null), ms))")

private fun clearSite(folder: String): Promise<JsAny?> =
    js("navigator.storage.getDirectory().then((root) => root.removeEntry(folder, { recursive: true })).then(() => null)")
