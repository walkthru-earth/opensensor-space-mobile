package space.opensensor

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import space.opensensor.data.BackgroundSyncResult
import space.opensensor.data.background.BackgroundSyncPolicy
import space.opensensor.data.background.BackgroundSyncReport
import space.opensensor.data.background.DeviceRunReport
import space.opensensor.permissions.AccessStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The iOS Auto-sync switch store and the background run bridge over fake Swift ports. */
class AutoSyncTest {
    private val a = "11111111-1111-1111-1111-111111111111"
    private val b = "22222222-2222-2222-2222-222222222222"

    private class Memory(var text: String? = null) : AutoSyncStorage {
        override fun load(): String? = text
        override fun save(text: String) {
            this.text = text
        }
    }

    private class Records : KnownRecordStorage {
        private var records = emptyList<KnownRecord>()
        override suspend fun load(): Result<List<KnownRecord>> = Result.success(records)
        override fun save(records: List<KnownRecord>) {
            val saved = records.mapTo(HashSet()) { it.peripheral.uppercase() }
            this.records = records + this.records.filterNot { it.peripheral.uppercase() in saved }
        }
        override suspend fun forget(peripheral: String) {
            records = records.filterNot { it.peripheral.equals(peripheral, ignoreCase = true) }
        }
        override suspend fun things(peripheral: String): List<String> =
            records.filter { it.peripheral.equals(peripheral, ignoreCase = true) }.flatMap { listOf(it.thing) + it.olderThings }
    }

    private var clock = 1_000_000L
    private var changes = 0

    private fun settings(storage: AutoSyncStorage = Memory(), status: Long = 0) =
        AutoSyncSettings(storage, { clock }, { status }, { it() }, { changes++ })

    private fun devices() = DevicesBridge(CompanionState(), emptyFlow(), Records(), { clock }, {}, {}, {}, {}, { _, _ -> }, { _, _ -> }).also {
        it.sensorOpened(a, "Kitchen", "st-a", "aabbccddeeff")
        it.sensorOpened(b, "Garden", "st-b", "112233445566")
    }

    @Test
    fun storeRoundTripsAndDropsDamagedLines() {
        val entries = listOf(AutoSyncEntry(a, null), AutoSyncEntry(b, 42))
        assertEquals(entries, IosAutoSync.decode(IosAutoSync.encode(entries)))
        assertEquals(listOf(AutoSyncEntry(a, 7)), IosAutoSync.decode("${a.lowercase()}\t7\nnot-an-id\t1\n$a\t9\nbroken"))
        assertTrue(IosAutoSync.decode(null).isEmpty())
        val woken = listOf(AutoSyncEntry(a, 5, 9), AutoSyncEntry(b, null, null))
        assertEquals(woken, IosAutoSync.decode(IosAutoSync.encode(woken)))
        val refused = listOf(AutoSyncEntry(a, 5, 9, refused = true), AutoSyncEntry(b, null))
        assertEquals(refused, IosAutoSync.decode(IosAutoSync.encode(refused)))
    }

    /** Another board answers at a known address. Bluetooth is asked once, not every period. */
    @Test
    fun aSensorRefusedOverBluetoothIsNotDialledThereAgain() = runTest {
        val s = settings()
        s.set(a, true)
        val devices = devices()
        val steps = mutableListOf<String?>()
        val bridge = BackgroundSyncBridge(
            devices = devices,
            settings = s,
            scope = this,
            browse = { _, done -> done(emptyList(), emptyList()) },
            sync = { _, wifi, done ->
                steps += wifi
                assertFalse(devices.sensorOpened(a, "Other", "st-other", "665544332211").accepted)
                done(BackgroundSteps.skipped("connect failed"))
            },
            isOwned = { false },
            log = {},
            canRecord = { true },
        )
        repeat(2) {
            bridge.runDue(null) {}
            testScheduler.advanceUntilIdle()
            clock += BackgroundSyncPolicy.PERIOD_MS
        }
        assertEquals(listOf<String?>(null), steps)
        assertEquals(emptyList(), s.armable(null), "no pending connect waits for it either")

        assertTrue(devices.sensorOpened(a, "Kitchen", "st-a", "aabbccddeeff").accepted)
        assertEquals(listOf(a), s.armable(null))
    }

    @Test
    fun switchKeepsTheLastRunAndForgets() {
        val storage = Memory()
        val s = settings(storage)
        assertFalse(s.isOn(a))
        s.set(a.lowercase(), true)
        assertTrue(s.isOn(a))
        assertEquals(1, changes)
        s.markRun(setOf(a))
        s.set(a, true)
        assertEquals(clock, IosAutoSync.decode(storage.text).single().lastRunMs)
        assertFalse(s.isDue(a))
        clock += BackgroundSyncPolicy.PERIOD_MS
        assertTrue(s.isDue(a))
        s.forget(a)
        assertFalse(s.isOn(a))
        assertEquals(emptyList(), settings(storage).enabledPeripherals())
    }

