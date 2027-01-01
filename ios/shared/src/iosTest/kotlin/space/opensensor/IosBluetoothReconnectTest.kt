@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package space.opensensor

import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import space.opensensor.data.DeviceMessage
import space.opensensor.data.ble.TransportKind
import space.opensensor.data.sync.ThingPlaces
import space.opensensor.device.DeviceConfigNotice
import space.opensensor.link.UnavailableKind
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Reconnect over Bluetooth on a page whose Wi-Fi session stays open beside it. */
class IosBluetoothReconnectTest {
    private val address = "synthetic-peripheral"
    private val thing = "f3b1c2d4-0000-4000-8000-000000000001"
    private val hello = """{"proto":3,"thing":"$thing","dev":"aabbccddeeff"}"""

    private class NoRecords : KnownRecordStorage {
        override suspend fun load(): Result<List<KnownRecord>> = Result.success(emptyList())
        override fun save(records: List<KnownRecord>) = Unit
        override suspend fun forget(peripheral: String) = Unit
        override suspend fun things(peripheral: String): List<String> = emptyList()
    }

    private class Page(val test: TestScope, val state: CompanionState, val source: IosDeviceConfigSource) {
        val notices = mutableListOf<DeviceConfigNotice>()

        /** The opens the page asked for over whichever way is there, which Swift answers with Wi-Fi first. */
        var opens = 0

        /** Swift pushes its state on the main thread and the page reads it after. */
        fun push(change: CompanionState.() -> Unit) {
            state.change()
            Snapshot.sendApplyNotifications()
            test.runCurrent()
        }
    }

    /** A page open over Wi-Fi. [start] is what Swift does when it is asked for Bluetooth. */
    private fun TestScope.page(radioOn: Boolean = true, wifi: Boolean = true, start: CompanionState.() -> Unit): Page {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val state = CompanionState()
        val devices = DevicesBridge(state, emptyFlow(), NoRecords(), { 0L }, {}, {}, {}, {}, { _, _ -> }, { _, _ -> })
        check(devices.sensorOpened(address, "Kitchen", thing, "aabbccddeeff").accepted)
        if (wifi) {
            state.lanSessionNoticed("kitchen", true, false, CompanionNotice.LAN_CONNECTED, 0, 0, 0, 0.0)
            state.lanInfoReceived("kitchen", hello)
        }
        if (radioOn) state.bluetoothNoticed(available = true, notice = null)
        lateinit var page: Page
        val links = DeviceConfigLinks(
            openConfigLink = { null },
            openBluetoothLink = { null },
            saveWifiAccess = {},
            forgetWifiAccess = {},
            connect = { page.opens++ },
            connectBluetooth = { state.start() },
            reopen = {},
            disconnect = {},
            scanLan = {},
            scanSticker = null,
        )
        val scope = CoroutineScope(backgroundScope.coroutineContext + dispatcher)
        page = Page(this, state, IosDeviceConfigSource(address, state, devices, links, scope, ThingPlaces.None))
        scope.launch { page.source.notices.collect { page.notices += it } }
        page.push {}
        return page
    }

    private fun said(message: DeviceMessage): List<DeviceConfigNotice> = listOf(DeviceConfigNotice.Device(message))

    @AfterTest
    fun resetMainDispatcher() = Dispatchers.resetMain()

    @Test
    fun anOpenBluetoothLinkShowsOnThePageAndSaysNothing() = runTest {
        val page = page { connectionStarted(address) }
        assertEquals(TransportKind.LAN, page.source.snapshot.value.transport)
        page.source.reconnectOverBluetooth()
        page.push { check(receiveInfo(hello)) }
        assertEquals(TransportKind.BLE, page.source.snapshot.value.transport)
        // A link lost later has its own words on the page.
        page.push { connectionClosedNoticed(CompanionNotice.SENSOR_DISCONNECTED) }
        assertTrue(page.notices.isEmpty())
        assertEquals(0, page.opens)
    }

    @Test
    fun aBoardOutOfReachIsSaidAndThePageGoesOnOverWifi() = runTest {
        val page = page { connectionStarted(address) }
        page.source.reconnectOverBluetooth()
        page.push {}
        assertTrue(page.notices.isEmpty(), "still opening")
        page.push { connectionClosedNoticed(CompanionNotice.CONNECT_TIMED_OUT) }
        assertEquals(said(DeviceMessage.BluetoothNotReached), page.notices)
        assertEquals(1, page.opens)
    }

    @Test
    fun withoutWifiAFailedOpenIsNotTriedAgain() = runTest {
        val page = page(wifi = false) { connectionStarted(address) }
        page.source.reconnectOverBluetooth()
        page.push { connectionClosedNoticed(CompanionNotice.CONNECT_TIMED_OUT) }
        assertEquals(said(DeviceMessage.BluetoothNotReached), page.notices)
        assertEquals(0, page.opens)
    }

    @Test
    fun aLostPairingAsksForTheRepair() = runTest {
        val page = page { connectionStarted(address) }
        page.source.reconnectOverBluetooth()
        page.push { connectionClosedNoticed(CompanionNotice.PAIRING_REMOVED) }
        assertEquals(said(DeviceMessage.PairingRepair), page.notices)
    }

    @Test
    fun theRadioOffIsSaid() = runTest {
        val page = page(radioOn = false) {}
        page.push { bluetoothPowerChanged(poweredOff = true) }
        page.source.reconnectOverBluetooth()
        page.push {}
        assertEquals(said(DeviceMessage.BluetoothUnavailable(UnavailableKind.RADIO_OFF)), page.notices)
    }

    @Test
    fun accessDeniedInTheSystemPromptIsSaidInTheWordsOfIos() = runTest {
        val page = page(radioOn = false) {}
        page.source.reconnectOverBluetooth()
        page.push {}
        assertTrue(page.notices.isEmpty(), "the prompt is open")
        page.push { bluetoothAuthorizationChanged(2) }
        assertEquals(listOf<DeviceConfigNotice>(DeviceConfigNotice.Words(CompanionNotice.BLUETOOTH_DENIED.text)), page.notices)
    }

    @Test
    fun aLinkHeldByOtherWorkIsSaidAtOnce() = runTest {
        val page = page {}
        page.source.reconnectOverBluetooth()
        page.push {}
        assertEquals(said(DeviceMessage.Busy), page.notices)
    }

    @Test
    fun aDisconnectByHandWhileOpeningSaysNothing() = runTest {
        val page = page { connectionStarted(address) }
        page.source.reconnectOverBluetooth()
        page.push {}
        page.push { connectionClosedNoticed(CompanionNotice.DISCONNECTED) }
        assertTrue(page.notices.isEmpty())
        assertEquals(0, page.opens)
    }
}
