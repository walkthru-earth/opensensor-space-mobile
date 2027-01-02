package space.opensensor.today

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import space.opensensor.data.DeviceMessage
import space.opensensor.data.SyncProgress
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.protocol.DeviceConfig
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.DeviceStatus
import space.opensensor.data.sync.GpsSights
import space.opensensor.data.sync.GpsState
import space.opensensor.settings.DetailLevel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

private class FakeSource(connection: ConnectionState = ConnectionState.Ready(247), status: DeviceStatus? = null) : TodaySource {
    override val snapshot = MutableStateFlow(TodaySnapshot(address = "AA", connection = connection, status = status))
    override val notices = MutableSharedFlow<DeviceMessage>(extraBufferCapacity = 8)
    val calls = mutableListOf<String>()

    override fun sync() {
        calls += "sync"
    }

    override fun flush() {
        calls += "flush"
    }

    override fun stopSync() {
        calls += "stopSync"
    }

    override fun reconnect() {
        calls += "reconnect"
    }

    override fun disconnect() {
        calls += "disconnect"
    }

    override suspend fun peekLocation(): DeviceConfig? {
        calls += "peekLocation"
        return null
    }
}

/** A logger with no UTC anchor, the case where Smart Sync wants this phone's time. */
private val clockMissing = DeviceStatus(utc = 0, clockSource = 0)

@OptIn(ExperimentalCoroutinesApi::class)
class TodayControllerTest {
    init {
        installAir()
    }

    private fun TestScope.controller(
        source: FakeSource,
        level: DetailLevel = DetailLevel.SIMPLE,
    ): TodayController {
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        return TodayController(scope, source, MutableStateFlow(level))
    }

    @Test
    fun thePageIsCalledByTheNicknameAndElseByTheSensor() = runTest {
        val source = FakeSource()
        source.snapshot.update { it.copy(name = "OS-1a2b") }
        val nickname = MutableStateFlow<String?>(null)
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        val c = TodayController(scope, source, MutableStateFlow(DetailLevel.SIMPLE), nickname = nickname)
        assertEquals("OS-1a2b", c.state.value.shownName)
        nickname.value = "Bedroom"
        assertEquals("Bedroom", c.state.value.shownName)
        assertEquals("OS-1a2b", c.state.value.snapshot.name)
    }

    @Test
    fun flushIsSentOnlyAfterConfirm() = runTest {
        val source = FakeSource()
        val c = controller(source)
        c.requestFlush()
        assertEquals(TodayDialog.Flush, c.dialog.value)
        assertEquals(emptyList(), source.calls)
        c.confirm()
        assertEquals(listOf("flush"), source.calls)
    }

    @Test
    fun dismissSendsNothing() = runTest {
        val source = FakeSource()
        val c = controller(source)
        c.dismiss()
        c.requestFlush()
        c.dismiss()
        c.confirm()
        assertNull(c.dialog.value)
        assertEquals(emptyList(), source.calls)
    }

    @Test
    fun forgetAsksFirstAndNeedsNoLink() = runTest {
        val source = FakeSource(connection = ConnectionState.Connecting)
        val c = controller(source)
        c.requestForget()
        assertEquals(TodayDialog.Forget, c.dialog.value)
        c.confirm()
        assertNull(c.dialog.value)
        // The host forgets, the controller sends nothing to the device.
        assertEquals(emptyList(), source.calls)
    }

    @Test
    fun commandsWaitForAReadyLink() = runTest {
        val source = FakeSource(connection = ConnectionState.Connecting)
        val c = controller(source)
        c.requestFlush()
        c.smartSync()
        assertNull(c.dialog.value)
        assertEquals(emptyList(), source.calls)
    }

    @Test
    fun syncNeverAsksAboutTheClock() = runTest {
        for (status in listOf(clockMissing, DeviceStatus(utc = 1, clockSource = 1))) {
            val source = FakeSource(status = status)
            val c = controller(source)
            c.smartSync()
            assertNull(c.dialog.value)
            assertEquals(listOf("sync"), source.calls)
        }
    }

