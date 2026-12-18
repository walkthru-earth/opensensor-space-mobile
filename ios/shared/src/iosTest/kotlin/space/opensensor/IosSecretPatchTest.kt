@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package space.opensensor

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import platform.Foundation.NSData
import space.opensensor.data.DeviceMessage
import space.opensensor.data.DeviceMessage.ConfigChange
import space.opensensor.data.ble.SecretNeedsBluetoothException
import space.opensensor.data.protocol.ConfigPatch
import space.opensensor.data.protocol.Frame
import space.opensensor.data.protocol.FrameCodec
import space.opensensor.data.protocol.Opcode
import space.opensensor.data.protocol.PairMode
import space.opensensor.data.protocol.UploadDraft
import space.opensensor.data.protocol.UploadKind
import space.opensensor.data.protocol.UploadPlan
import space.opensensor.data.protocol.UploadRequests
import space.opensensor.data.sync.ThingPlaces
import space.opensensor.device.DeviceConfigNotice
import space.opensensor.device.UploadLinkLostException
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A passphrase or PIN patch never reaches the Wi-Fi socket on iOS (#155), and Device settings shows
 * the Bluetooth only notice when it is refused (#169). The values are obvious placeholders, never
 * real credentials.
 */
class IosSecretPatchTest {
    private val pskPatch = ConfigPatch.build { wifiSsid("<dev ssid>"); wifiPsk("<dev psk>"); wifiOn(true) }
    private val pinPatch = ConfigPatch.build { blePair(PairMode.FIXED); blePin("000000") }
    private val plainPatch = ConfigPatch.build { lanOn(true) }

    /** Each upload request that holds a key, from the plans of every kind. Placeholders only. */
    private val uploadSecretPatches: List<ConfigPatch> = listOf(
        UploadDraft(UploadKind.S3, endpoint = "https://s3.example.org", bucket = "things", keyId = "EXAMPLEKEYID", secret = "example-secret"),
        UploadDraft(UploadKind.SOURCE_COOP, scAccount = "example", scProduct = "intake", scServiceAccount = "example--board", scKey = "sck_EXAMPLEKEYEXAMPLEKEYEXAMPLE00003Kr3e"),
        UploadDraft(UploadKind.AZURE_SAS, azAccount = "exampleacct", azContainer = "things", sas = "sv=1&sr=c&si=a&sig=" + "A".repeat(300)),
    ).flatMap { (UploadRequests.plan(it, null, null, null) as UploadPlan.Ready).requests }.filter { it.carriesSecret }

    private class RecordingPort : IosLinkPort {
        val sent = mutableListOf<Int>()
        override val mtu = 517
        override fun send(frame: NSData, done: (Boolean) -> Unit) {
            sent += frame.toByteArray()[0].toInt() and 0xFF
            done(true)
        }
        override fun setReadPaused(paused: Boolean) = Unit
    }

    private fun TestScope.link(port: IosLinkPort, overWifi: Boolean): IosLink {
        val dispatcher = StandardTestDispatcher(testScheduler)
        return IosLink(port, overWifi, "synthetic-secret-test", dispatcher, dispatcher)
    }

    private fun IosLink.reply(frame: Frame) = offer(FrameCodec.encode(frame).toNSData())

    private class NoRecords : KnownRecordStorage {
        override suspend fun load(): Result<List<KnownRecord>> = Result.success(emptyList())
        override fun save(records: List<KnownRecord>) = Unit
        override suspend fun forget(peripheral: String) = Unit
        override suspend fun things(peripheral: String): List<String> = emptyList()
    }

    /** The links Swift reports open now. A test opens or closes one mid plan. */
    private class OpenLinks(var wifi: IosLink?, var bluetooth: IosLink?)

    private fun TestScope.settings(wifi: IosLink?, bluetooth: IosLink?) = settings(OpenLinks(wifi, bluetooth))

    /**
     * Device settings for a sensor open over Bluetooth, whose open links are those of [open], Wi-Fi
     * first as Swift orders them. Returns the notices the screen would show.
     */
    private fun TestScope.settings(open: OpenLinks): Pair<IosDeviceConfigSource, List<DeviceConfigNotice>> {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val address = "synthetic-peripheral"
        val state = CompanionState().apply {
            connectionStarted(address)
            check(receiveInfo("""{"proto":3,"dev":"aabbccddeeff"}"""))
        }
        val devices = DevicesBridge(state, emptyFlow(), NoRecords(), { 0L }, {}, {}, {}, {}, { _, _ -> }, { _, _ -> })
        val links = DeviceConfigLinks(
            openConfigLink = { open.wifi ?: open.bluetooth },
            openBluetoothLink = { open.bluetooth },
            saveWifiAccess = {},
            forgetWifiAccess = {},
            connect = {},
            connectBluetooth = {},
            reopen = {},
            disconnect = {},
            scanLan = {},
            scanSticker = null,
        )
        val scope = CoroutineScope(backgroundScope.coroutineContext + dispatcher)
        val source = IosDeviceConfigSource(address, state, devices, links, scope, ThingPlaces.None)
        val notices = mutableListOf<DeviceConfigNotice>()
        scope.launch { source.notices.collect { notices += it } }
        runCurrent()
        return source to notices
    }

    @AfterTest
    fun resetMainDispatcher() = Dispatchers.resetMain()

    @Test
    fun aSecretPatchOnAWifiLinkIsRefusedWithNothingWritten() = runTest {
        val port = RecordingPort()
        val link = link(port, overWifi = true)
        try {
            assertFailsWith<SecretNeedsBluetoothException> { link.leased(LeaseKind.CONFIG) { it.setConfig(pskPatch) } }
            assertFailsWith<SecretNeedsBluetoothException> { link.leased(LeaseKind.CONFIG) { it.setConfig(pinPatch) } }
            assertTrue(port.sent.isEmpty())
        } finally {
            link.close()
            runCurrent()
        }
    }

    @Test
    fun anUploadKeyOnAWifiLinkIsRefusedWithNothingWritten() = runTest {
        val port = RecordingPort()
        val link = link(port, overWifi = true)
        try {
            assertTrue(uploadSecretPatches.isNotEmpty())
            for (patch in uploadSecretPatches) {
                assertFailsWith<SecretNeedsBluetoothException> { link.leased(LeaseKind.CONFIG) { it.setConfig(patch) } }
            }
            assertTrue(port.sent.isEmpty())
        } finally {
            link.close()
            runCurrent()
        }
    }

    @Test
    fun anUploadKeyTakesTheBluetoothLinkWhenWifiIsAlsoOpen() = runTest {
        val wifiPort = RecordingPort()
        val blePort = RecordingPort()
        val wifi = link(wifiPort, overWifi = true)
        val ble = link(blePort, overWifi = false)
        val (source, _) = settings(wifi = wifi, bluetooth = ble)
        try {
            val saving = async { source.onUploadLink(bluetoothOnly = true) { it.write(uploadSecretPatches.first()) } }
            runCurrent()
            assertEquals(listOf(Opcode.SET_CONFIG), blePort.sent)
            assertTrue(wifiPort.sent.isEmpty(), "nothing reached the Wi-Fi socket")
            ble.reply(Frame.Config(0, "{}"))
            runCurrent()
            saving.await()
        } finally {
            wifi.close()
            ble.close()
            runCurrent()
        }
    }

    @Test
    fun theDraftOfAPlanWithKeysOpensOnBluetoothWhenWifiIsAlsoOpen() = runTest {
        val wifiPort = RecordingPort()
        val blePort = RecordingPort()
        val wifi = link(wifiPort, overWifi = true)
        val ble = link(blePort, overWifi = false)
        val (source, _) = settings(wifi = wifi, bluetooth = ble)
        val plan = UploadRequests.plan(
            UploadDraft(UploadKind.S3, endpoint = "https://s3.example.org", bucket = "things", keyId = "EXAMPLEKEYID", secret = "example-secret"),
            null,
            null,
            null,
        ) as UploadPlan.Ready
        try {
            assertTrue(plan.carriesSecret)
            val draft = plan.requests.first()
            assertTrue(!draft.carriesSecret, "the first request opens the draft without a key")
            val saving = async { source.onUploadLink(plan.carriesSecret) { it.write(draft) } }
            runCurrent()
            assertEquals(listOf(Opcode.SET_CONFIG), blePort.sent)
            assertTrue(wifiPort.sent.isEmpty(), "the draft never opens on the Wi-Fi socket")
            ble.reply(Frame.Config(0, "{}"))
            runCurrent()
            saving.await()
        } finally {
            wifi.close()
            ble.close()
            runCurrent()
        }
    }

    @Test
    fun aPlanWithoutKeysStaysOnBluetoothWhenWifiOpensMidPlan() = runTest {
        val wifiPort = RecordingPort()
        val blePort = RecordingPort()
        val wifi = link(wifiPort, overWifi = true)
        val ble = link(blePort, overWifi = false)
        val open = OpenLinks(wifi = null, bluetooth = ble)
        val (source, _) = settings(open)
        try {
            val saving = async {
                source.onUploadLink(bluetoothOnly = false) { link ->
                    link.write(UploadRequests.on(false))
                    open.wifi = wifi
                    val lost = runCatching { link.write(UploadRequests.on(false)) }.exceptionOrNull()
                    link.discard()
                    lost
                }
            }
            runCurrent()
            ble.reply(Frame.Config(0, "{}"))
            runCurrent()
            assertEquals(listOf(Opcode.SET_CONFIG, Opcode.SET_CONFIG), blePort.sent, "the first request and the discard")
            ble.reply(Frame.Config(0, "{}"))
            runCurrent()
            assertIs<UploadLinkLostException>(saving.await())
            assertTrue(wifiPort.sent.isEmpty(), "the plan never follows the Wi-Fi link that opened")
        } finally {
            wifi.close()
            ble.close()
            runCurrent()
        }
    }

    @Test
    fun aPlanOnWifiStopsWhenWifiClosesMidPlanAndNeverMovesToBluetooth() = runTest {
        val wifiPort = RecordingPort()
        val blePort = RecordingPort()
        val wifi = link(wifiPort, overWifi = true)
        val ble = link(blePort, overWifi = false)
        val open = OpenLinks(wifi = wifi, bluetooth = ble)
        val (source, _) = settings(open)
        try {
            val saving = async {
                source.onUploadLink(bluetoothOnly = false) { link ->
                    link.write(UploadRequests.on(false))
                    open.wifi = null
                    runCatching { link.write(UploadRequests.on(false)) }.exceptionOrNull()
                }
            }
            runCurrent()
            wifi.reply(Frame.Config(0, "{}"))
            runCurrent()
            assertIs<UploadLinkLostException>(saving.await())
            assertEquals(listOf(Opcode.SET_CONFIG), wifiPort.sent)
            assertTrue(blePort.sent.isEmpty(), "Bluetooth staying ready never carries the rest of the plan")
        } finally {
            wifi.close()
            ble.close()
            runCurrent()
        }
    }

    @Test
    fun anUploadKeyWithOnlyWifiOpenIsNeverSent() = runTest {
        val port = RecordingPort()
        val wifi = link(port, overWifi = true)
        val (source, _) = settings(wifi = wifi, bluetooth = null)
        try {
            val result = async { runCatching { source.onUploadLink(bluetoothOnly = true) { it.write(uploadSecretPatches.first()) } } }
            runCurrent()
            assertTrue(result.await().isFailure)
            assertTrue(port.sent.isEmpty(), "nothing reached the Wi-Fi socket")
        } finally {
            wifi.close()
            runCurrent()
        }
    }

    @Test
    fun aPlainPatchStillGoesOverWifi() = runTest {
        val port = RecordingPort()
        val link = link(port, overWifi = true)
        try {
            val saving = async { link.leased(LeaseKind.CONFIG) { it.setConfig(plainPatch) } }
            runCurrent()
            assertEquals(listOf(Opcode.SET_CONFIG), port.sent)
            link.reply(Frame.Config(0, "{}"))
            runCurrent()
            saving.await()
        } finally {
            link.close()
            runCurrent()
        }
    }

    @Test
    fun aSecretPatchGoesOverBluetooth() = runTest {
        val port = RecordingPort()
        val link = link(port, overWifi = false)
        try {
            val saving = async { link.leased(LeaseKind.CONFIG) { it.setConfig(pskPatch) } }
            runCurrent()
            assertEquals(listOf(Opcode.SET_CONFIG), port.sent)
            link.reply(Frame.Config(0, "{}"))
            runCurrent()
            saving.await()
        } finally {
            link.close()
            runCurrent()
        }
    }

    @Test
    fun theSecretSelectorPicksOnlyTheBluetoothLink() {
        val wifiFirst: (String) -> String? = { "wifi" }
        val bluetooth: (String) -> String? = { "bluetooth" }
        val noBluetooth: (String) -> String? = { null }
        assertEquals("bluetooth", configLinkFor("aa-11", bluetoothOnly = true, anyLink = wifiFirst, bluetoothLink = bluetooth))
        assertNull(configLinkFor("aa-11", bluetoothOnly = true, anyLink = wifiFirst, bluetoothLink = noBluetooth))
        assertEquals("wifi", configLinkFor("aa-11", bluetoothOnly = false, anyLink = wifiFirst, bluetoothLink = bluetooth))
    }

    @Test
    fun aRefusedSecretShowsTheBluetoothOnlyNoticeWhenOnlyWifiIsOpen() = runTest {
        val port = RecordingPort()
        val wifi = link(port, overWifi = true)
        val (source, notices) = settings(wifi = wifi, bluetooth = null)
        try {
            source.applyConfig(pskPatch, ConfigChange.WIFI_SENT)
            runCurrent()
            source.applyConfig(pinPatch, ConfigChange.PAIRING)
            runCurrent()
            assertEquals(listOf<DeviceConfigNotice>(DeviceConfigNotice.Device(DeviceMessage.SecretNeedsBluetooth), DeviceConfigNotice.Device(DeviceMessage.SecretNeedsBluetooth)), notices)
            assertTrue(port.sent.isEmpty(), "nothing reached the Wi-Fi socket")
        } finally {
            wifi.close()
            runCurrent()
        }
    }

    @Test
    fun aRefusedSecretShowsTheBluetoothOnlyNoticeWhenNoLinkIsOpen() = runTest {
        val (source, notices) = settings(wifi = null, bluetooth = null)
        source.applyConfig(pskPatch, ConfigChange.WIFI_SENT)
        runCurrent()
        assertEquals(listOf<DeviceConfigNotice>(DeviceConfigNotice.Device(DeviceMessage.SecretNeedsBluetooth)), notices)
    }

    @Test
    fun aSecretTakesTheBluetoothLinkWhenWifiIsAlsoOpen() = runTest {
        val wifiPort = RecordingPort()
        val blePort = RecordingPort()
        val wifi = link(wifiPort, overWifi = true)
        val ble = link(blePort, overWifi = false)
        val (source, notices) = settings(wifi = wifi, bluetooth = ble)
        try {
            source.applyConfig(pskPatch, ConfigChange.WIFI_SENT)
            runCurrent()
            assertEquals(listOf(Opcode.SET_CONFIG), blePort.sent)
            assertTrue(wifiPort.sent.isEmpty(), "nothing reached the Wi-Fi socket")
            ble.reply(Frame.Config(0, "{}"))
            runCurrent()
            assertEquals(listOf<DeviceConfigNotice>(DeviceConfigNotice.Device(DeviceMessage.ConfigSaved(ConfigChange.WIFI_SENT, rebootRequired = false))), notices)
        } finally {
            wifi.close()
            ble.close()
            runCurrent()
        }
    }
}
