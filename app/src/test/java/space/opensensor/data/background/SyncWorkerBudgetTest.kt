package space.opensensor.data.background

import androidx.work.WorkInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import space.opensensor.collection.CollectionIntent
import space.opensensor.collection.CollectionOrigin
import space.opensensor.collection.CollectionScope
import space.opensensor.collection.KeepAlive
import space.opensensor.collection.KeepAliveKind
import space.opensensor.collection.StopSource
import space.opensensor.data.BackgroundSyncResult
import space.opensensor.model.ThingId

@OptIn(ExperimentalCoroutinesApi::class)
class SyncWorkerBudgetTest {
    private val intent = CollectionIntent(1, ThingId.BleAddress("synthetic-device"), CollectionScope.All, CollectionOrigin.WORKER)

    @Test
    fun `deadline cancels collection and waits for cleanup before returning`() = runTest {
        val released = CompletableDeferred<Unit>()
        lateinit var protection: KeepAlive

        val result = boundedWorkerRun(100) { alive ->
            protection = alive
            val process = assertNotNullLease(alive)
            try {
                awaitCancellation()
            } finally {
                process.close()
                released.complete(Unit)
            }
        }

        assertNull(result)
        assertTrue(released.isCompleted)
        assertEquals(100L, testScheduler.currentTime)
        assertNull("no collection can start after its job expired", protection.acquire(KeepAliveKind.PROCESS, intent))
    }

    @Test
    fun `finished worker refuses later PROCESS and never grants a WIFI lease`() = runTest {
        lateinit var protection: KeepAlive
        val result = boundedWorkerRun(100) { alive ->
            protection = alive
            assertNotNullLease(alive).close()
            assertNull(alive.acquire(KeepAliveKind.WIFI, intent))
            "finished"
        }
        assertEquals("finished", result)
        assertNull(protection.acquire(KeepAliveKind.PROCESS, intent))
    }

    @Test
    fun `system quota cancellation propagates instead of returning a retry result`() = runTest {
        val entered = CompletableDeferred<Unit>()
        val cleaned = CompletableDeferred<Unit>()
        var returned = false
        val worker = launch {
            boundedWorkerRun(100) {
                entered.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    cleaned.complete(Unit)
                }
            }
            returned = true
        }
        entered.await()
        worker.cancel(CancellationException("synthetic quota stop"))
        worker.join()
        assertTrue(cleaned.isCompleted)
        assertTrue(worker.isCancelled)
        assertTrue(!returned)
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test
    fun `nested connect timeout stays distinct from the worker deadline`() = runTest {
        var timedOut = false
        try {
            boundedWorkerRun(100) { withTimeout(10) { delay(20); "unreachable" } }
        } catch (_: CancellationException) {
            timedOut = true
        }
        assertTrue(timedOut)
        assertEquals(10L, testScheduler.currentTime)
    }

    @Test
    fun `budget leaves headroom below ordinary WorkManager limit`() {
        assertTrue(SyncWorker.MAX_RUN_MS in 1 until 10 * 60_000L)
        assertTrue(SyncWorker.FOLLOW_UP_RESERVE_MS in 1 until SyncWorker.MAX_RUN_MS)
    }

    @Test
    fun `collection cut by its deadline still gets its follow-up inside the attempt`() = runTest {
        val cleaned = CompletableDeferred<Unit>()
        var followedWith: String? = "not run"
        var followedAt = -1L
        val attempt = boundedRunThenFollowUp(
            totalMs = 100,
            reserveMs = 20,
            nowMs = { testScheduler.currentTime },
            collect = { _ ->
                try {
                    awaitCancellation()
                } finally {
                    cleaned.complete(Unit)
                }
            },
            followUp = { collected: String? ->
                followedWith = collected
                followedAt = testScheduler.currentTime
            },
        )
        // #59: the summary and the derive of what was saved before the cut run in the reserve.
        assertNull(attempt.collected)
        assertTrue(attempt.followedUp)
        assertNull(followedWith)
        assertEquals(80L, followedAt)
        assertTrue(cleaned.isCompleted)
    }

