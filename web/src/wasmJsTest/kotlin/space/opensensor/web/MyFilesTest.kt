package space.opensensor.web

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import space.opensensor.archive.ArchiveKey
import space.opensensor.imports.ImportProgress
import space.opensensor.imports.ImportResult
import space.opensensor.imports.ImportSource
import space.opensensor.imports.NotAdded
import space.opensensor.imports.NotAddedReason
import kotlin.test.Test
import kotlin.test.assertEquals

internal class NoBytes(override val name: String) : ImportSource {
    override val size: Long = 0
    override suspend fun read(offset: Long, length: Int): ByteArray = ByteArray(length)
}

class MyFilesTest {
    private val nothing = ImportResult(emptyList(), emptyList(), emptyList())

    @Test
    fun oneImportRunsAtATimeAndItsResultIsKept() = runTest {
        var runs = 0
        val told = ArrayList<ImportResult>()
        val mine = MyFiles(this, { _, onProgress ->
            runs++
            onProgress(ImportProgress(ImportProgress.Step.CHECKING, 1, 2))
            nothing
        }, told::add)
        mine.add(emptyList())
        assertEquals(AddState.Idle, mine.state.value)
        mine.add(listOf(NoBytes("a.zip")))
        mine.add(listOf(NoBytes("b.zip")))
        runCurrent()
        assertEquals(1, runs)
        assertEquals(AddState.Done(nothing), mine.state.value)
        assertEquals(listOf(nothing), told)
    }

    @Test
    fun aStoppedImportSaysSoAndTheNextOneRuns() = runTest {
        var hang = true
        val mine = MyFiles(this, { _, _ -> if (hang) awaitCancellation() else nothing })
        mine.add(listOf(NoBytes("a.zip")))
        runCurrent()
        assertEquals(AddState.Running(null), mine.state.value)
        mine.stop()
        runCurrent()
        assertEquals(AddState.Stopped, mine.state.value)
        hang = false
        mine.add(listOf(NoBytes("a.zip")))
        runCurrent()
        assertEquals(AddState.Done(nothing), mine.state.value)
    }

    @Test
    fun filesWithOneReasonAreOneLine() {
        val result = ImportResult(
            listOf(ArchiveKey("t1", "year=2026/month=10/day=24/data_1300.parquet")),
            emptyList(),
            listOf(NotAdded("a.zip", "x/one.parquet", NotAddedReason.DAMAGED), NotAdded("notes.txt", null, NotAddedReason.NOT_A_RECORDING), NotAdded("a.zip", "x/two.parquet", NotAddedReason.DAMAGED)),
        )
        assertEquals(listOf(LeftOut(NotAddedReason.DAMAGED, listOf("one.parquet", "two.parquet")), LeftOut(NotAddedReason.NOT_A_RECORDING, listOf("notes.txt"))), leftOut(result))
    }

    @Test
    fun historyOpensOnTheLastImportedSensorElseOnTheNewest() {
        assertEquals(null, currentThing(emptySet(), emptyList()))
        assertEquals("c", currentThing(emptySet(), listOf("a", "b", "c")))
        assertEquals("b", currentThing(setOf("b", "a"), listOf("a", "b", "c")))
        assertEquals("c", currentThing(setOf("gone"), listOf("a", "b", "c")))
    }

    @Test
    fun anImportThatThrowsEndsWithWordsAndTheNextOneRuns() = runTest {
        var broken = true
        val mine = MyFiles(this, { _, _ -> if (broken) error("a deletion is not finished") else nothing })
        mine.add(listOf(NoBytes("a.zip")))
        runCurrent()
        assertEquals(AddState.Failed, mine.state.value)
        broken = false
        mine.add(listOf(NoBytes("a.zip")))
        runCurrent()
        assertEquals(AddState.Done(nothing), mine.state.value)
    }
}