    @Test
    fun onlyANeverAskedStatusPrompts() {
        assertTrue(AutoSyncAsk.shouldAsk(AccessStatus.NOT_DETERMINED))
        assertFalse(AutoSyncAsk.shouldAsk(AccessStatus.GRANTED))
        assertFalse(AutoSyncAsk.shouldAsk(AccessStatus.DENIED))
        assertFalse(AutoSyncAsk.shouldAsk(AccessStatus.RESTRICTED))
        assertEquals(AccessStatus.GRANTED, settings(status = 2).notificationAccess())
    }

    @Test
    fun bytesReadLikeFiles() {
        assertEquals("512 B", IosAutoSync.bytes(512))
        assertEquals("1.5 KiB", IosAutoSync.bytes(1536))
        assertEquals("2.00 MiB", IosAutoSync.bytes(2L * 1024 * 1024))
    }

    @Test
    fun dueRunTriesOnlyEnabledDueSensorsAndRecordsThem() = runTest {
        val s = settings()
        s.set(a, true)
        s.set(b, true)
        s.markRun(setOf(b))
        val synced = mutableListOf<Pair<String, String?>>()
        var browsed = 0
        val bridge = BackgroundSyncBridge(
            devices = devices(),
            settings = s,
            scope = this,
            browse = { _, done ->
                browsed++
                done(emptyList(), emptyList())
            },
            sync = { id, wifi, done ->
                synced += id to wifi
                done(BackgroundStepResult(0, 0, 0, null, false))
            },
            isOwned = { false },
            log = {},
            canRecord = { true },
        )
        var summary: BackgroundRunSummary? = null
        val handle = bridge.runDue(null) { summary = it }
        assertEquals(1, handle.total)
        testScheduler.advanceUntilIdle()
        // b ran this period. a has no Wi-Fi credential, so no browse, straight to its bond.
        assertEquals(listOf<Pair<String, String?>>(a to null), synced)
        assertEquals(0, browsed)
        val done = assertNotNull(summary)
        assertFalse(done.notify)
        assertFalse(done.retry)
        assertFalse(s.isDue(a))
    }

    @Test
    fun aRunThatCannotRecordOpensNoLinkAndAsksForNoRetry() = runTest {
        val s = settings()
        s.set(a, true)
        var links = 0
        var tries = 0
        val bridge = BackgroundSyncBridge(
            devices = devices(),
            settings = s,
            scope = this,
            browse = { _, done ->
                links++
                done(emptyList(), emptyList())
            },
            sync = { _, _, done ->
                links++
                done(BackgroundStepResult(0, 0, 0, null, false))
            },
            isOwned = { false },
            log = {},
            canRecord = {
                tries++
                false
            },
        )
        var summary: BackgroundRunSummary? = null
        bridge.runWake(a) { summary = it }
        testScheduler.advanceUntilIdle()
        assertEquals(1, tries)
        assertEquals(0, links)
        val done = assertNotNull(summary)
        assertFalse(done.notify)
        assertFalse(done.retry)
        assertTrue(s.isDue(a), "the sensor is collected once the database opens")
        assertFalse(s.shouldWake(a), "the same sensor does not wake the app again within the period")
    }

    @Test
    fun ownedOrSkippedSensorsStayDue() = runTest {
        val s = settings()
        s.set(a, true)
        s.set(b, true)
        val bridge = BackgroundSyncBridge(
            devices = devices(),
            settings = s,
            scope = this,
            browse = { _, done -> done(emptyList(), emptyList()) },
            sync = { id, _, done -> done(BackgroundStepResult(0, 0, 0, "connect failed", false)) },
            isOwned = { it == a },
            log = {},
            canRecord = { true },
        )
        var summary: BackgroundRunSummary? = null
        bridge.runDue(null) { summary = it }
        testScheduler.advanceUntilIdle()
        assertNotNull(summary)
        assertTrue(s.isDue(a))
        assertTrue(s.isDue(b))
        // A second request while idle again runs, a cancelled one never reports.
        summary = null
        bridge.runDue(listOf(b)) { summary = it }.cancel()
        testScheduler.advanceUntilIdle()
        assertNull(summary)
    }

    @Test
    fun aCancelledStepClosesOnlyALinkItOpenedOrAnyOffScreen() {
        // #302. A step that adopted the user's link leaves it open while the app is on screen.
        assertFalse(BackgroundSteps.cancelClosesLink(opened = false, foreground = true))
        assertTrue(BackgroundSteps.cancelClosesLink(opened = true, foreground = true))
        assertTrue(BackgroundSteps.cancelClosesLink(opened = false, foreground = false))
        assertTrue(BackgroundSteps.cancelClosesLink(opened = true, foreground = false))
    }

