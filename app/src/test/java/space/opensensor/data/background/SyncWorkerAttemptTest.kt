package space.opensensor.data.background

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import space.opensensor.collection.StopSource
import space.opensensor.data.BackgroundSyncResult
import space.opensensor.data.history.DeriveBackfill
import space.opensensor.data.lan.LanDevice
import space.opensensor.data.local.database.KnownDevice

/**
 * [runAttempt], the worker attempt without WorkManager, over a gateway built by the same
 * [workerRunGateway] the app's [AppAutoSyncGateway.forRun] uses. The transfers stand in for
 * `DeviceFacade.syncInBackground`: a finished one returns its result, and a cut one hands what it saved
 * to `onCancelled` after its cleanup and then throws (#59).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SyncWorkerAttemptTest {
    private val a = device("AA:BB:CC:DD:EE:01", "OS-aaaa")
    private val b = device("AA:BB:CC:DD:EE:02", "OS-bbbb")
    private val periodic = WorkerRun(onlyAddress = null, allKnown = false, lanOnly = false, trigger = null)

    private class Attempt(val scope: TestScope, val devices: List<KnownDevice>) {
        val summaries = mutableListOf<AutoSyncReport>()
        val derivedSince = mutableListOf<Long>()
        var backfills = 0
        var rescans = 0

        /** The touched-day derive itself, after its start was recorded. */
        var derive: suspend () -> Unit = {}
        val transfers = mutableMapOf<String, suspend (KnownDevice, (BackgroundSyncResult) -> Unit) -> BackgroundSyncResult>()

        private val base = object : AutoSyncGateway {
            override suspend fun autoSyncDevices() = devices
            override suspend fun knownDevice(address: String) = devices.firstOrNull { it.address == address }
            override suspend fun allKnownDevices() = devices
            override fun interactiveSessionAddress(): String? = null
            override suspend fun browseLan(things: Set<String>, timeoutMs: Long) = emptyMap<String, LanDevice>()
            override fun isBonded(address: String) = true
            override suspend fun refusedOverBluetooth(address: String) = false
            override suspend fun sync(device: KnownDevice, link: AutoSyncLink): BackgroundSyncResult = error("only the run's gateway transfers")
        }

        val ports = AttemptPorts(
            gateways = { _, _, _, saved -> workerRunGateway(base, saved) { device, _, onCancelled -> transfers.getValue(device.address)(device, onCancelled) } },
            owner = "synthetic-worker",
            stopSource = { StopSource.SYSTEM },
            postSummary = { summaries += it },
            rescan = { rescans++ },
            deriveAfterSync = {
                derivedSince += it
                derive()
            },
            // Suspends as the real request does (it reads WorkManager's state first), so a cancelled caller loses it.
            backfill = DeriveBackfill {
                delay(1)
                backfills++
            },
            nowMs = { scope.testScheduler.currentTime },
            wallMs = { WALL_START + scope.testScheduler.currentTime },
            log = {},
        )
    }

    @Test
    fun `a run cut by its deadline tells and derives what every device saved`() = runTest {
        val attempt = Attempt(this, listOf(a, b))
        attempt.transfers[a.address] = finished(files = 1)
        attempt.transfers[b.address] = cut(files = 2)

        val end = runAttempt(periodic, attempt.ports)

        // a's result reaches the tally when its transfer returns, b's through onCancelled after its cleanup.
        val told = attempt.summaries.single()
        assertEquals(3, told.newFiles)
        assertEquals(3 * FILE_BYTES, told.newBytes)
        assertEquals("2 loggers", told.summaryDeviceName)
        assertEquals(listOf(WALL_START), attempt.derivedSince)
        assertEquals(1, attempt.rescans)
        assertEquals(0, attempt.backfills)
        assertEquals(AttemptEnd.RETRY, end)
        assertEquals(SyncWorker.MAX_RUN_MS - SyncWorker.FOLLOW_UP_RESERVE_MS, testScheduler.currentTime)
    }

    @Test
    fun `cleanup that uses the whole reserve still posts the summary and queues the backfill`() = runTest {
        val attempt = Attempt(this, listOf(b))
        attempt.transfers[b.address] = cut(files = 2, cleanupMs = SyncWorker.FOLLOW_UP_RESERVE_MS + 30_000)

        val end = runAttempt(periodic, attempt.ports)

        assertEquals(2, attempt.summaries.single().newFiles)
        assertTrue("no time was left to derive", attempt.derivedSince.isEmpty())
        assertEquals(1, attempt.backfills)
        assertEquals(AttemptEnd.RETRY, end)
    }

    @Test
    fun `a WorkManager stop posts the summary of what was saved and queues the backfill`() = runTest {
        val attempt = Attempt(this, listOf(b))
        attempt.transfers[b.address] = cut(files = 2)
        val worker = launch { runAttempt(periodic, attempt.ports) }
        testScheduler.advanceTimeBy(60_000)
        testScheduler.runCurrent()
        assertTrue(attempt.summaries.isEmpty())

        worker.cancel(CancellationException("synthetic quota stop"))
        worker.join()

        assertTrue(worker.isCancelled)
        assertEquals(2, attempt.summaries.single().newFiles)
        assertTrue("a stopped worker does not derive", attempt.derivedSince.isEmpty())
        assertEquals(1, attempt.backfills)
    }

    @Test
    fun `a WorkManager stop during the derive posts no second summary and queues the backfill`() = runTest {
        val attempt = Attempt(this, listOf(a))
        attempt.transfers[a.address] = finished(files = 1)
        attempt.derive = { awaitCancellation() }
        val worker = launch { runAttempt(periodic, attempt.ports) }
        testScheduler.runCurrent()
        assertEquals(listOf(WALL_START), attempt.derivedSince)
        assertEquals(1, attempt.summaries.size)

        worker.cancel(CancellationException("synthetic quota stop"))
        worker.join()

        assertTrue(worker.isCancelled)
        assertEquals("the summary went out before the derive", 1, attempt.summaries.size)
        assertEquals(1, attempt.backfills)
    }

    @Test
    fun `a WorkManager stop with nothing saved posts nothing and queues nothing`() = runTest {
        val attempt = Attempt(this, listOf(b))
        attempt.transfers[b.address] = cut(files = 0)
        val worker = launch { runAttempt(periodic, attempt.ports) }
        testScheduler.advanceTimeBy(60_000)
        testScheduler.runCurrent()

        worker.cancel(CancellationException("synthetic quota stop"))
        worker.join()

        assertTrue(attempt.summaries.isEmpty())
        assertEquals(0, attempt.backfills)
    }

    @Test
    fun `a finished run posts its report once and derives inside the attempt`() = runTest {
        val attempt = Attempt(this, listOf(a))
        attempt.transfers[a.address] = finished(files = 1)

        val end = runAttempt(periodic.copy(trigger = "MANUAL"), attempt.ports)

        assertEquals(1, attempt.summaries.single().newFiles)
        assertEquals(listOf(WALL_START), attempt.derivedSince)
        assertEquals("only a periodic run re-arms the flag scan", 0, attempt.rescans)
        assertEquals(0, attempt.backfills)
        assertEquals(AttemptEnd.SUCCESS, end)
    }

    private companion object {
        const val WALL_START = 1_700_000_000_000L
        const val FILE_BYTES = 100L

        fun device(address: String, name: String) = KnownDevice(
            address = address,
            name = name,
            thing = null,
            deviceId = null,
            firmware = null,
            lastSeenEpochMs = 1,
            lastConnectedEpochMs = 1,
            autoSync = true,
        )

        fun result(device: KnownDevice, files: Int, incomplete: Boolean = false) =
            BackgroundSyncResult(device.address, device.name, null, files, files * FILE_BYTES, 0, incomplete = incomplete)

        fun finished(files: Int): suspend (KnownDevice, (BackgroundSyncResult) -> Unit) -> BackgroundSyncResult = { device, _ -> result(device, files) }

        /** Holds the link until cancelled, then cleans up for [cleanupMs] and hands its [files] to onCancelled, as the facade does. */
        fun cut(files: Int, cleanupMs: Long = 0): suspend (KnownDevice, (BackgroundSyncResult) -> Unit) -> BackgroundSyncResult = { device, onCancelled ->
            try {
                awaitCancellation()
            } catch (e: CancellationException) {
                withContext(NonCancellable) { delay(cleanupMs) }
                onCancelled(result(device, files, incomplete = true))
                throw e
            }
        }
    }
}
