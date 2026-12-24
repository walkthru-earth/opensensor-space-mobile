package space.opensensor

import space.opensensor.collection.SyncEndReason
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.NowReading
import space.opensensor.permissions.AccessStatus
import space.opensensor.permissions.AccessStep
import space.opensensor.permissions.PermissionFlow
import space.opensensor.strings.UiText
import space.opensensor.strings.resources.Res
import space.opensensor.strings.resources.companion_ble_off
import space.opensensor.strings.resources.companion_info_invalid
import space.opensensor.strings.resources.companion_lan_denied
import space.opensensor.strings.resources.companion_lan_waiting
import space.opensensor.strings.resources.companion_live
import space.opensensor.strings.resources.companion_live_unreadable
import space.opensensor.strings.resources.msg_firmware_update_required
import space.opensensor.strings.resources.msg_firmware_update_required_unknown
import space.opensensor.strings.resources.now_waiting
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CompanionStateTest {
    init {
        AirFamily.install()
    }

    /** The bundled Waveshare dictionary, so LIVE has a thing to read through. */
    private val dict = "af5cb12e6541840adcf96908b8c48766f564d10306617aa93329a6cb86492b1c"

    private fun lanConnected(state: CompanionState, name: String, thing: String = "thing-$name") {
        state.lanSessionNoticed(name, true, false, CompanionNotice.LAN_CONNECTED, 0, 0, 0, 0.0)
        state.lanInfoReceived(name, "{\"proto\":3,\"thing\":\"$thing\",\"dev\":\"112233445566\",\"dict\":\"$dict\"}")
    }

    @Test fun pausedCollectionRetainsProgressWithoutShowingAStaleTransferRate() {
        val state = CompanionState()
        state.lanSessionNoticed("a", true, true, CompanionNotice.LAN_SYNCING, 2, 4, 16384, 2048.0)
        state.lanCollectionPaused("a", true)
        state.lanSessionNoticed("a", false, false, CompanionNotice.LAN_PAUSED, 2, 4, 16384, 2048.0)
        val session = state.lanSessions.getValue("a")
        assertEquals(2, session.filesDone)
        assertEquals(4, session.filesTotal)
        assertEquals(16384L, session.bytesDone)
        assertEquals(0.0, session.bytesPerSecond)
        assertFalse(session.busy)
        assertFalse(session.connected)
        assertTrue("a" in state.lanPaused)
        state.lanCollectionPaused("b", true)
        state.lanCollectionPaused("a", false)
        assertFalse("a" in state.lanPaused)
        assertTrue("b" in state.lanPaused)
        assertEquals(2, state.lanSessions.getValue("a").filesDone)
    }

    @Test fun lanTransferRatesAreIndependentAndClearWhenCollectionStops() {
        val state = CompanionState()
        state.lanSessionNoticed("a", true, true, CompanionNotice.LAN_SYNCING, 0, 4, 100, 2048.0)
        state.lanSessionNoticed("b", true, true, CompanionNotice.LAN_SYNCING, 0, 2, 10, 1024.0)
        assertEquals(2048.0, state.lanSessions.getValue("a").bytesPerSecond)
        assertEquals(1024.0, state.lanSessions.getValue("b").bytesPerSecond)
        state.lanSessionNoticed("a", false, false, CompanionNotice.LAN_DISCONNECTED, 0, 0, 0, 2048.0)
        assertEquals(0.0, state.lanSessions.getValue("a").bytesPerSecond)
        for (invalid in listOf(Double.NaN, Double.POSITIVE_INFINITY, -1.0)) {
            state.lanSessionNoticed("b", true, true, CompanionNotice.LAN_SYNCING, 0, 2, 10, invalid)
            assertEquals(0.0, state.lanSessions.getValue("b").bytesPerSecond)
        }
        state.lanSessionNoticed("b", true, false, CompanionNotice.LAN_CONNECTED, 2, 2, 0, 1024.0)
        assertEquals(0.0, state.lanSessions.getValue("b").bytesPerSecond)
    }

    @Test fun lanResultsOnlyApplyToActiveDiscoveryAndAreDeduplicated() {
        val state = CompanionState()
        state.lanScanStarted()
        state.lanDevicesFound(listOf("OS-b", "OS-a", "OS-a"))
        assertEquals(listOf("OS-a", "OS-b"), state.lanDevices)
        state.lanScanStopped()
        state.lanDevicesFound(listOf("late result"))
        assertEquals(listOf("OS-a", "OS-b"), state.lanDevices)
        state.lanScanStarted()
        assertTrue(state.lanDevices.isEmpty())
    }

    @Test fun waitingForLanPermissionKeepsDiscoveryAliveAndDoesNotClearBle() {
        val state = connected()
        state.receiveLive("{\"st\":4,\"pm25\":12.0}")
        state.lanScanStarted()
        state.lanScanWaiting()
        assertTrue(state.lanScanning)
        state.lanScanReady()
        state.lanDevicesFound(listOf("OS-a"))
        assertEquals(listOf("OS-a"), state.lanDevices)
        state.lanScanUnavailable()
        assertFalse(state.lanScanning)
        assertTrue(state.connected)
        assertIs<NowReading.Reading>(state.reading)
    }

    @Test fun localNetworkDenialIsAnExplicitHintThatClearsWhenAccessReturns() {
        val state = CompanionState()
        state.lanScanAccessDenied()
        assertFalse(state.lanAccessDenied)
        state.lanScanStarted()
        state.lanScanWaiting()
        assertFalse(state.lanAccessDenied)
        assertEquals(UiText.of(Res.string.companion_lan_waiting), state.lanMessage)
        state.lanScanAccessDenied()
        assertTrue(state.lanAccessDenied)
        assertTrue(state.lanScanning)
        assertEquals(UiText.of(Res.string.companion_lan_denied), state.lanMessage)
        state.lanScanReady()
        assertFalse(state.lanAccessDenied)
        state.lanScanAccessDenied()
        state.lanScanStarted()
        assertFalse(state.lanAccessDenied)
    }

    @Test fun independentLanSessionsAndLiveReadingsNeverOverwriteEachOther() {
        val state = CompanionState()
        lanConnected(state, "a")
        lanConnected(state, "b")
        state.lanSessionNoticed("a", true, true, CompanionNotice.LAN_SYNCING, 1, 4, 100, 0.0)
        state.lanSessionNoticed("b", true, false, CompanionNotice.LAN_CONNECTED, 0, 0, 0, 0.0)
        state.lanReadingReceived("a", "{\"st\":4,\"pm25\":12.0}")
        state.lanReadingReceived("b", "{\"st\":4,\"pm25\":22.0}")
        assertTrue(state.lanSessions.getValue("a").busy)
        assertFalse(state.lanSessions.getValue("b").busy)
        assertEquals(12.0, (state.lanReadings.getValue("a") as NowReading.Reading).primary)
        state.lanReadingExpired("a")
        assertFalse("a" in state.lanReadings)
        assertEquals(22.0, (state.lanReadings.getValue("b") as NowReading.Reading).primary)
        state.lanReadingReceived("b", "bad JSON")
        assertEquals(NowReading.Waiting, state.lanReadings["b"])
    }

    private fun connected(): CompanionState = CompanionState().also {
        it.connectionStarted("device")
        assertTrue(it.receiveInfo("{\"proto\":3,\"dev\":\"112233445566\",\"dict\":\"$dict\"}"))
    }

    @Test fun disconnectedLanSensorCannotKeepOrRestoreAnOldReading() {
        val state = CompanionState()
        lanConnected(state, "a")
        state.lanReadingReceived("a", "{\"st\":4,\"pm25\":12.0}")
        assertIs<NowReading.Reading>(state.lanReadings["a"])
        state.lanSessionNoticed("a", false, false, CompanionNotice.LAN_DISCONNECTED, 0, 0, 0, 0.0)
        assertFalse("a" in state.lanReadings)
        state.lanReadingReceived("a", "{\"st\":4,\"pm25\":99.0}")
        assertFalse("a" in state.lanReadings)
        state.lanSessionNoticed("a", true, false, CompanionNotice.LAN_CONNECTED, 0, 0, 0, 0.0)
        assertFalse("a" in state.lanReadings)
    }

    @Test fun linkedThingsAreTheBluetoothAndLanLinksThatAreUp() {
        val state = CompanionState()
        assertEquals(emptySet(), state.linkedThings())
        state.connectionStarted("device")
        assertTrue(state.receiveInfo("{\"proto\":3,\"thing\":\"thing-ble\",\"dev\":\"112233445566\",\"dict\":\"$dict\"}"))
        lanConnected(state, "kitchen", thing = "thing-a")
        assertEquals(setOf("thing-ble", "thing-a"), state.linkedThings())
        state.lanSessionNoticed("kitchen", false, false, CompanionNotice.LAN_DISCONNECTED, 0, 0, 0, 0.0)
        state.bluetoothNoticed(false, CompanionNotice.BLUETOOTH_OFF)
        assertEquals(emptySet(), state.linkedThings())
    }

    @Test fun lanTodaySnapshotBelongsOnlyToConnectedThingAndClearsOnClose() {
        val state = CompanionState()
        lanConnected(state, "kitchen", thing = "thing-a")
        state.lanStatusReceived("kitchen", "{\"utc\":1,\"clk\":1}")
        state.lanReadingReceived("kitchen", "{\"st\":4,\"pm25\":12.0}")
        assertEquals("kitchen", state.connectedLanForThing("thing-a"))
        assertNull(state.connectedLanForThing("thing-b"))
        assertEquals("112233445566", state.lanInfo["kitchen"]?.dev)
        assertEquals(12.0, state.lanLive["kitchen"]?.get("pm25"))
        state.lanSessionNoticed("kitchen", false, false, CompanionNotice.LAN_DISCONNECTED, 0, 0, 0, 0.0)
        assertNull(state.connectedLanForThing("thing-a"))
        assertFalse("kitchen" in state.lanInfo)
        assertFalse("kitchen" in state.lanStatus)
        assertFalse("kitchen" in state.lanLive)
    }

    @Test fun malformedOrExpiredReadingClearsPreviousValue() {
        val state = connected()
        state.receiveLive("{\"st\":4,\"pm25\":12.0}")
        assertIs<NowReading.Reading>(state.reading)
        state.receiveLive("bad JSON")
        assertEquals(NowReading.Waiting, state.reading)
        state.receiveLive("{\"st\":4,\"pm25\":12.0}")
        state.readingExpired()
        assertEquals(NowReading.Waiting, state.reading)
        assertEquals(UiText.of(Res.string.now_waiting), state.message)
    }

    @Test fun anOverflowSampleClearsTheLiveValues() {
        val state = connected()
        state.receiveLive("{\"seq\":1,\"st\":4,\"pm25\":12.0}")
        assertIs<NowReading.Reading>(state.reading)
        state.receiveLive("{\"seq\":null,\"utc\":null,\"st\":null,\"pm25\":null}")
        assertTrue(state.live?.overflow == true)
        assertNull(state.live?.get("pm25"))
        assertEquals(NowReading.Waiting, state.reading)
    }

    @Test fun infoWithAnUnknownDictionaryHasNoLiveReading() {
        val state = CompanionState()
        state.connectionStarted("device")
        assertTrue(state.receiveInfo("{\"proto\":3,\"dev\":\"112233445566\",\"dict\":\"${"0".repeat(64)}\"}"))
        state.receiveLive("{\"st\":4,\"pm25\":12.0}")
        assertEquals(NowReading.Waiting, state.reading)
    }

    @Test fun messagesAreCatalogueKeys() {
        val state = connected()
        assertEquals(UiText.of(Res.string.companion_live), state.message)
        state.receiveLive("bad JSON")
        assertEquals(UiText.of(Res.string.companion_live_unreadable), state.message)
        state.bluetoothNoticed(false, CompanionNotice.BLUETOOTH_OFF)
        assertEquals(UiText.of(Res.string.companion_ble_off), state.message)
        state.connectionStarted("device")
        assertFalse(state.receiveInfo("{}"))
        assertEquals(UiText.of(Res.string.companion_info_invalid), state.message)
    }

    @Test fun warmingCopyMatchesAndroid() {
        // Same words as the shared Today pms_warming_hint.
        val state = connected()
        state.receiveLive("{\"st\":1}")
        val warming = state.reading
        assertEquals("The sensor is warming up. It takes about a minute after power on.", (warming as NowReading.SensorNotReady).hint)
    }

    @Test fun disconnectAndRadioLossClearDeviceAndValues() {
        val state = connected()
        state.receiveLive("{\"st\":4,\"pm25\":12.0}")
        state.bluetoothNoticed(false, CompanionNotice.BLUETOOTH_OFF)
        assertNull(state.selectedId)
        assertNull(state.live)
        assertNull(state.info)
        assertFalse(state.connected)
        // Late notifications must not resurrect a closed session.
        state.receiveLive("{\"st\":4,\"pm25\":99.0}")
        assertNull(state.live)
    }

    @Test fun unsupportedInfoNeverOpensAReadingSession() {
        val state = CompanionState()
        state.connectionStarted("device")
        assertFalse(state.receiveInfo("{\"proto\":2,\"dev\":\"112233445566\"}"))
        assertFalse(state.connected)
        assertEquals(UiText.of(Res.string.msg_firmware_update_required, 2, 3), state.message)
        state.connectionStarted("device")
        assertFalse(state.receiveInfo("{\"dev\":\"112233445566\"}"))
        assertEquals(UiText.of(Res.string.msg_firmware_update_required_unknown, 3), state.message)
        assertFalse(state.receiveInfo("{}"))
    }

    @Test fun newerProtocolStillOpensAReadingSession() {
        val state = CompanionState()
        state.connectionStarted("device")
        assertTrue(state.receiveInfo("{\"proto\":4,\"dev\":\"112233445566\"}"))
    }

    @Test fun duplicateAdvertisementsUpdateOneDevice() {
        val state = CompanionState()
        state.scanStarted()
        state.deviceFound("a", "OS-a", -80)
        state.deviceFound("b", "OS-b", -70)
        state.deviceFound("a", "OS-a", -60)
        assertEquals(2, state.devices.size)
        assertEquals("a", state.devices.first().id)
        assertEquals(-60, state.devices.first().rssi)
        state.scanStarted()
        assertTrue(state.devices.isEmpty())
    }

    @Test fun aScanResultKeepsItsAdvertFlagsAndWhenItWasHeard() {
        val state = CompanionState().apply { clock = { 42L } }
        state.deviceFound("a", "OS-a", -60, advertFlags = 1 shl 6)
        state.deviceFound("b", "OS-b", -70)
        assertEquals(listOf(NearbyDevice("a", "OS-a", -60, 1 shl 6, 42L), NearbyDevice("b", "OS-b", -70, null, 42L)), state.devices)
    }

    @Test fun settingsLinksFollowTheReportedDenials() {
        val state = CompanionState()
        // Nothing is known, and no link is offered, before the first tap.
        assertEquals(AccessStatus.NOT_DETERMINED, state.bluetoothAccess)
        assertEquals(AccessStatus.UNKNOWN, state.lanAccess)
        assertNotEquals(AccessStep.OPEN_SETTINGS, PermissionFlow.onTap(state.bluetoothAccess))
        assertNotEquals(AccessStep.OPEN_SETTINGS, PermissionFlow.onTap(state.lanAccess))

        state.bluetoothAuthorizationChanged(2) // CBManagerAuthorization.denied
        assertEquals(AccessStep.OPEN_SETTINGS, PermissionFlow.onTap(state.bluetoothAccess))
        state.bluetoothAuthorizationChanged(1) // restricted, nothing the user can change
        assertNotEquals(AccessStep.OPEN_SETTINGS, PermissionFlow.onTap(state.bluetoothAccess))
        state.bluetoothAuthorizationChanged(3)
        assertEquals(AccessStatus.GRANTED, state.bluetoothAccess)

        state.lanScanStarted()
        state.lanScanWaiting()
        assertNotEquals(AccessStep.OPEN_SETTINGS, PermissionFlow.onTap(state.lanAccess))
        state.lanScanAccessDenied()
        assertEquals(AccessStep.OPEN_SETTINGS, PermissionFlow.onTap(state.lanAccess))
        state.lanScanReady()
        assertEquals(AccessStatus.UNKNOWN, state.lanAccess)
    }

    private fun linked(id: String = "p1"): CompanionState = CompanionState().also {
        it.connectionStarted(id)
        assertTrue(it.receiveInfo("{\"proto\":3,\"dev\":\"112233445566\",\"thing\":\"st\"}"))
    }

    @Test fun aDroppedLinkUnderARunKeepsItsProgressUntilTheSensorAnswersAgain() {
        val state = linked()
        state.bluetoothSyncStarted()
        state.bluetoothSyncProgressed(SyncProgress(1, 3, 10, 10, 5.0))
        state.bluetoothReconnecting(CompanionNotice.SENSOR_DISCONNECTED)
        assertNull(state.selectedId)
        assertEquals("p1", state.reconnectingId)
        assertTrue(state.syncBusy)
        assertEquals(1, state.syncProgress?.filesDone)
        state.connectionStarted("p1")
        assertEquals("p1", state.reconnectingId, "dialling the same sensor again is still a reconnect")
        assertTrue(state.receiveInfo("{\"proto\":3,\"dev\":\"112233445566\",\"thing\":\"st\"}"))
        assertNull(state.reconnectingId)
        state.bluetoothSyncFinished(SyncResult(SyncEnd.COMPLETE, 3, 3, 0))
        assertFalse(state.syncBusy)
    }

    @Test fun aLostBondMarksTheSensorFailedUntilANewConnectionOrForget() {
        val state = linked()
        state.bluetoothSyncStarted()
        state.bluetoothSyncClosed(SyncResult(SyncEnd.AUTH_FAILED, 0, 0, 0, endReason = SyncEndReason.PAIRING_REPAIR))
        assertEquals("p1", state.failedId)
        state.connectionStarted("p1")
        assertNull(state.failedId)
        val other = linked()
        other.connectionClosedNoticed(CompanionNotice.PAIRING_REMOVED)
        assertEquals("p1", other.failedId)
        other.sensorForgotten("P1")
        assertNull(other.failedId)
        val plain = linked()
        plain.bluetoothSyncClosed(SyncResult(SyncEnd.LINK_LOST, 0, 0, 0))
        assertNull(plain.failedId, "an ordinary loss needs no repair")
    }

    @Test fun aConnectionThatClosesBeforeInfoMarksTheSensorClosedUntilANewConnection() {
        val state = CompanionState()
        state.connectionStarted("p1")
        state.connectionClosedNoticed(CompanionNotice.CONNECT_TIMED_OUT)
        assertEquals("p1", state.closedId)
        state.connectionStarted("p1")
        assertNull(state.closedId)

        state.receiveInfo("{}")
        assertEquals("p1", state.closedId, "INFO that fails its check closes the connection before it opened")
        state.sensorForgotten("P1")
        assertNull(state.closedId)

        val cancelled = CompanionState()
        cancelled.connectionStarted("p1")
        cancelled.connectionClosedNoticed(CompanionNotice.DISCONNECTED)
        assertNull(cancelled.closedId, "the user's own Disconnect is not a failure")

        val open = linked()
        open.connectionClosedNoticed(CompanionNotice.SENSOR_DISCONNECTED)
        assertNull(open.closedId, "a link that opened and then dropped is not a failed connect")

        val old = CompanionState()
        old.connectionStarted("p1")
        assertFalse(old.receiveInfo("{\"proto\":2,\"dev\":\"112233445566\"}"))
        assertEquals("p1", old.outdatedId)
    }

    @Test fun oldFirmwareMarksTheSensorOutdatedUntilANewConnection() {
        val state = CompanionState()
        state.connectionStarted("p1")
        state.connectionClosedNoticed(CompanionNotice.FIRMWARE_UPDATE)
        assertEquals("p1", state.outdatedId)
        assertNull(state.failedId)
        state.connectionStarted("p1")
        assertNull(state.outdatedId)
    }

    @Test fun arrivalTimesComeFromTheMessagesNotFromLooking() {
        val state = linked()
        var now = 5L
        state.clock = { now }
        state.receiveLive("{\"st\":4,\"pm25\":12.0}")
        now = 50L
        assertEquals(5L, state.liveAtEpochMs)
        state.readingExpired()
        assertNull(state.liveAtEpochMs)
        state.bluetoothSyncStarted()
        assertEquals(50L, state.syncStartedAtEpochMs)
        assertNull(state.syncFinishedAtEpochMs)
    }

    @Test fun backgroundOwnershipFollowsTheAdapters() {
        val state = CompanionState()
        state.bluetoothBackgroundOwned(true)
        state.lanBackgroundOwned("aq-b", true)
        assertTrue(state.bluetoothBackground)
        assertEquals(setOf("aq-b"), state.lanBackground)
        state.bluetoothBackgroundOwned(false)
        state.lanBackgroundOwned("aq-b", false)
        assertFalse(state.bluetoothBackground)
        assertTrue(state.lanBackground.isEmpty())
    }

    @Test fun aBackgroundHoldMarksOnlyTheSensorItHolds() {
        val state = CompanionState()
        state.connectionStarted("ble-a")
        state.bluetoothBackgroundOwned(true)
        assertTrue(state.heldInBackground("ble-a", null))
        assertFalse(state.heldInBackground("ble-b", null))
        state.lanScanStarted()
        state.lanSensorsFound(listOf("aq-b"), listOf("thing-b"))
        state.lanBackgroundOwned("aq-b", true)
        assertTrue(state.heldInBackground("ble-b", "thing-b"))
        assertFalse(state.heldInBackground("ble-c", "thing-c"))
    }
}