    @Test
    fun `follow-up gets the rest of the attempt after an early collection`() = runTest {
        val attempt = boundedRunThenFollowUp(
            totalMs = 100,
            reserveMs = 20,
            nowMs = { testScheduler.currentTime },
            collect = { _ -> delay(10); "report" },
            followUp = { collected -> assertEquals("report", collected); delay(85) },
        )
        assertEquals("report", attempt.collected)
        assertTrue(attempt.followedUp)
        assertEquals(95L, testScheduler.currentTime)
    }

    @Test
    fun `follow-up never outlasts the attempt deadline`() = runTest {
        val attempt = boundedRunThenFollowUp(
            totalMs = 100,
            reserveMs = 20,
            nowMs = { testScheduler.currentTime },
            collect = { _ -> delay(70); "report" },
            followUp = { delay(1_000) },
        )
        assertEquals("report", attempt.collected)
        assertFalse(attempt.followedUp)
        assertEquals(100L, testScheduler.currentTime)
    }

    @Test
    fun `settle runs even when cleanup used the whole reserve`() = runTest {
        var settledWith: String? = "not run"
        var followed = false
        val attempt = boundedRunThenFollowUp(
            totalMs = 100,
            reserveMs = 20,
            nowMs = { testScheduler.currentTime },
            collect = { _ ->
                try {
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) { delay(50) }
                }
            },
            settle = { collected: String? -> settledWith = collected },
            followUp = { followed = true },
        )
        // Cleanup ended at 130, past the attempt. The summary still goes out, the follow-up does not run.
        assertEquals(130L, testScheduler.currentTime)
        assertNull(settledWith)
        assertFalse(followed)
        assertFalse(attempt.followedUp)
    }

    @Test
    fun `run tally reports what each device saved before a cut`() {
        val tally = RunTally<Synthetic>()
        tally.add(Synthetic("a", "OS-aaaa"), BackgroundSyncResult("a", "OS-aaaa", null, 2, 200, 0))
        tally.add(Synthetic("b", "OS-bbbb"), BackgroundSyncResult("b", "OS-bbbb", null, 0, 0, 0, skipped = "device unavailable"))
        tally.add(Synthetic("c", "OS-cccc"), BackgroundSyncResult("c", "OS-cccc", null, 1, 50, 1, incomplete = true))
        val report = tally.report()
        assertEquals(3, report.newFiles)
        assertEquals(250L, report.newBytes)
        assertEquals(1, report.failures)
        assertTrue(report.shouldNotify)
        assertEquals("2 loggers", report.summaryDeviceName)
        assertTrue(report.transientFailure)
        assertTrue(RunTally<Synthetic>().report().devices.isEmpty())
    }

    private data class Synthetic(override val address: String, override val name: String?) : BackgroundSyncDevice {
        override val thing: String? = null
        override val hasLanToken: Boolean = false
    }

    @Test
    fun `notification cancellation is USER while quota and timeout are SYSTEM`() {
        assertEquals(StopSource.USER, workerStopSource(WorkInfo.STOP_REASON_CANCELLED_BY_APP))
        assertEquals(StopSource.USER, workerStopSource(WorkInfo.STOP_REASON_USER))
        assertEquals(StopSource.FGS_TIMEOUT, workerStopSource(WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT))
        assertEquals(StopSource.SYSTEM, workerStopSource(WorkInfo.STOP_REASON_QUOTA))
        assertEquals(StopSource.SYSTEM, workerStopSource(WorkInfo.STOP_REASON_TIMEOUT))
        assertEquals(StopSource.SYSTEM, workerStopSource(WorkInfo.STOP_REASON_NOT_STOPPED))
    }

    private fun assertNotNullLease(protection: KeepAlive) = protection.acquire(KeepAliveKind.PROCESS, intent).also {
        assertNotNull("the executing WorkManager job provides PROCESS protection", it)
    }!!
}
