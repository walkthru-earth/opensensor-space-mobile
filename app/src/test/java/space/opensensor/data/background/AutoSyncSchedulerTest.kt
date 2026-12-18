package space.opensensor.data.background

import androidx.work.OneTimeWorkRequest
import androidx.work.PeriodicWorkRequest
import androidx.work.workDataOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import space.opensensor.data.local.database.KnownDeviceDao
import space.opensensor.model.ThingId
import java.lang.reflect.Proxy

class AutoSyncSchedulerTest {
    private class Entry(val name: String, val tags: Set<String>, val periodic: Boolean, var running: Boolean = false, var finished: Boolean = false)

    /** WorkManager's `KEEP` without WorkManager: a second request under a live name is dropped. */
    private class FakeQueue : SyncWorkQueue {
        val entries = MutableStateFlow<List<Entry>>(emptyList())
        val requests = mutableListOf<Pair<String, OneTimeWorkRequest>>()

        override suspend fun pending(uniqueName: String) = entries.value.any { it.name == uniqueName && !it.finished }

        override suspend fun waiting(uniqueName: String): Boolean {
            val waiting = entries.value.any { it.name == uniqueName && !it.finished && !it.running }
            // WorkManager answers from a database read, so another ask can run before the answer arrives.
            yield()
            return waiting
        }

        override fun enqueue(uniqueName: String, request: OneTimeWorkRequest) {
            requests += uniqueName to request
            if (entries.value.none { it.name == uniqueName && !it.finished }) entries.value = entries.value + Entry(uniqueName, request.tags, periodic = false)
        }

        /** `APPEND_OR_REPLACE`: always added, behind any unfinished request of the name. */
        override suspend fun append(uniqueName: String, request: OneTimeWorkRequest) {
            requests += uniqueName to request
            entries.value = entries.value + Entry(uniqueName, request.tags, periodic = false)
        }

        override fun enqueuePeriodic(uniqueName: String, request: PeriodicWorkRequest) {
            if (entries.value.none { it.name == uniqueName && !it.finished }) entries.value = entries.value + Entry(uniqueName, request.tags, periodic = true)
        }

        override fun cancel(uniqueName: String) {
            entries.value = entries.value.filterNot { it.name == uniqueName }
        }

        override fun observe(tag: String): Flow<List<QueuedWork>> = entries.map { all ->
            all.filter { tag in it.tags && !it.finished }.map { QueuedWork(running = it.running, enqueued = !it.running, periodic = it.periodic) }
        }

        fun update(name: String, change: Entry.() -> Unit) {
            entries.value.filter { it.name == name }.forEach(change)
            entries.value = entries.value.toList()
        }
    }

    private val unusedDao = Proxy.newProxyInstance(KnownDeviceDao::class.java.classLoader, arrayOf(KnownDeviceDao::class.java)) { _, _, _ -> error("not used") } as KnownDeviceDao
    private val queue = FakeQueue()
    private val scheduler = AutoSyncScheduler(unusedDao, queue)

    @Test
    fun `a backfill asked for while one runs waits behind it and one that waits covers later asks`() = runTest {
        val name = AutoSyncScheduler.DERIVE_NAME
        fun queued() = queue.entries.value.count { it.name == name && !it.finished }
        scheduler.schedule()
        scheduler.schedule()
        assertEquals("a backfill that has not started reads the index when it does", 1, queued())

        // The running pass may have read the index before the files that ask now. KEEP would drop this ask.
        queue.update(name) { running = true }
        scheduler.schedule()
        assertEquals(2, queued())
        scheduler.schedule()
        assertEquals(2, queued())

        queue.update(name) { finished = true }
        scheduler.schedule()
        assertEquals(1, queued())
    }

    @Test
    fun `two backfill asks at once while one runs queue one request behind it`() = runTest {
        val name = AutoSyncScheduler.DERIVE_NAME
        scheduler.schedule()
        queue.update(name) { running = true }
        val asks = List(2) { launch { scheduler.schedule() } }
        asks.joinAll()
        assertEquals(2, queue.entries.value.count { it.name == name && !it.finished })
    }

