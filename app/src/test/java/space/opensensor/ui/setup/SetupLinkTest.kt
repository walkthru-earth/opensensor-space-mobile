package space.opensensor.ui.setup

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import space.opensensor.data.DeviceMessage
import space.opensensor.data.ble.BleConnectionFailure
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.local.database.KnownDevice
import space.opensensor.setup.SetupLink

class SetupLinkTest {
    @Test
    fun `the saved name of one sensor follows the saved list`() = runTest {
        fun known(address: String, name: String?, seen: Long) = KnownDevice(address, name, null, null, null, seen, null)
        val lists = flowOf(
            emptyList(),
            listOf(known("AA:01", "Kitchen", 1), known("AA:02", "Garage", 1)),
            listOf(known("AA:01", "Kitchen", 2), known("AA:02", "Hall", 2)),
            listOf(known("AA:01", "Office", 3)),
        )
        assertEquals(listOf(null, "Kitchen", "Office"), lists.savedName("aa:01").toList())
    }

    @Test
    fun `old firmware shows as update firmware even after bonding`() {
        val refused = ConnectionState.Failed(BleConnectionFailure.FIRMWARE_UPDATE_MESSAGE)
        assertEquals(SetupLink.UpdateFirmware, setupLink(refused, proto = null, hasInfo = false, bonding = false))
        assertEquals(SetupLink.UpdateFirmware, setupLink(refused, proto = null, hasInfo = false, bonding = true))
    }

    @Test
    fun `other failures stay pairing or unreachable`() {
        val lost = ConnectionState.Failed("connection failed")
        assertEquals(SetupLink.Unreachable, setupLink(lost, proto = null, hasInfo = false, bonding = false))
        assertEquals(SetupLink.PairingRefused, setupLink(lost, proto = null, hasInfo = false, bonding = true))
        assertEquals(SetupLink.Ready(3), setupLink(ConnectionState.Ready(247), proto = 3, hasInfo = true, bonding = false))
        assertEquals(SetupLink.Connecting, setupLink(ConnectionState.Ready(247), proto = null, hasInfo = false, bonding = false))
    }

    @Test
    fun `a pairing that ran out of time is not one that was refused`() {
        val late = ConnectionState.Failed("pairing timed out", message = DeviceMessage.PairingTimedOut)
        assertEquals(SetupLink.PairingTimedOut, setupLink(late, proto = null, hasInfo = false, bonding = true))
        assertEquals(SetupLink.PairingTimedOut, setupLink(late, proto = null, hasInfo = false, bonding = false))
    }

    @Test
    fun `a retry skips only the failure it replaced`() = runTest {
        val stale = ConnectionState.Failed("connection failed")
        val again = ConnectionState.Failed("connection failed")
        val running = flowOf(1)
        val failure = flowOf<String?>(null)
        val seen = flowOf(stale, stale, ConnectionState.Connecting, again).skipStale(stale, running, failure).toList()
        assertEquals(listOf(ConnectionState.Connecting, again), seen)
        // A failure with the same words that is not the old one shows at once.
        assertSame(again, flowOf(again).skipStale(stale, running, failure).toList().single())
        assertEquals(listOf(stale), flowOf(stale).skipStale(null, running, failure).toList())
    }

    @Test
    fun `a retry that fails the same way without a new state shows once its connect ends`() = runTest {
        val stale = ConnectionState.Failed("connection failed")
        val state = MutableStateFlow<ConnectionState>(stale)
        val running = MutableStateFlow(1)
        val failure = MutableStateFlow<String?>(null)
        val seen = mutableListOf<ConnectionState>()
        val job = launch { state.skipStale(stale, running, failure).collect { seen += it } }
        runCurrent()
        assertEquals("the old failure stays hidden while the retry runs", emptyList<ConnectionState>(), seen)
        // The retry failed with equal words, so the StateFlow keeps the old instance and never emits.
        failure.value = "connection failed"
        state.value = ConnectionState.Failed("connection failed")
        running.value = 0
        runCurrent()
        assertEquals(listOf<ConnectionState>(stale), seen)
        job.cancel()
    }

    @Test
    fun `a retry that ends at once with no failure never shows the old one`() = runTest {
        val stale = ConnectionState.Failed("connection failed")
        val state = MutableStateFlow<ConnectionState>(stale)
        val running = MutableStateFlow(1)
        val failure = MutableStateFlow<String?>(null)
        val seen = mutableListOf<ConnectionState>()
        val job = launch { state.skipStale(stale, running, failure).collect { seen += it } }
        runCurrent()
        // The connect ended before the lagging state saw its cleared failure.
        running.value = 0
        runCurrent()
        assertEquals("the old failure stays hidden until the state moves", emptyList<ConnectionState>(), seen)
        state.value = ConnectionState.Disconnected
        runCurrent()
        assertEquals(listOf<ConnectionState>(ConnectionState.Disconnected), seen)
        job.cancel()
    }
}
