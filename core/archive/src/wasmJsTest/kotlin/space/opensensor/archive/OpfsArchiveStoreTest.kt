@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.archive

import kotlinx.coroutines.async
import kotlinx.coroutines.await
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

    private suspend fun ArchiveStore.save() {
        openPartial(key, meta).use { writer ->
            var at = writer.resumeFrom.toInt()
            while (at < bytes.size) {
                val end = minOf(at + CHUNK, bytes.size)
                writer.writeAt(at.toLong(), bytes.copyOfRange(at, end))
                at = end
            }
            writer.sync()
        }
        check(reader(key, partial = true).use { ArchiveVerifier.verify(it, meta) }.ok)
        commit(key)
    }

    @Test
    fun aTabThatDiesAtAnyMomentLeavesNoFinalThatIsNotWhole() = runTest {
        var cut = 0
        var whole = 0
        var resumed = 0
        val start = TimeSource.Monotonic.markNow()
        OpfsArchiveStore(files(newFolder())).save()
        // The rounds end from the first moment to a little after a save that nothing disturbs.
        val spread = start.elapsedNow().inWholeMilliseconds * 2
        for (round in 0 until ROUNDS) {
            val folder = newFolder()
            val files = files(folder)
            val saving = async { runCatching { OpfsArchiveStore(files).save() } }
            testScheduler.runCurrent()
            sleep((spread * round / ROUNDS).toInt()).await<JsAny?>()
            files.close()
            saving.await()

            val next = OpfsArchiveStore(files(folder))
            if (next.exists(key)) {
                whole++
                assertEquals(listOf(key), next.listFinal())
                assertEquals(emptyMap(), next.partialLengths(key.thing))
            } else {
                cut++
                assertEquals(emptyList(), next.listFinal())
                if ((next.partialLengths(key.thing)[key.name] ?: 0) > 0) resumed++
                next.save()
            }
            assertEquals(ParquetVerify.Result.Ok, next.reader(key).use { ArchiveVerifier.verify(it, meta) }, "round $round")
            opened.removeLast().close()
        }
        println("killed $ROUNDS tabs, $cut before the commit, $resumed of them with bytes to go on from, $whole after it")
        assertTrue(cut > 0 && resumed > 0 && whole > 0, "the rounds must end on both sides of the commit, $cut cut, $resumed resumed, $whole whole")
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

private fun newFolder() = "test-${Random.nextLong()}"

private fun sleep(ms: Int): Promise<JsAny?> = js("new Promise((resolve) => setTimeout(() => resolve(null), ms))")

private fun clearSite(folder: String): Promise<JsAny?> =
    js("navigator.storage.getDirectory().then((root) => root.removeEntry(folder, { recursive: true })).then(() => null)")