    @Test
    fun `a second sync now for the same device says already queued and adds nothing`() = runTest {
        assertEquals(AutoSyncScheduler.Enqueue.QUEUED, scheduler.syncNow(A))
        assertEquals(AutoSyncScheduler.Enqueue.ALREADY_QUEUED, scheduler.syncNow(A))
        assertEquals(1, queue.requests.size)

        queue.update(AutoSyncScheduler.deviceWorkName(A, SyncTrigger.MANUAL)) { running = true }
        assertEquals(AutoSyncScheduler.Enqueue.ALREADY_QUEUED, scheduler.syncNow(A))

        queue.update(AutoSyncScheduler.deviceWorkName(A, SyncTrigger.MANUAL)) { finished = true }
        assertEquals(AutoSyncScheduler.Enqueue.QUEUED, scheduler.syncNow(A))
    }

    @Test
    fun `every one-time request is named after its device and counts as active`() = runTest {
        scheduler.syncNow(A)
        scheduler.syncNow(B, SyncTrigger.PRESENCE)
        val (nameA, requestA) = queue.requests[0]
        val (nameB, requestB) = queue.requests[1]
        assertEquals("auto-sync-now-$A", nameA)
        assertEquals("auto-sync-trigger-$B", nameB)
        assertTrue(AutoSyncScheduler.TAG_AUTO_SYNC in requestA.tags)
        assertTrue(AutoSyncScheduler.TAG_AUTO_SYNC in requestB.tags)

        queue.update(nameA) { finished = true }
        assertTrue(scheduler.observeAnyActive().first())
    }

    @Test
    fun `a manual run and a trigger for one device queue under their own names`() = runTest {
        assertEquals(AutoSyncScheduler.Enqueue.QUEUED, scheduler.syncNow(A))
        assertEquals(AutoSyncScheduler.Enqueue.QUEUED, scheduler.syncNow(A, SyncTrigger.ADVERTISEMENT))
        assertEquals(AutoSyncScheduler.Enqueue.ALREADY_QUEUED, scheduler.syncNow(A, SyncTrigger.PRESENCE))
    }

    @Test
    fun `collect all has its own name and reports a pending run`() = runTest {
        scheduler.syncNow(A)
        assertEquals(AutoSyncScheduler.Enqueue.QUEUED, scheduler.collectAll())
        assertEquals(AutoSyncScheduler.Enqueue.ALREADY_QUEUED, scheduler.collectAll())
        assertEquals(AutoSyncScheduler.COLLECT_ALL_NAME, queue.requests.last().first)
    }

    @Test
    fun `the Wi-Fi trigger queues one app-wide run`() = runTest {
        assertEquals(AutoSyncScheduler.Enqueue.QUEUED, scheduler.syncOnTrigger(SyncTrigger.WIFI, lanOnly = true))
        assertEquals(AutoSyncScheduler.Enqueue.ALREADY_QUEUED, scheduler.syncOnTrigger(SyncTrigger.WIFI, lanOnly = true))
        assertEquals(AutoSyncScheduler.TRIGGER_ALL_NAME, queue.requests.single().first)
    }

    @Test
    fun `a periodic registration waiting for its next period is not active`() = runTest {
        scheduler.setPeriodicEnabled(true)
        assertFalse(scheduler.observeAnyActive().first())
        queue.update(AutoSyncScheduler.PERIODIC_NAME) { running = true }
        assertTrue(scheduler.observeAnyActive().first())
        scheduler.setPeriodicEnabled(false)
        assertFalse(scheduler.observeAnyActive().first())
    }

    @Test
    fun `the worker reads back the one board a sync now names`() = runTest {
        scheduler.syncNow(A)
        scheduler.syncNow(B, SyncTrigger.PRESENCE)
        val targets = queue.requests.map { (_, request) -> SyncWorker.targetOf(request.workSpec.input) }
        assertEquals(listOf(RunTarget.One(ThingId.BleAddress(A)), RunTarget.One(ThingId.BleAddress(B))), targets)
    }

    @Test
    fun `a board the worker cannot read ends the run instead of widening it`() {
        assertEquals(RunTarget.Unreadable, SyncWorker.targetOf(workDataOf(SyncWorker.KEY_THING to A)))
        assertEquals(RunTarget.Unreadable, SyncWorker.targetOf(workDataOf(SyncWorker.KEY_THING to "phone:0f8e7d6c")))
        assertEquals(RunTarget.Every, SyncWorker.targetOf(workDataOf(SyncWorker.KEY_ALL_KNOWN to true)))
    }

    private companion object {
        const val A = "AA:BB:CC:DD:EE:01"
        const val B = "AA:BB:CC:DD:EE:02"
    }
}
