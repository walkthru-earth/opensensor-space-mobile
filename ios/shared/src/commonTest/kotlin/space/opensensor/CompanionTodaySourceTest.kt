package space.opensensor

import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import space.opensensor.collection.SyncEndReason
import space.opensensor.data.DeviceContinuityPolicy
import space.opensensor.data.DeviceMessage
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.ble.TransportKind
import space.opensensor.data.history.TodaySoFar
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics
import space.opensensor.today.SyncMood
import space.opensensor.today.TodayArchive
import space.opensensor.today.syncMood
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class CompanionTodaySourceTest {
    init {
        AirFamily.install()
    }

    private class Calls {
        val list = mutableListOf<String>()
        val actions = CompanionLinkActions(
            syncFiles = { list += "sync" },
            command = { _, command -> list += command.name },
            connect = { list += "connect $it" },
            disconnect = { list += "disconnect" },
            cancelSync = { list += "cancel $it" },
        )
    }

    private fun TestScope.source(
        state: CompanionState,
        calls: Calls,
        notices: MutableList<DeviceMessage>,
        todaySoFar: Flow<TodaySoFar?> = flowOf(null),
        thingFor: (String) -> String? = { null },
    ): CompanionTodaySource {
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        state.clock = { 1_000L }
        val source = CompanionTodaySource(scope, state, "device", MutableStateFlow(emptyList()), todaySoFar, calls.actions, thingFor)
        scope.launch { source.notices.collect { notices += it } }
        return source
    }

    private fun connected(status: String? = null): CompanionState = CompanionState().also {
        it.deviceFound("device", "OS-kitchen", -60)
        it.connectionStarted("device")
        assertTrue(it.receiveInfo("{\"proto\":3,\"dev\":\"112233445566\",\"thing\":\"st\"}"))
        if (status != null) it.receiveStatus(status)
    }

    private fun settle(scope: TestScope) {
        Snapshot.sendApplyNotifications()
        scope.runCurrent()
    }

    @Test fun mapsTheCompanionStateWithMissingReadingsLeftNull() = runTest {
        val state = connected()
        val source = source(state, Calls(), mutableListOf())
        settle(this)
        val snapshot = source.snapshot.value
        assertEquals("device", snapshot.address)
        assertEquals("OS-kitchen", snapshot.name)
        assertEquals(ConnectionState.Ready(0), snapshot.connection)
        assertEquals(TransportKind.BLE, snapshot.transport)
        assertEquals("st", snapshot.info?.thing)
        assertNull(snapshot.status)
        assertNull(snapshot.live)
        assertNull(snapshot.liveAtEpochMs)
        state.receiveLive("{\"st\":4,\"pm25\":12.0}")
        settle(this)
        assertEquals(12.0, source.snapshot.value.live?.get("pm25"))
        assertEquals(1_000L, source.snapshot.value.liveAtEpochMs)
        state.connectionClosedNoticed(CompanionNotice.DISCONNECTED)
        settle(this)
        assertEquals(ConnectionState.Disconnected, source.snapshot.value.connection)
        assertNull(source.snapshot.value.transport)
    }

    @Test fun knownSensorUsesAuthenticatedLanSnapshotWithoutBluetooth() = runTest {
        val state = CompanionState()
        val calls = Calls()
        val source = source(state, calls, mutableListOf(), thingFor = { "st" })
        state.lanSessionNoticed("OS-kitchen", true, false, CompanionNotice.LAN_CONNECTED, 0, 0, 0, 0.0)
        state.lanInfoReceived("OS-kitchen", "{\"proto\":3,\"dev\":\"112233445566\",\"thing\":\"st\"}")
        state.lanStatusReceived("OS-kitchen", "{\"utc\":1,\"clk\":1}")
        state.lanReadingReceived("OS-kitchen", "{\"st\":4,\"pm25\":12.0}")
        settle(this)

        assertEquals(ConnectionState.Ready(0), source.snapshot.value.connection)
        assertEquals(TransportKind.LAN, source.snapshot.value.transport)
        assertEquals("st", source.snapshot.value.info?.thing)
        assertEquals(12.0, source.snapshot.value.live?.get("pm25"))
        source.sync()
        assertEquals(listOf("sync"), calls.list)

        state.lanSessionNoticed("OS-kitchen", false, false, CompanionNotice.LAN_DISCONNECTED, 0, 0, 0, 0.0)
        settle(this)
        assertEquals(ConnectionState.Disconnected, source.snapshot.value.connection)
    }

    @Test fun lanHandshakeIsNotCollectionAndCompletionStaysOnToday() = runTest {
        val state = CompanionState()
        val source = source(state, Calls(), mutableListOf(), thingFor = { "st" })
        state.lanSessionNoticed("OS-kitchen", true, true, CompanionNotice.LAN_CONNECTING, 0, 0, 0, 0.0)
        state.lanInfoReceived("OS-kitchen", "{\"proto\":3,\"dev\":\"112233445566\",\"thing\":\"st\"}")
        settle(this)
        assertFalse(source.snapshot.value.sync.running, "a busy handshake is not file collection")

        state.lanSyncStarted("OS-kitchen")
        settle(this)
        assertTrue(source.snapshot.value.sync.running)
        assertTrue(source.snapshot.value.sync.startedAtEpochMs != null)

        state.lanSyncFinished("OS-kitchen", true, SyncResult(SyncEnd.COMPLETE, 1, 1, 0))
        settle(this)
        assertFalse(source.snapshot.value.sync.running)
        assertTrue(source.snapshot.value.sync.finishedAtEpochMs != null)
        state.lanSessionNoticed("OS-kitchen", false, false, CompanionNotice.LAN_DISCONNECTED, 1, 1, 1024, 0.0)
        settle(this)
        assertTrue(source.snapshot.value.sync.finishedAtEpochMs != null, "completion remains visible after the socket closes")
    }

    @Test fun theRunningSyncShowsWhileBothLinksAreOpen() = runTest {
        val state = connected()
        val source = source(state, Calls(), mutableListOf(), thingFor = { "st" })
        state.lanSessionNoticed("OS-kitchen", true, false, CompanionNotice.LAN_CONNECTED, 0, 0, 0, 0.0)
        state.lanInfoReceived("OS-kitchen", "{\"proto\":3,\"dev\":\"112233445566\",\"thing\":\"st\"}")
        state.bluetoothSyncStarted()
        state.bluetoothSyncProgressed(SyncProgress(12, 53, 0, 0, 0.0))
        settle(this)
        assertTrue(source.snapshot.value.sync.running)
        assertEquals(53, source.snapshot.value.sync.filesTotal)

        state.bluetoothSyncFinished(SyncResult(SyncEnd.COMPLETE, 53, 53, 0))
        state.lanSyncStarted("OS-kitchen")
        state.lanSessionNoticed("OS-kitchen", true, true, CompanionNotice.LAN_SYNCING, 2, 7, 0, 0.0)
        settle(this)
        assertTrue(source.snapshot.value.sync.running)
        assertEquals(7, source.snapshot.value.sync.filesTotal)
    }

    @Test fun onlyAWholeRunWithoutAFailureSavedAllFiles() = runTest {
        val state = connected()
        state.bluetoothSyncStarted()
        assertFalse(state.runFor("device", "st").savedAll)
        state.bluetoothSyncFinished(SyncResult(SyncEnd.COMPLETE, 1, 1, 0, whole = false))
        assertFalse(state.runFor("device", "st").savedAll, "one file from Files")
        state.bluetoothSyncStarted()
        state.bluetoothSyncFinished(SyncResult(SyncEnd.COMPLETE, 53, 53, 0))
        assertTrue(state.runFor("device", "st").savedAll)
        state.bluetoothSyncStarted()
        state.bluetoothSyncFinished(SyncResult(SyncEnd.FILES_NOT_SAVED, 53, 51, 2))
        assertFalse(state.runFor("device", "st").savedAll)
    }

    @Test fun theSyncThatEndedLastShowsWhileBothLinksAreOpen() = runTest {
        val state = connected()
        val source = source(state, Calls(), mutableListOf(), thingFor = { "st" })
        var now = 1_000L
        state.clock = { now }
        state.lanSessionNoticed("OS-kitchen", true, false, CompanionNotice.LAN_CONNECTED, 0, 0, 0, 0.0)
        state.lanInfoReceived("OS-kitchen", "{\"proto\":3,\"dev\":\"112233445566\",\"thing\":\"st\"}")
        state.bluetoothSyncStarted()
        state.bluetoothSyncProgressed(SyncProgress(51, 53, 0, 0, 0.0))
        state.bluetoothSyncFinished(SyncResult(SyncEnd.FILES_NOT_SAVED, 53, 51, 2))
        settle(this)
        assertEquals(1_000L, source.snapshot.value.sync.finishedAtEpochMs, "no Wi-Fi sync ran yet")
        assertEquals(2, source.snapshot.value.sync.failures.size)

        now = 2_000L
        state.lanSyncStarted("OS-kitchen")
        state.lanSessionNoticed("OS-kitchen", true, true, CompanionNotice.LAN_SYNCING, 2, 2, 0, 0.0)
        state.lanSyncFinished("OS-kitchen", true, SyncResult(SyncEnd.COMPLETE, 2, 2, 0))
        settle(this)
        assertEquals(2_000L, source.snapshot.value.sync.finishedAtEpochMs)
        assertEquals(2, source.snapshot.value.sync.filesTotal)

        state.lanSessionNoticed("OS-kitchen", false, false, CompanionNotice.LAN_DISCONNECTED, 2, 2, 0, 0.0)
        settle(this)
        assertEquals(2_000L, source.snapshot.value.sync.finishedAtEpochMs, "also when Wi-Fi closed since")
        assertEquals(2, source.snapshot.value.sync.filesTotal)

        now = 3_000L
        state.bluetoothSyncStarted()
        state.bluetoothSyncProgressed(SyncProgress(1, 1, 0, 0, 0.0))
        state.bluetoothSyncFinished(SyncResult(SyncEnd.COMPLETE, 1, 1, 0))
        settle(this)
        assertEquals(3_000L, source.snapshot.value.sync.finishedAtEpochMs)
        assertEquals(1, source.snapshot.value.sync.filesTotal)
    }

    /** A Wi-Fi sync that ended at 1_000, then a Bluetooth sync that lost its link at 2_000. */
    private fun lostAfterWifi() = connected().also { state ->
        var now = 1_000L
        state.clock = { now }
        state.lanSessionNoticed("OS-kitchen", true, false, CompanionNotice.LAN_CONNECTED, 0, 0, 0, 0.0)
        state.lanInfoReceived("OS-kitchen", "{\"proto\":3,\"dev\":\"112233445566\",\"thing\":\"st\"}")
        state.lanSyncStarted("OS-kitchen")
        state.lanSyncFinished("OS-kitchen", true, SyncResult(SyncEnd.COMPLETE, 2, 2, 0))
        state.lanSessionNoticed("OS-kitchen", false, false, CompanionNotice.LAN_DISCONNECTED, 2, 2, 0, 0.0)
        now = 2_000L
        state.bluetoothSyncStarted()
        state.bluetoothSyncProgressed(SyncProgress(12, 53, 0, 0, 0.0))
        state.bluetoothSyncClosed(SyncResult(SyncEnd.LINK_LOST, 53, 12, 0))
    }

    @Test fun aBluetoothSyncThatLostItsLinkStaysTheLastOneUntilANewRun() {
        val state = lostAfterWifi()
        val lost = state.runFor("device", "st")
        assertEquals(2_000L, lost.finishedAtEpochMs, "the Wi-Fi sync before it never shows as the last one")
        assertEquals(SyncEndReason.LINK_LOST, lost.endReason)
        assertEquals(12, lost.filesDone)
        assertEquals(53, lost.filesTotal)
        assertEquals(SyncMood.FAILED, syncMood(lost, TodayArchive()))

        state.connectionStarted("DEVICE")
        assertEquals(SyncEndReason.LINK_LOST, state.runFor("device", "st").endReason, "the same sensor again keeps it")

        state.bluetoothSyncStarted()
        val running = state.runFor("device", "st")
        assertTrue(running.running)
        assertEquals(0, running.filesTotal)
        assertNull(running.endReason)
    }

    @Test fun aLostBluetoothSyncNeverShowsForAnotherSensorAndNotAgainAfterIt() {
        val state = lostAfterWifi()
        assertNull(state.runFor("other", "st2").finishedAtEpochMs)
        state.connectionStarted("other")
        assertNull(state.runFor("other", "st2").finishedAtEpochMs)
        assertEquals(1_000L, state.runFor("device", "st").finishedAtEpochMs)
        state.connectionClosedNoticed(CompanionNotice.DISCONNECTED)
        state.connectionStarted("device")
        assertEquals(1_000L, state.runFor("device", "st").finishedAtEpochMs, "another sensor was open since")
    }

    @Test fun aForgottenSensorKeepsNoSyncEnd() {
        val state = lostAfterWifi()
        state.sensorForgotten("DEVICE")
        assertNull(state.runFor("device", null).finishedAtEpochMs)
        // The end of a run that Forget cancelled comes late.
        state.bluetoothSyncClosed(SyncResult(SyncEnd.STOPPED, 53, 12, 0))
        assertNull(state.runFor("device", null).finishedAtEpochMs)
    }

    @Test fun aRunThatWaitsForItsLinkNeverShowsForAnotherSensor() {
        val state = connected()
        state.bluetoothSyncStarted()
        state.bluetoothSyncProgressed(SyncProgress(2, 5, 10, 10, 5.0))
        state.bluetoothReconnecting(CompanionNotice.SENSOR_DISCONNECTED)
        state.connectionStarted("other")
        assertFalse(state.runFor("other", "st2").running)
        assertTrue(state.runFor("device", "st").running)
    }

    @Test fun aRunThatStartsWithoutALinkShowsOnceItsSensorIsDialled() {
        val state = CompanionState()
        state.bluetoothSyncStarted()
        assertFalse(state.runFor("device", "st").running)
        state.connectionStarted("device")
        assertTrue(state.runFor("device", "st").running)
    }

    @Test fun aWifiSyncThatWaitsForItsLinkKeepsItsCount() = runTest {
        val state = CompanionState()
        val source = source(state, Calls(), mutableListOf(), thingFor = { "st" })
        state.lanSessionNoticed("OS-kitchen", true, false, CompanionNotice.LAN_CONNECTED, 0, 0, 0, 0.0)
        state.lanInfoReceived("OS-kitchen", "{\"proto\":3,\"dev\":\"112233445566\",\"thing\":\"st\"}")
        state.lanSyncStarted("OS-kitchen")
        state.lanSessionNoticed("OS-kitchen", true, true, CompanionNotice.LAN_SYNCING, 2, 7, 0, 0.0)
        state.lanSessionNoticed("OS-kitchen", false, true, CompanionNotice.LAN_PAUSED, 2, 7, 0, 0.0)
        settle(this)
        assertTrue(source.snapshot.value.sync.running)
        assertEquals(2, source.snapshot.value.sync.filesDone)
        assertEquals(7, source.snapshot.value.sync.filesTotal)
    }

    @Test fun closedLanSyncNeverLooksCaughtUp() = runTest {
        val state = CompanionState()
        val source = source(state, Calls(), mutableListOf(), thingFor = { "st" })
        state.lanSessionNoticed("OS-kitchen", true, false, CompanionNotice.LAN_CONNECTED, 0, 0, 0, 0.0)
        state.lanInfoReceived("OS-kitchen", "{\"proto\":3,\"dev\":\"112233445566\",\"thing\":\"st\"}")
        state.lanSyncStarted("OS-kitchen")
        settle(this)
        state.lanSyncStopped("OS-kitchen")
        state.lanSessionNoticed("OS-kitchen", false, false, CompanionNotice.LAN_DISCONNECTED, 0, 0, 0, 0.0)
        settle(this)
        assertFalse(source.snapshot.value.sync.running)
        assertEquals(SyncEndReason.LINK_LOST, source.snapshot.value.sync.endReason, "a closed socket cannot report All caught up")
        assertEquals(SyncMood.FAILED, syncMood(source.snapshot.value.sync, TodayArchive()))

        state.lanSyncFinished("OS-kitchen", false, SyncResult(SyncEnd.BUSY, 0, 0, 0))
        settle(this)
        assertEquals(SyncEndReason.DEVICE_BUSY, source.snapshot.value.sync.endReason, "the engine result remains after session cleanup")
        assertTrue(source.snapshot.value.sync.failures.isEmpty(), "an early end is a reason, not a fake file failure")
    }

    @Test fun anAnchoredClockSyncsFilesOnly() = runTest {
        val calls = Calls()
        val source = source(connected("{\"utc\":1,\"clk\":1}"), calls, mutableListOf())
        source.sync()
        assertEquals(listOf("sync"), calls.list)
    }

    @Test fun allClockQualitiesDelegateMaintenanceToTheSharedRunner() = runTest {
        for (json in listOf("{\"utc\":0,\"clk\":0}", "{\"utc\":1,\"clk\":2}", "{}")) {
            val calls = Calls()
            val notices = mutableListOf<DeviceMessage>()
            val source = source(connected(json), calls, notices)
            source.sync()
            assertEquals(listOf("sync"), calls.list)
            assertTrue(notices.isEmpty())
        }
    }

    @Test fun aCommandNoticeWaitsForTheLastNativeWrite() = runTest {
        val state = connected("{\"utc\":0,\"clk\":0}")
        val calls = Calls()
        val notices = mutableListOf<DeviceMessage>()
        val source = source(state, calls, notices)
        source.flush()
        state.today.commandStarted()
        state.today.commandEnded(CommandResult(DeviceMessage.Finalized(3, 1)))
        runCurrent()
        assertEquals(listOf("FLUSH"), calls.list)
        assertTrue(notices.isEmpty())
        assertTrue(state.today.busy)
        state.today.linkIdle()
        runCurrent()
        assertEquals(listOf<DeviceMessage>(DeviceMessage.Finalized(3, 1)), notices)
        assertFalse(state.today.busy)
        state.today.linkIdle()
        runCurrent()
        assertEquals(listOf("FLUSH"), calls.list)
    }

    @Test fun nothingIsSentWhileACommandOrSyncRuns() = runTest {
        val state = connected()
        val calls = Calls()
        val notices = mutableListOf<DeviceMessage>()
        val source = source(state, calls, notices)
        state.today.commandStarted()
        source.flush()
        source.sync()
        state.today.commandFinished(CommandResult(DeviceMessage.Finalized(12, 1)))
        state.bluetoothSyncStarted()
        source.flush()
        runCurrent()
        assertTrue(calls.list.isEmpty())
        assertEquals(
            listOf<DeviceMessage>(DeviceMessage.Busy, DeviceMessage.Busy, DeviceMessage.Finalized(12, 1), DeviceMessage.Busy),
            notices,
        )
    }

    @Test fun aRefusedLinkReportsBusy() = runTest {
        val state = CompanionState()
        val notices = mutableListOf<DeviceMessage>()
        source(state, Calls(), notices)
        state.today.commandRefused()
        runCurrent()
        assertEquals(listOf<DeviceMessage>(DeviceMessage.Busy), notices)
    }

    @Test fun reconnectAsksForTheSensorTodayWasOpenedFor() = runTest {
        val calls = Calls()
        val source = source(CompanionState(), calls, mutableListOf())
        source.reconnect()
        // No link to close.
        source.disconnect()
        assertEquals(listOf("connect device"), calls.list)
    }

    @Test fun anotherSensorOnTheLinkLeavesThisTodayClosedAndSilent() = runTest {
        val state = connected("{\"utc\":0,\"clk\":0}")
        state.receiveLive("{\"st\":4,\"pm25\":12.0}")
        val calls = Calls()
        val source = source(state, calls, mutableListOf())
        state.connectionStarted("other")
        assertTrue(state.receiveInfo("{\"proto\":3,\"dev\":\"665544332211\",\"thing\":\"st2\"}"))
        state.receiveLive("{\"st\":4,\"pm25\":30.0}")
        settle(this)
        val snapshot = source.snapshot.value
        assertEquals("device", snapshot.address)
        assertEquals(ConnectionState.Disconnected, snapshot.connection)
        assertNull(snapshot.info)
        assertNull(snapshot.live)
        source.sync()
        source.flush()
        source.disconnect()
        assertTrue(calls.list.isEmpty())
    }

    /** The day comes from the archive of this sensor, and the host picks it by address. */
    @Test fun todaySoFarStaysWhenTheSensorIsAway() = runTest {
        val today = TodaySoFar(30f, 12, 0.5f, AirMetrics.PM25)
        val source = source(CompanionState(), Calls(), mutableListOf(), flowOf(today))
        settle(this)
        assertEquals(ConnectionState.Disconnected, source.snapshot.value.connection)
        assertEquals(today, source.snapshot.value.todaySoFar)
    }

    @Test fun arrivalTimesStayPutWhenTheScreenLooksAgain() = runTest {
        val state = connected()
        var now = 1_000L
        val source = source(state, Calls(), mutableListOf())
        state.clock = { now }
        state.receiveStatus("{\"t\":1}")
        state.receiveLive("{\"st\":4,\"pm25\":12.0}")
        settle(this)
        assertEquals(1_000L, source.snapshot.value.statusAtEpochMs)
        assertEquals(1_000L, source.snapshot.value.liveAtEpochMs)
        // An unrelated change makes Today look again later. The readings did not arrive again.
        now = 9_000L
        state.bluetoothSyncStarted()
        settle(this)
        assertEquals(1_000L, source.snapshot.value.statusAtEpochMs)
        assertEquals(1_000L, source.snapshot.value.liveAtEpochMs)
        assertEquals(9_000L, source.snapshot.value.sync.startedAtEpochMs)
        now = 12_000L
        state.bluetoothSyncFinished(SyncResult(SyncEnd.COMPLETE, 0, 0, 0))
        settle(this)
        now = 20_000L
        state.receiveLive("{\"st\":4,\"pm25\":12.0}")
        settle(this)
        assertEquals(12_000L, source.snapshot.value.sync.finishedAtEpochMs)
        assertEquals(20_000L, source.snapshot.value.liveAtEpochMs, "the same value arriving again is a new reading")
    }

    @Test fun aDroppedLinkUnderARunShowsReconnectingWithItsProgress() = runTest {
        val state = connected()
        val source = source(state, Calls(), mutableListOf())
        state.bluetoothSyncStarted()
        state.bluetoothSyncProgressed(SyncProgress(2, 5, 10, 10, 5.0))
        state.bluetoothReconnecting(CompanionNotice.SENSOR_DISCONNECTED)
        settle(this)
        val snapshot = source.snapshot.value
        assertEquals(ConnectionState.Connecting, snapshot.connection)
        assertTrue(snapshot.sync.running)
        assertEquals(2, snapshot.sync.filesDone)
        assertFalse(snapshot.needsPairingRepair)
    }

    @Test fun aLostBondAsksForPairingRepairUntilANewConnection() = runTest {
        val state = connected()
        val source = source(state, Calls(), mutableListOf())
        state.connectionClosedNoticed(CompanionNotice.PAIRING_REMOVED)
        settle(this)
        assertTrue(source.snapshot.value.connection is ConnectionState.Failed)
        assertTrue(source.snapshot.value.needsPairingRepair)
        state.connectionStarted("device")
        settle(this)
        assertEquals(ConnectionState.Connecting, source.snapshot.value.connection)
        assertFalse(source.snapshot.value.needsPairingRepair)
    }

    private fun CompanionTodaySource.failure(): DeviceMessage? = (snapshot.value.connection as? ConnectionState.Failed)?.message

    @Test fun aNewHardwareIdOnWifiSaysThatBluetoothChecksItUntilBluetoothAnswered() = runTest {
        val state = CompanionState()
        state.lanScanStarted()
        state.lanSensorsFound(listOf("os-kitchen"), listOf("st"))
        val source = source(state, Calls(), mutableListOf(), thingFor = { "st" })
        state.lanIdentityRefused("os-kitchen")
        settle(this)
        val overWifi = DeviceMessage.IdentityRejected(DeviceContinuityPolicy.Reason.HARDWARE_CHANGE_REQUIRES_BLE)
        assertEquals(overWifi, source.failure())
        assertFalse(source.snapshot.value.needsPairingRepair)

        state.connectionStarted("device")
        settle(this)
        assertEquals(ConnectionState.Connecting, source.snapshot.value.connection)
        state.connectionClosedNoticed(CompanionNotice.BLUETOOTH_OFF)
        settle(this)
        assertEquals(overWifi, source.failure(), "Bluetooth did not answer, so the cause stays")

        state.connectionStarted("device")
        assertTrue(state.receiveInfo("{\"proto\":3,\"dev\":\"112233445566\",\"thing\":\"st\"}"))
        state.connectionClosedNoticed(CompanionNotice.DISCONNECTED)
        settle(this)
        assertEquals(ConnectionState.Disconnected, source.snapshot.value.connection)
    }

    @Test fun aSensorRefusedOverBluetoothSaysSoUntilANewConnectionOrForget() = runTest {
        val state = CompanionState()
        val source = source(state, Calls(), mutableListOf())
        state.connectionStarted("device")
        state.connectionClosedNoticed(CompanionNotice.HARDWARE_CHANGED)
        settle(this)
        assertEquals(DeviceMessage.IdentityRejected(DeviceContinuityPolicy.Reason.HARDWARE_CHANGED), source.failure())
        state.sensorForgotten("DEVICE")
        settle(this)
        assertEquals(ConnectionState.Disconnected, source.snapshot.value.connection)
    }
}