    @Test
    fun aRunningSyncIsNotStartedAgain() = runTest {
        val source = FakeSource()
        source.snapshot.value = source.snapshot.value.copy(sync = SyncProgress(running = true))
        controller(source).smartSync()
        assertEquals(emptyList(), source.calls)
    }

    @Test
    fun syncAndFlushWaitForTheFileList() = runTest {
        val source = FakeSource()
        val c = controller(source)
        source.snapshot.value = source.snapshot.value.copy(listing = true)
        c.smartSync()
        c.requestFlush()
        assertNull(c.dialog.value)
        assertEquals(emptyList(), source.calls)
        source.snapshot.value = source.snapshot.value.copy(listing = false)
        c.smartSync()
        assertEquals(listOf("sync"), source.calls)
    }

    @Test
    fun flushWaitsWhileASyncRunsOrBackgroundWorkHoldsTheDevice() = runTest {
        val source = FakeSource()
        val c = controller(source)
        source.snapshot.value = source.snapshot.value.copy(sync = SyncProgress(running = true))
        c.requestFlush()
        assertNull(c.dialog.value)
        source.snapshot.value = source.snapshot.value.copy(sync = SyncProgress(), heldInBackground = true)
        c.requestFlush()
        c.smartSync()
        assertNull(c.dialog.value)
        assertEquals(emptyList(), source.calls)
    }

    @Test
    fun stopReachesTheSourceOnlyForThisPhonesRunningSync() = runTest {
        val source = FakeSource()
        val c = controller(source)
        c.stopSync()
        source.snapshot.value = source.snapshot.value.copy(sync = SyncProgress(running = true), heldInBackground = true)
        c.stopSync()
        assertEquals(emptyList(), source.calls)
        source.snapshot.value = source.snapshot.value.copy(heldInBackground = false)
        c.stopSync()
        assertEquals(listOf("stopSync"), source.calls)
    }

    @Test
    fun stateFollowsTheSettingsStore() = runTest {
        val source = FakeSource()
        val level = MutableStateFlow(DetailLevel.SIMPLE)
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        val c = TodayController(scope, source, level)
        level.value = DetailLevel.DEVELOPER
        assertEquals(DetailLevel.DEVELOPER, c.state.value.level)
    }

    @Test
    fun reconnectAndDisconnectGoToTheSource() = runTest {
        val source = FakeSource(connection = ConnectionState.Disconnected)
        val c = controller(source)
        c.reconnect()
        c.disconnect()
        assertEquals(listOf("reconnect", "disconnect"), source.calls)
    }

    private val moving = DeviceConfig.parse("""{"location":{"gnss_cell":""},"thing":{"mobility":"moving"}}""")

    @Test
    fun theGpsOfThisSensorShowsOnlyWhileTheLinkIsReady() = runTest {
        val sights = GpsSights()
        val source = FakeSource().apply { snapshot.update { it.copy(info = DeviceInfo(thing = "thing-1")) } }
        val c = TodayController(CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)), source, MutableStateFlow(DetailLevel.SIMPLE), sights = sights.all)
        sights.record("thing-2", moving, 1)
        assertNull(c.state.value.gps, "another sensor")
        sights.record("thing-1", moving, 1)
        assertEquals(GpsState.SEARCHING, c.state.value.gps?.state)
        source.snapshot.update { it.copy(connection = ConnectionState.Disconnected) }
        assertNull(c.state.value.gps)
    }

    @Test
    fun theGpsIsReadWhileTodayShowsAndNothingElseUsesTheLink() = runTest {
        val source = FakeSource().apply { snapshot.update { it.copy(listing = true) } }
        val c = controller(source)
        advanceTimeBy(60_000)
        c.show(true)
        advanceTimeBy(60_000)
        assertEquals(emptyList(), source.calls, "the file list is read")
        source.snapshot.update { it.copy(listing = false) }
        runCurrent()
        assertEquals(listOf("peekLocation"), source.calls)
        c.show(false)
        advanceTimeBy(600_000)
        assertEquals(1, source.calls.size)
    }
}
