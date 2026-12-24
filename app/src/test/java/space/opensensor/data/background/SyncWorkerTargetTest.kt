package space.opensensor.data.background

import androidx.work.ListenableWorker.Result
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import space.opensensor.storage.DatabaseGate

/**
 * What [SyncWorker.doWork] hands the runner for each input. A one board run that names a board this
 * build cannot read must end with nothing done, never run as an every board run.
 */
class SyncWorkerTargetTest {
    private val runs = mutableListOf<WorkerRun>()
    private val open = DatabaseGate(open = {})
    private val record: suspend (WorkerRun) -> Result = { runs += it; Result.success() }

    @Test
    fun `an unreadable board runs nothing and succeeds`() = runTest {
        for (key in listOf(A, "phone:0f8e7d6c", "ble:")) {
            val result = SyncWorker.dispatch(workDataOf(SyncWorker.KEY_THING to key, SyncWorker.KEY_TRIGGER to "PRESENCE"), open, record)
            assertEquals(Result.success(), result)
        }
        assertTrue("no run may start for a board it cannot read, got $runs", runs.isEmpty())
    }

    @Test
    fun `a database that cannot open runs nothing, retries nothing and is tried once`() = runTest {
        var tries = 0
        val closed = DatabaseGate(open = { tries++; error("cannot open") })
        val result = SyncWorker.dispatch(workDataOf(SyncWorker.KEY_THING to "ble:$A", SyncWorker.KEY_TRIGGER to "PRESENCE"), closed, record)
        assertEquals(Result.success(), result)
        assertEquals(1, tries)
        assertTrue(runs.isEmpty())
    }

    @Test
    fun `a failure in the companion service never reaches the process`() {
        val uncaught = ArrayList<Throwable>()
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> uncaught += e }
        try {
            presenceScope(Dispatchers.Unconfined).launch { error("read failed") }
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(before)
        }
        assertTrue(uncaught.isEmpty())
    }

    @Test
    fun `a named board runs for that board only`() = runTest {
        SyncWorker.dispatch(workDataOf(SyncWorker.KEY_THING to "ble:$A"), open, record)
        assertEquals(listOf(WorkerRun(onlyAddress = A, allKnown = false, lanOnly = false, trigger = "MANUAL")), runs)
    }

    @Test
    fun `no board named runs every eligible board`() = runTest {
        SyncWorker.dispatch(workDataOf(), open, record)
        SyncWorker.dispatch(workDataOf(SyncWorker.KEY_ALL_KNOWN to true), open, record)
        SyncWorker.dispatch(workDataOf(SyncWorker.KEY_TRIGGER to "WIFI", SyncWorker.KEY_LAN_ONLY to true), open, record)
        assertEquals(
            listOf(
                WorkerRun(onlyAddress = null, allKnown = false, lanOnly = false, trigger = null),
                WorkerRun(onlyAddress = null, allKnown = true, lanOnly = false, trigger = "MANUAL"),
                WorkerRun(onlyAddress = null, allKnown = false, lanOnly = true, trigger = "WIFI"),
            ),
            runs,
        )
    }

    private companion object {
        const val A = "AA:BB:CC:DD:EE:01"
    }
}