    @Test
    fun stepResultsFollowTheSyncEnd() {
        val done = BackgroundSteps.ended(SyncResult(SyncEnd.COMPLETE, 4, 3, 0), 2048)
        assertEquals(3, done.newFiles)
        assertEquals(2048, done.newBytes)
        assertNull(done.skipped)
        assertFalse(done.incomplete)
        // Lost links keep what they saved and ask for a retry.
        val lost = BackgroundSteps.ended(SyncResult(SyncEnd.LINK_LOST, 4, 1, 0), 10)
        assertEquals(1, lost.newFiles)
        assertTrue(lost.incomplete)
        assertTrue(BackgroundSteps.lost().incomplete)
        // Nothing was sent, so the next link is tried and the sensor stays due.
        assertEquals("in use", BackgroundSteps.ended(SyncResult(SyncEnd.IN_USE, 0, 0, 0), 0).skipped)
        assertNotNull(BackgroundSteps.ended(SyncResult(SyncEnd.AUTH_FAILED, 0, 0, 0), 0).skipped)
        // A fault outside one file still shows in the summary.
        assertEquals(1, BackgroundSteps.ended(SyncResult(SyncEnd.FAILED, 2, 0, 0), 0).failures)
        assertEquals(2, BackgroundSteps.ended(SyncResult(SyncEnd.FILES_NOT_SAVED, 5, 3, 2), 0).failures)
    }

    @Test
    fun deviceForFindsTheHardwareId() {
        val d = devices()
        assertEquals("aabbccddeeff", d.deviceFor(a.lowercase()))
        assertNull(d.deviceFor("33333333-3333-3333-3333-333333333333"))
    }

    private fun bridge(s: AutoSyncSettings, scope: CoroutineScope, synced: MutableList<String>, step: (String) -> BackgroundStepResult) =
        BackgroundSyncBridge(
            devices = devices(),
            settings = s,
            scope = scope,
            browse = { _, done -> done(emptyList(), emptyList()) },
            sync = { id, _, done ->
                synced += id
                done(step(id))
            },
            isOwned = { false },
            log = {},
            canRecord = { true },
        )

    @Test
    fun aLostStepIsRetriedAfterTheBackoff() = runTest {
        val s = settings()
        s.set(a, true)
        val synced = mutableListOf<String>()
        var lose = true
        val bridge = bridge(s, this, synced) { if (lose) BackgroundSteps.lost() else BackgroundStepResult(0, 0, 0, null, false) }
        var summary: BackgroundRunSummary? = null
        bridge.runDue(null) { summary = it }
        testScheduler.advanceUntilIdle()
        assertTrue(assertNotNull(summary).retry)
        // A lost step is not a run, so the backed-off retry still finds the sensor due.
        assertTrue(s.isDue(a))
        clock += BackgroundSyncPolicy.backoffMs(0)
        lose = false
        summary = null
        bridge.runDue(null) { summary = it }
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(a, a), synced)
        assertFalse(assertNotNull(summary).retry)
        assertFalse(s.isDue(a))
    }

    @Test
    fun skippedAndBrokenStepsStayDue() {
        val s = settings()
        s.set(a, true)
        s.set(b, true)
        val report = BackgroundSyncReport(
            listOf(
                DeviceRunReport(
                    IosSyncDevice(a, null, null, false),
                    emptyList(),
                    BackgroundSyncResult(a, null, null, 1, 1, 0),
                ),
                DeviceRunReport(
                    IosSyncDevice(b, null, null, false),
                    emptyList(),
                    BackgroundSyncResult(b, null, null, 1, 1, 0),
                    error = IllegalStateException("reset"),
                ),
            ),
        )
        assertEquals(setOf(a), IosAutoSync.finished(report))
    }

    @Test
    fun armFilterSkipsSensorsWokenThisPeriod() {
        val s = settings()
        s.set(a, true)
        s.set(b, true)
        assertEquals(listOf(a, b), s.armable(null))
        // The sensor whose wake is finishing is never armed again inside it.
        assertEquals(listOf(b), s.armable(a.lowercase()))
        // A wake whose steps keep skipping still counts, so a sensor in range waits a period.
        s.markWake(a)
        assertEquals(listOf(b), s.armable(null))
        assertFalse(s.shouldWake(a))
        assertTrue(s.isDue(a))
        // A sensor that ran this period is not due, so it is not armed either.
        s.markRun(setOf(b))
        assertTrue(s.armable(null).isEmpty())
        clock += BackgroundSyncPolicy.PERIOD_MS
        assertEquals(listOf(a, b), s.armable(null))
        assertTrue(s.shouldWake(a))
    }

    @Test
    fun aWakeIsRecordedWhateverItsOutcome() = runTest {
        val s = settings()
        s.set(a, true)
        s.set(b, true)
        val synced = mutableListOf<String>()
        val bridge = bridge(s, this, synced) { BackgroundSteps.skipped("busy") }
        bridge.runWake(a) {}
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(a), synced)
        assertTrue(s.isDue(a))
        assertEquals(listOf(b), s.armable(null))
    }
}
