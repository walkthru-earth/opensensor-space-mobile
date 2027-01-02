package space.opensensor.device

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import space.opensensor.data.DeviceMessage
import space.opensensor.data.WifiScanState
import space.opensensor.data.ble.ConfigSnapshot
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.ble.TransportKind
import space.opensensor.data.history.DeviceCapabilities
import space.opensensor.data.history.Metrics
import space.opensensor.data.protocol.BleConfig
import space.opensensor.data.protocol.BoardSettings
import space.opensensor.data.protocol.ConfigFields
import space.opensensor.data.protocol.ConfigPatch
import space.opensensor.data.protocol.ConfigProblem
import space.opensensor.data.protocol.Confirm
import space.opensensor.data.protocol.DeviceConfig
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.LanConfig
import space.opensensor.data.protocol.LocationConfig
import space.opensensor.data.protocol.PairMode
import space.opensensor.data.protocol.SensorConfig
import space.opensensor.data.protocol.SetupAck
import space.opensensor.data.protocol.ThingConfig
import space.opensensor.data.protocol.ThingMobility
import space.opensensor.data.protocol.WifiConfig
import space.opensensor.data.protocol.WifiState
import space.opensensor.data.sync.GpsSights
import space.opensensor.data.sync.GpsState
import space.opensensor.model.ConfigApplies
import space.opensensor.model.ConfigKeySpec
import space.opensensor.model.ConfigKeyType
import space.opensensor.model.ConfigValues
import space.opensensor.model.ManifestSection
import space.opensensor.model.ManifestStep
import space.opensensor.model.SetupManifest
import space.opensensor.model.SiteField
import space.opensensor.model.SiteProblem
import space.opensensor.model.StepId
import space.opensensor.model.ThingSite
import space.opensensor.settings.DetailLevel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val SECRET_PIN = "482913"
private const val SECRET_PSK = "correct horse battery"
private const val CELL8 = "8828308281fffff"
private const val OTHER_CELL8 = "8828308283fffff"

// The bundled Waveshare template has the sensor_serial_code column, so the board stores a sticker.
private val v2Info = DeviceInfo(
    proto = 3,
    schema = "waveshare-sim7670g-telemetry-v5",
    dict = "af5cb12e6541840adcf96908b8c48766f564d10306617aa93329a6cb86492b1c",
)

private fun config(wifiState: String = "off", sensor: SensorConfig? = null) = ConfigSnapshot(
    config = DeviceConfig(
        ble = BleConfig(pair = "random", pinSet = 1, pinDefault = 0, bonds = 1, display = 1),
        wifi = WifiConfig(on = 1, ssid = "home", pskSet = 1, state = wifiState),
        lan = LanConfig(on = 1, port = 47390, host = "os-6b40", clients = 0),
        sensor = sensor,
    ),
    rebootRequired = false,
    rawJson = "{\"ble\":{\"pin_set\":1}}",
    atEpochMs = 1L,
)

private class FakeSource(
    connection: ConnectionState = ConnectionState.Ready(247),
    transport: TransportKind = TransportKind.BLE,
    syncRunning: Boolean = false,
) : DeviceConfigSource {
    override val snapshot = MutableStateFlow(
        DeviceConfigSnapshot(
            address = "AA",
            connection = connection,
            transport = transport,
            info = v2Info,
            config = config(),
            syncRunning = syncRunning,
        ),
    )
    override val notices = MutableSharedFlow<DeviceConfigNotice>(extraBufferCapacity = 8)
    val calls = mutableListOf<String>()
    val wire = mutableListOf<String>()
    var sensorAnswer: ConfigSnapshot? = null
    var locationAnswer: LocationConfig? = null

    /** Page 1 `thing.mobility`. Null is firmware that does not report it. */
    var mobilityAnswer: ThingMobility? = null

    /** Page 1 `thing.setup_v` and `thing.setup_ack`, and whether the board keeps a sent record. */
    var setupV: Int? = null
    var setupAck: Int? = null
    var keepsSetup = true
    private fun page1() = locationAnswer?.let {
        val thing = ThingConfig(mobility = mobilityAnswer?.wire, setupAck = setupAck, setupV = setupV).takeIf { t -> t != ThingConfig() }
        DeviceConfig(location = it, thing = thing)
    }

    /** Holds the page 1 read open until completed. Null answers at once. */
    var readGate: CompletableDeferred<Unit>? = null
    override suspend fun readLocation(): DeviceConfig? {
        readGate?.await()
        return page1()
    }

    var peekAnswer: DeviceConfig? = null
    var peeks = 0
    override suspend fun peekLocation(): DeviceConfig? {
        peeks++
        return peekAnswer
    }

    /** Holds a page 1 write open until completed. Null answers at once. */
    var writeGate: CompletableDeferred<Unit>? = null
    override suspend fun writeLocation(patch: ConfigPatch): DeviceConfig? {
        wire += patch.encode()
        writeGate?.await()
        if (keepsSetup) {
            val sent = lines(patch)
            sent[ConfigFields.THING_SETUP_V]?.let { setupV = it.toInt() }
            sent[ConfigFields.THING_SETUP_ACK]?.let { setupAck = it.toInt() }
        }
        return page1()
    }

    /** Page 7 as the board answers it. Null is a source without board settings. */
    var boardAnswer: BoardSettings? = null
    var boardReads = 0
    var keepsBoard = true

    /** Hold a page 7 read or write open until completed. Null answers at once. */
    var boardReadGate: CompletableDeferred<Unit>? = null
    var boardWriteGate: CompletableDeferred<Unit>? = null
    override suspend fun readBoardSettings(): BoardSettings? {
        boardReads++
        boardReadGate?.await()
        return boardAnswer
    }
    override suspend fun writeBoardSettings(patch: ConfigPatch): BoardSettings? {
        wire += patch.encode()
        boardWriteGate?.await()
        if (keepsBoard) boardAnswer = BoardSettings((boardAnswer?.values ?: emptyMap()) + lines(patch))
        return boardAnswer
    }

    private fun lines(patch: ConfigPatch): Map<String, String> =
        patch.encode().lines().filter { it.isNotEmpty() }.associate { it.substringBefore('=') to it.substringAfter('=') }
    val recorded = mutableListOf<String>()

    /** Pages 5 and 6 as the board answers them. Null is firmware without site keys. */
    var siteAnswer: ThingSite? = null
    var siteError: Exception? = null
    var siteWriteError: Exception? = null
    var siteReads = 0

    /** The next this many site reads meet a link still held by another read, as Android answers. */
    var siteBusyReads = 0
    val sitePatches = mutableListOf<ConfigPatch>()

    /** Hold a pages 5 and 6 read or write open until completed. Null answers at once. */
    var siteReadGate: CompletableDeferred<Unit>? = null
    var siteWriteGate: CompletableDeferred<Unit>? = null

    override suspend fun readSite(): ThingSite? {
        siteReads++
        siteReadGate?.await()
        if (siteBusyReads > 0) {
            siteBusyReads--
            throw IllegalStateException("link busy")
        }
        siteError?.let { throw it }
        return siteAnswer
    }

    override suspend fun writeSite(patch: ConfigPatch): ThingSite? {
        sitePatches += patch
        wire += patch.encode()
        siteWriteGate?.await()
        siteWriteError?.let { throw it }
        return siteAnswer
    }

    /** What a read finds, one state for each read and the last one again. Empty is a read without an answer. */
    val wifiReads = ArrayDeque<String>()

    /** The state that the board answers a save with. Null is a save that the board refuses. */
    var wifiOnSave: String? = null
    private var reads = 1L
    private fun answer(wifiState: String) {
        snapshot.value = snapshot.value.copy(config = config(wifiState).copy(atEpochMs = ++reads))
    }

    override fun refreshConfig() {
        calls += "refresh"
        if (wifiReads.isNotEmpty()) answer(if (wifiReads.size > 1) wifiReads.removeFirst() else wifiReads.first())
    }

    override fun applyConfig(patch: ConfigPatch, change: DeviceMessage.ConfigChange) {
        calls += "set $change ${patch.describe()}"
        wire += patch.encode()
        wifiOnSave?.let(::answer)
    }

    override fun reboot() {
        calls += "reboot"
    }

    override fun scanWifi() {
        calls += "scan"
    }

    override fun clearWifiScan() {
        calls += "clearScan"
    }

    override fun fetchToken() {
        calls += "fetchToken"
    }

    override fun rotateToken() {
        calls += "rotateToken"
    }

    override fun clearBonds() {
        calls += "clearBonds"
    }

    override suspend fun applySensorConfig(patch: ConfigPatch): ConfigSnapshot {
        calls += "sensor ${patch.describe()}"
        return sensorAnswer ?: error("no answer")
    }

    override suspend fun recordSensor(serial: String, vendor: String, model: String, batch: String, source: String) {
        recorded += "$vendor $model $serial $batch $source"
    }

    override fun reconnect() {
        calls += "reconnect"
    }

    override fun reconnectOverBluetooth() {
        calls += "reconnectBle"
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class DeviceConfigControllerTest {
    init {
        Metrics.install(emptyList())
    }

    private fun TestScope.controller(
        source: FakeSource,
        level: DetailLevel = DetailLevel.DETAILED,
        manifest: SetupManifest = SetupManifest.NONE,
        countryOf: suspend (String) -> String? = { null },
    ): DeviceConfigController {
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        return DeviceConfigController(
            scope,
            source,
            MutableStateFlow(level),
            templates = MutableStateFlow(emptyList()),
            manifestOf = { _, _ -> manifest },
            countryOf = countryOf,
        )
    }

    @Test
    fun readOnReadyReadsOnceEachTimeTheLinkTurnsReadyWithoutAConfig() = runTest {
        val source = FakeSource(connection = ConnectionState.Disconnected)
        source.snapshot.value = source.snapshot.value.copy(config = null)
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        DeviceConfigController(scope, source, MutableStateFlow(DetailLevel.DETAILED), readOnReady = true, countryOf = { null })
        assertEquals(emptyList(), source.calls)
        source.snapshot.value = source.snapshot.value.copy(connection = ConnectionState.Ready(0))
        assertEquals(listOf("refresh"), source.calls)
        source.snapshot.value = source.snapshot.value.copy(config = config())
        source.snapshot.value = source.snapshot.value.copy(connection = ConnectionState.Disconnected, config = null)
        source.snapshot.value = source.snapshot.value.copy(connection = ConnectionState.Ready(0))
        assertEquals(listOf("refresh", "refresh"), source.calls)
    }

    @Test
    fun withoutReadOnReadyTheControllerNeverReadsByItself() = runTest {
        val source = FakeSource(connection = ConnectionState.Disconnected)
        source.snapshot.value = source.snapshot.value.copy(config = null)
        controller(source)
        source.snapshot.value = source.snapshot.value.copy(connection = ConnectionState.Ready(0))
        assertEquals(emptyList(), source.calls)
    }

    private fun TestScope.collectNotices(c: DeviceConfigController): MutableList<DeviceConfigNotice> {
        val out = mutableListOf<DeviceConfigNotice>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { c.notices.collect { out += it } }
        return out
    }

    @Test
    fun rebootIsSentOnlyAfterConfirm() = runTest {
        val source = FakeSource()
        val c = controller(source)
        c.requestReboot()
        assertEquals(DeviceConfigDialog.Reboot, c.dialog.value)
        assertEquals(emptyList(), source.calls)
        c.confirm()
        assertNull(c.dialog.value)
        assertEquals(listOf("reboot"), source.calls)
    }

    @Test
    fun rotateTokenIsSentOnlyAfterConfirm() = runTest {
        val source = FakeSource()
        val c = controller(source)
        c.requestRotateToken()
        assertEquals(DeviceConfigDialog.RotateToken, c.dialog.value)
        assertEquals(emptyList(), source.calls)
        c.confirm()
        assertEquals(listOf("rotateToken"), source.calls)
    }

    @Test
    fun forgetBondsIsSentOnlyAfterConfirm() = runTest {
        val source = FakeSource()
        val c = controller(source)
        c.requestForgetBonds()
        assertEquals(DeviceConfigDialog.ForgetBonds, c.dialog.value)
        assertEquals(emptyList(), source.calls)
        c.confirm()
        assertEquals(listOf("clearBonds"), source.calls)
    }

    @Test
    fun pairingNoneOpensItsConfirmationFirst() = runTest {
        val source = FakeSource()
        val c = controller(source)
        c.savePairing(PairingChoice(PairMode.NONE, null))
        assertEquals(DeviceConfigDialog.PairingNone, c.dialog.value)
        assertEquals(emptyList(), source.calls)
        c.confirm()
        assertEquals(listOf("set PAIRING ble.pair"), source.calls)
        assertEquals(listOf("ble.pair=none\n"), source.wire)
    }

    @Test
    fun otherPairingModesNeedNoConfirmation() = runTest {
        val source = FakeSource()
        val c = controller(source)
        c.savePairing(PairingChoice(PairMode.FIXED, SECRET_PIN))
        assertNull(c.dialog.value)
        assertEquals(listOf("set PAIRING ble.pair,ble.pin"), source.calls)
        assertEquals(listOf("ble.pair=fixed\nble.pin=$SECRET_PIN\n"), source.wire)
    }

    @Test
    fun dismissSendsNothing() = runTest {
        val source = FakeSource()
        val c = controller(source)
        c.requestReboot()
        c.dismiss()
        c.requestRotateToken()
        c.dismiss()
        c.requestForgetBonds()
        c.dismiss()
        c.savePairing(PairingChoice(PairMode.NONE, null))
        c.dismiss()
        assertNull(c.dialog.value)
        assertEquals(emptyList(), source.calls)
    }

    @Test
    fun secondConfirmSendsNothing() = runTest {
        val source = FakeSource()
        val c = controller(source)
        c.requestReboot()
        c.confirm()
        c.confirm()
        assertEquals(listOf("reboot"), source.calls)
    }

    @Test
    fun disruptiveRequestsAreRefusedWhileSyncing() = runTest {
        val source = FakeSource(syncRunning = true)
        val c = controller(source)
        c.requestReboot()
        c.requestRotateToken()
        c.requestForgetBonds()
        assertNull(c.dialog.value)
        assertEquals(emptyList(), source.calls)
    }

    @Test
    fun confirmAfterASyncStartedSendsNothingAndSaysBusy() = runTest {
        val source = FakeSource()
        val c = controller(source)
        val notices = collectNotices(c)
        c.requestReboot()
        source.snapshot.value = source.snapshot.value.copy(syncRunning = true)
        c.confirm()
        assertEquals(emptyList(), source.calls)
        assertEquals(listOf<DeviceConfigNotice>(DeviceConfigNotice.Device(DeviceMessage.Busy)), notices)
    }

    @Test
    fun confirmAfterTheLinkWentBusySendsNoPairingNone() = runTest {
        val source = FakeSource()
        val c = controller(source)
        val notices = collectNotices(c)
        c.savePairing(PairingChoice(PairMode.NONE, null))
        source.snapshot.value = source.snapshot.value.copy(busy = true)
        c.confirm()
        assertEquals(emptyList(), source.calls)
        assertEquals(listOf<DeviceConfigNotice>(DeviceConfigNotice.Device(DeviceMessage.Busy)), notices)
    }

    @Test
    fun nothingIsSentWhenNotConnected() = runTest {
        val source = FakeSource(connection = ConnectionState.Disconnected)
        val c = controller(source)
        c.requestReboot()
        c.savePairing(PairingChoice(PairMode.RANDOM, null))
        c.joinWifi(WifiJoin("home", SECRET_PSK, open = false))
        c.setLanOn(false)
        c.fetchToken()
        c.refresh()
        assertNull(c.dialog.value)
        assertEquals(emptyList(), source.calls)
    }

    @Test
    fun joinWifiSendsOneValidatedPatch() = runTest {
        val source = FakeSource()
        val c = controller(source)
        c.joinWifi(WifiJoin("home", SECRET_PSK, open = false))
        assertEquals(listOf("set WIFI_SENT wifi.ssid,wifi.psk,wifi.on"), source.calls)
        assertEquals(listOf("wifi.ssid=home\nwifi.psk=$SECRET_PSK\nwifi.on=1\n"), source.wire)
    }

    @Test
    fun openNetworkSendsAnEmptyPassphrase() = runTest {
        val source = FakeSource()
        val c = controller(source)
        c.joinWifi(WifiJoin("cafe", "typed by mistake", open = true))
        assertEquals(listOf("wifi.ssid=cafe\nwifi.psk=\nwifi.on=1\n"), source.wire)
    }

    @Test
    fun invalidInputBecomesAProblemNotAWrite() = runTest {
        val source = FakeSource()
        val c = controller(source)
        val notices = collectNotices(c)
        c.joinWifi(WifiJoin("", SECRET_PSK, open = false))
        c.savePairing(PairingChoice(PairMode.FIXED, "12a456"))
        assertEquals(emptyList(), source.calls)
        assertEquals(
            listOf<DeviceConfigNotice>(
                DeviceConfigNotice.Problem(ConfigProblem.SSID_EMPTY),
                DeviceConfigNotice.Problem(ConfigProblem.PIN_FORMAT),
            ),
            notices,
        )
    }

    @Test
    fun tokenIsFetchedOverBluetoothOnly() = runTest {
        val source = FakeSource(transport = TransportKind.LAN)
        val c = controller(source)
        c.fetchToken()
        assertEquals(emptyList(), source.calls)
        source.snapshot.value = source.snapshot.value.copy(transport = TransportKind.BLE)
        c.fetchToken()
        assertEquals(listOf("fetchToken"), source.calls)
    }

    @Test
    fun wifiJoinIsPolledWhileConnecting() = runTest {
        val source = FakeSource()
        controller(source)
        source.snapshot.value = source.snapshot.value.copy(config = config(wifiState = "connecting"))
        advanceTimeBy(WifiFollower.QUICK_MS * 2 + 1)
        assertEquals(listOf("refresh", "refresh"), source.calls)
        source.snapshot.value = source.snapshot.value.copy(config = config(wifiState = "connected"))
        advanceTimeBy(WifiFollower.QUICK_MS * 5)
        assertEquals(2, source.calls.size)
    }

    @Test
    fun wifiPollStopsAfterItsAttempts() = runTest {
        val source = FakeSource()
        controller(source)
        source.snapshot.value = source.snapshot.value.copy(config = config(wifiState = "connecting"))
        advanceTimeBy(WifiFollower.QUICK_MS * (WifiFollower.QUICK_READS + 5))
        assertEquals(WifiFollower.QUICK_READS, source.calls.size)
    }

    @Test
    fun aJoinStillConnectingAfterThePollSaysSoOnce() = runTest {
        val source = FakeSource()
        val c = controller(source)
        val notices = collectNotices(c)
        source.snapshot.value = source.snapshot.value.copy(config = config(wifiState = "connecting"))
        advanceTimeBy(WifiFollower.QUICK_MS * (WifiFollower.QUICK_READS + 5))
        assertEquals(listOf<DeviceConfigNotice>(DeviceConfigNotice.WifiStillJoining), notices)
    }

    @Test
    fun theTriesOfTheBoardAfterAFailureChangeNoWord() = runTest {
        val source = joined("off", "failed", "connecting", "failed", "connecting", "connected")
        val c = controller(source)
        val notices = collectNotices(c)
        c.watchWifi(true)
        runCurrent()
        c.joinWifi(WifiJoin("home", SECRET_PSK, open = false))
        val seen = mutableListOf<WifiState?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { c.state.map { it.wifiState }.distinctUntilChanged().collect { seen += it } }
        advanceTimeBy(WifiFollower.SLOW_MS * 10)
        assertEquals(listOf<WifiState?>(WifiState.CONNECTING, WifiState.FAILED, WifiState.CONNECTED), seen.dropWhile { it == WifiState.OFF })
        assertEquals(emptyList(), notices.filter { it == DeviceConfigNotice.WifiStillJoining })
    }

    @Test
    fun aNewTryAfterAFailureIsToldAsOne() = runTest {
        val source = joined("failed", "connecting", "failed")
        val c = controller(source)
        runCurrent()
        assertEquals(WifiState.FAILED, c.state.value.wifiState)
        c.joinWifi(WifiJoin("home", SECRET_PSK, open = false))
        runCurrent()
        advanceTimeBy(WifiFollower.QUICK_MS + 1)
        assertEquals(WifiState.CONNECTING, c.state.value.wifiState)
        advanceTimeBy(WifiFollower.QUICK_MS + 1)
        assertEquals(WifiState.FAILED, c.state.value.wifiState)
    }

    @Test
    fun nothingIsReadWhileAPasswordIsTyped() = runTest {
        val source = joined("failed", "failed")
        val c = controller(source)
        c.watchWifi(true)
        c.onAction(DeviceConfigAction.WifiTyping(true))
        advanceTimeBy(WifiFollower.SLOW_MS * 5 + 1)
        assertEquals(0, source.calls.count { it == "refresh" })
        c.onAction(DeviceConfigAction.WifiTyping(false))
        advanceTimeBy(WifiFollower.SLOW_MS)
        assertEquals(1, source.calls.count { it == "refresh" })
    }

    @Test
    fun aSheetThatStaysOpenDoesNotUseUpTheReadsOfAJoin() = runTest {
        // In Device settings, where nobody watches the join after these reads.
        val source = joined("connecting", "connected")
        val c = controller(source)
        runCurrent()
        c.onAction(DeviceConfigAction.WifiTyping(true))
        advanceTimeBy(WifiFollower.QUICK_MS * (WifiFollower.QUICK_READS + 5))
        assertEquals(0, source.calls.count { it == "refresh" })
        c.onAction(DeviceConfigAction.WifiTyping(false))
        advanceTimeBy(WifiFollower.QUICK_MS)
        assertEquals(WifiState.CONNECTED, c.state.value.wifiState)
    }

    private fun joined(before: String, vararg reads: String) = FakeSource().apply {
        snapshot.value = snapshot.value.copy(config = config(before))
        wifiOnSave = before
        wifiReads += reads
    }

    @Test
    fun theAnswerToAJoinHoldsTheOldStateAndIsNotBelieved() = runTest {
        for (old in listOf("off", "failed", "connected")) {
            val source = joined(old, "connecting", "connected")
            val c = controller(source)
            runCurrent()
            c.joinWifi(WifiJoin("home", SECRET_PSK, open = false))
            runCurrent()
            assertEquals(WifiState.CONNECTING, c.state.value.wifiState, "after $old")
            advanceTimeBy(WifiFollower.QUICK_MS + 1)
            assertEquals(WifiState.CONNECTING, c.state.value.wifiState, "read once after $old")
            advanceTimeBy(WifiFollower.QUICK_MS + 1)
            assertEquals(WifiState.CONNECTED, c.state.value.wifiState, "read twice after $old")
        }
    }

    @Test
    fun aWrongPasswordIsToldAfterAnAnswerThatSaidConnected() = runTest {
        val source = joined("connected", "failed")
        val c = controller(source)
        runCurrent()
        c.joinWifi(WifiJoin("home", SECRET_PSK, open = false))
        advanceTimeBy(WifiFollower.QUICK_MS + 1)
        assertEquals(WifiState.FAILED, c.state.value.wifiState)
    }

    @Test
    fun aRefusedJoinShowsTheStateFromBefore() = runTest {
        val source = FakeSource()
        val c = controller(source)
        runCurrent()
        c.joinWifi(WifiJoin("home", SECRET_PSK, open = false))
        runCurrent()
        source.snapshot.value = source.snapshot.value.copy(busy = true)
        runCurrent()
        assertEquals(WifiState.CONNECTING, c.state.value.wifiState)
        source.snapshot.value = source.snapshot.value.copy(busy = false)
        runCurrent()
        assertEquals(WifiState.OFF, c.state.value.wifiState)
    }

    @Test
    fun aLostLinkEndsTheWaitForAJoin() = runTest {
        val source = joined("off", "connecting")
        val c = controller(source)
        runCurrent()
        c.joinWifi(WifiJoin("home", SECRET_PSK, open = false))
        runCurrent()
        source.snapshot.value = source.snapshot.value.copy(connection = ConnectionState.Disconnected)
        runCurrent()
        assertNotEquals(WifiState.CONNECTING, c.state.value.wifiState)
        advanceTimeBy(WifiFollower.SLOW_MS * 3)
        assertEquals(0, source.calls.count { it == "refresh" })
    }

    @Test
    fun switchingWifiOffReadsAgainToo() = runTest {
        val source = joined("connected", "off")
        val c = controller(source)
        runCurrent()
        c.setWifiOn(false)
        runCurrent()
        assertNotEquals(WifiState.CONNECTING, c.state.value.wifiState)
        advanceTimeBy(WifiFollower.QUICK_MS + 1)
        assertEquals(WifiState.OFF, c.state.value.wifiState)
    }

    @Test
    fun theWifiPageGoesOnReadingAfterAFailureUntilTheSensorIsConnected() = runTest {
        val source = joined("failed", "failed", "failed", "connected")
        val c = controller(source)
        advanceTimeBy(WifiFollower.SLOW_MS * 3)
        assertEquals(0, source.calls.size, "nobody is on the page")
        c.watchWifi(true)
        advanceTimeBy(WifiFollower.SLOW_MS * 3 + 1)
        assertEquals(WifiState.CONNECTED, c.state.value.wifiState)
        advanceTimeBy(WifiFollower.SLOW_MS * 3)
        assertEquals(3, source.calls.size)
    }

    @Test
    fun theWifiPageGoesOnReadingASlowJoin() = runTest {
        val source = joined("connecting", "connecting")
        val c = controller(source)
        c.watchWifi(true)
        advanceTimeBy(WifiFollower.QUICK_MS * (WifiFollower.QUICK_READS + 1) + 1)
        val quick = source.calls.size
        advanceTimeBy(WifiFollower.SLOW_MS * 2)
        assertEquals(quick + 2, source.calls.size)
        c.watchWifi(false)
        advanceTimeBy(WifiFollower.SLOW_MS * 2)
        assertEquals(quick + 2, source.calls.size)
    }

    @Test
    fun noReadMeetsACommandOrASearch() = runTest {
        val source = joined("failed", "failed")
        source.snapshot.value = source.snapshot.value.copy(busy = true)
        val c = controller(source)
        c.watchWifi(true)
        advanceTimeBy(WifiFollower.SLOW_MS * 2)
        source.snapshot.value = source.snapshot.value.copy(busy = false, wifiScan = WifiScanState.Scanning)
        advanceTimeBy(WifiFollower.SLOW_MS * 2)
        assertEquals(0, source.calls.size)
    }

    @Test
    fun everyConfirmedKeyInTheTableHasADialog() {
        // `up.on` asks through [DeviceUploadController.begin], which needs the target it reads first.
        assertNull(DeviceConfigDialog.forField(ConfigFields.UP_ON, "1"))
        for (field in ConfigFields.ALL.filter { it.key != ConfigFields.UP_ON }) {
            when (val confirm = field.confirm) {
                Confirm.Never -> continue
                Confirm.Always -> assertNotNull(DeviceConfigDialog.forField(field.key, "1"), field.key)
                is Confirm.When -> assertNotNull(DeviceConfigDialog.forField(field.key, confirm.value), field.key)
            }
        }
        for (dialog in DeviceConfigDialog.FIELDS) assertTrue(dialog.field.needsConfirm(dialog.value), dialog.key)
        assertNull(DeviceConfigDialog.forField(ConfigFields.BLE_PAIR, "random"))
        assertNull(DeviceConfigDialog.forField(ConfigFields.WIFI_ON, "1"))
    }

    @Test
    fun stickerIsRecordedOnlyAfterTheBoardConfirmsIt() = runTest {
        val source = FakeSource()
        val c = controller(source)
        val notices = collectNotices(c)
        val sticker = "PMS5003T-202604081332"
        source.sensorAnswer = config(sensor = SensorConfig("Plantower", "PMS5003T", sticker))
        c.saveSensor(sticker, stickerSource = STICKER_SOURCE_MANUAL)
        assertEquals(listOf("sensor sensor.vendor,sensor.model,sensor.serial"), source.calls)
        assertEquals(listOf("Plantower PMS5003T $sticker PMS5003T-20260408 manual"), source.recorded)
        assertEquals(listOf<DeviceConfigNotice>(DeviceConfigNotice.SensorSaved), notices)
    }

    @Test
    fun stickerTheBoardDidNotEchoIsNotRecorded() = runTest {
        val source = FakeSource()
        val c = controller(source)
        val notices = collectNotices(c)
        source.sensorAnswer = config(sensor = SensorConfig("Plantower", "PMS5003T", "PMS5003T-202604081333"))
        c.saveSensor("PMS5003T-202604081332", stickerSource = STICKER_SOURCE_BARCODE)
        assertEquals(emptyList(), source.recorded)
        assertEquals(listOf<DeviceConfigNotice>(DeviceConfigNotice.SensorNotConfirmed), notices)
    }

    @Test
    fun scannedStickerGoesThroughTheSameParserAndModelCheck() = runTest {
        val source = FakeSource()
        val c = controller(source)
        val notices = collectNotices(c)
        val sticker = "PMS5003T-202604081332"
        source.sensorAnswer = config(sensor = SensorConfig("Plantower", "PMS5003T", sticker))
        val scanned = StickerScans.read(null, " $sticker ", "unrecognized")?.value ?: error("not parsed")
        c.saveSensor(scanned, stickerSource = STICKER_SOURCE_BARCODE)
        assertEquals(listOf("Plantower PMS5003T $sticker PMS5003T-20260408 barcode"), source.recorded)
        // A scanned sticker of another model parses, and the model check still refuses it.
        val other = StickerScans.read(null, "PMS5003-202604081332", "unrecognized")?.value ?: error("not parsed")
        c.saveSensor(other, stickerSource = STICKER_SOURCE_BARCODE)
        assertEquals(1, source.recorded.size)
        assertEquals(listOf(DeviceConfigNotice.SensorSaved, DeviceConfigNotice.StickerInvalid), notices)
    }

    @Test
    fun stickerSaveFailureIsReported() = runTest {
        val source = FakeSource()
        val c = controller(source)
        val notices = collectNotices(c)
        c.saveSensor("PMS5003T-202604081332", stickerSource = STICKER_SOURCE_MANUAL)
        assertEquals(emptyList(), source.recorded)
        assertEquals(listOf<DeviceConfigNotice>(DeviceConfigNotice.SensorFailed), notices)
    }

    @Test
    fun unsupportedOrMalformedStickerIsNotSent() = runTest {
        val source = FakeSource()
        val c = controller(source)
        val notices = collectNotices(c)
        c.saveSensor("PMS5003-202604081332", stickerSource = STICKER_SOURCE_MANUAL)
        c.saveSensor("not a sticker", stickerSource = STICKER_SOURCE_MANUAL)
        assertEquals(emptyList(), source.calls)
        assertEquals(listOf<DeviceConfigNotice>(DeviceConfigNotice.StickerInvalid, DeviceConfigNotice.StickerInvalid), notices)
    }

    @Test
    fun stickerIsRefusedDuringASync() = runTest {
        val source = FakeSource(syncRunning = true)
        val c = controller(source)
        val notices = collectNotices(c)
        c.saveSensor("PMS5003T-202604081332", stickerSource = STICKER_SOURCE_MANUAL)
        assertEquals(emptyList(), source.calls)
        assertEquals(listOf<DeviceConfigNotice>(DeviceConfigNotice.SensorBusy), notices)
    }

    @Test
    fun platformActionsAreLeftToThePlatform() = runTest {
        val source = FakeSource()
        val c = controller(source)
        assertFalse(c.onAction(DeviceConfigAction.RequestLanAccess))
        assertFalse(c.onAction(DeviceConfigAction.ScanSticker))
        assertTrue(c.onAction(DeviceConfigAction.RequestReboot))
        assertEquals(DeviceConfigDialog.Reboot, c.dialog.value)
        assertEquals(emptyList(), source.calls)
    }

    @Test
    fun secretsNeverAppearInToString() {
        val pairing = PairingChoice(PairMode.FIXED, SECRET_PIN)
        val join = WifiJoin("home", SECRET_PSK, open = false)
        val action = DeviceConfigAction.JoinWifi(join)
        val savePairing = DeviceConfigAction.SavePairing(pairing)
        val snapshot = config()
        val state = DeviceConfigUiState(DeviceConfigSnapshot(config = snapshot, hasLanToken = true))
        val patch = ConfigPatch.build {
            blePin(SECRET_PIN)
            wifiPsk(SECRET_PSK)
        }
        for (text in listOf(pairing, join, action, savePairing, snapshot, state, patch, snapshot.config.ble).map { it.toString() }) {
            assertFalse(SECRET_PIN in text, text)
            assertFalse(SECRET_PSK in text, text)
            assertFalse("123456" in text, text)
        }
        assertTrue("home" in join.toString())
    }

    @Test
    fun redactedHoldersStillCompareByValue() {
        assertEquals(PairingChoice(PairMode.FIXED, SECRET_PIN), PairingChoice(PairMode.FIXED, SECRET_PIN))
        assertFalse(PairingChoice(PairMode.FIXED, SECRET_PIN) == PairingChoice(PairMode.FIXED, "000000"))
        assertEquals(WifiJoin("home", SECRET_PSK, false), WifiJoin("home", SECRET_PSK, false))
        assertFalse(WifiJoin("home", SECRET_PSK, false) == WifiJoin("home", "other passphrase", false))
    }

    @Test
    fun locationWritesRequireSupportAndMatchingReadback() = runTest {
        val source = FakeSource()
        source.locationAnswer = LocationConfig(cell = "", resolution = 8, country = "")
        val c = controller(source)
        c.acceptLocationCell(CELL8, 8)
        c.selectLocationCountry("us")
        source.locationAnswer = LocationConfig(cell = CELL8, resolution = 8, country = "US")
        c.saveLocation()
        assertEquals(listOf("location.cell=$CELL8\nlocation.resolution=8\nlocation.country=US\n"), source.wire)
        assertEquals(DeviceLocationResult.SAVED, c.state.value.location.result)
        c.selectLocationCountry("CA")
        c.saveLocation()
        assertEquals(DeviceLocationResult.NOT_CONFIRMED, c.state.value.location.result)
    }

    @Test
    fun aPhoneFixDraftsItsCellOnlyWhenNoneIsChosenAndSendsNothing() = runTest {
        val source = FakeSource()
        source.locationAnswer = LocationConfig(cell = "", resolution = 8, country = "")
        val c = controller(source)
        var asked = 0
        c.locate { resolution ->
            asked = resolution
            CELL8
        }
        assertEquals(8, asked, "the fix is asked at the Thing's resolution")
        assertEquals(PhoneFixState(cell = CELL8, serial = 1), c.state.value.phoneFix)
        assertEquals(CELL8, c.state.value.location.draft.cell, "the first fix drafts its cell")
        c.locate { OTHER_CELL8 }
        assertEquals(PhoneFixState(cell = OTHER_CELL8, serial = 2), c.state.value.phoneFix)
        assertEquals(CELL8, c.state.value.location.draft.cell, "a later fix only moves the map")
        assertEquals(emptyList(), source.wire, "only Save sends the drafted cell")
    }

    @Test
    fun aPhoneFixKeepsACellThePersonChose() = runTest {
        val source = FakeSource()
        source.locationAnswer = LocationConfig(cell = "", resolution = 8, country = "")
        val c = controller(source)
        c.acceptLocationCell(OTHER_CELL8, 8)
        c.locate { CELL8 }
        assertEquals(OTHER_CELL8, c.state.value.location.draft.cell)
    }

    @Test
    fun aFoundCountryFillsOnlyAnEmptyCountry() = runTest {
        val source = FakeSource()
        source.locationAnswer = LocationConfig(cell = "", resolution = 8, country = "")
        val asked = mutableListOf<String>()
        val c = controller(source, countryOf = { cell ->
            asked += cell
            if (cell == CELL8) "GH" else "TG"
        })
        c.acceptLocationCell(CELL8, 8)
        assertEquals("GH", c.state.value.location.draft.country)
        // A new cell replaces a country that was found, never one the person typed.
        c.acceptLocationCell(OTHER_CELL8, 8)
        assertEquals("TG", c.state.value.location.draft.country)
        c.selectLocationCountry("ng")
        c.acceptLocationCell(CELL8, 8)
        assertEquals("NG", c.state.value.location.draft.country)
        assertEquals(listOf(CELL8, OTHER_CELL8), asked)
        // Clear drops a found country with its cell, and keeps a typed one.
        c.clearLocation()
        assertEquals("NG", c.state.value.location.draft.country)
        c.selectLocationCountry("")
        c.acceptLocationCell(CELL8, 8)
        c.clearLocation()
        assertEquals("", c.state.value.location.draft.country)
        assertEquals(emptyList(), source.wire)
    }

    @Test
    fun aFoundCountryNeverReplacesTheBoardCountry() = runTest {
        val source = FakeSource()
        source.locationAnswer = LocationConfig(cell = OTHER_CELL8, resolution = 8, country = "GH")
        var asked = false
        val c = controller(source, countryOf = {
            asked = true
            "TG"
        })
        c.acceptLocationCell(CELL8, 8)
        assertEquals("GH", c.state.value.location.draft.country)
        assertFalse(asked)
    }

    @Test
    fun aTypedCountryWinsOverALookupStillRunning() = runTest {
        val source = FakeSource()
        source.locationAnswer = LocationConfig(cell = "", resolution = 8, country = "")
        val found = CompletableDeferred<String?>()
        val c = controller(source, countryOf = { found.await() })
        c.acceptLocationCell(CELL8, 8)
        c.selectLocationCountry("ng")
        found.complete("GH")
        assertEquals("NG", c.state.value.location.draft.country)
    }

    @Test
    fun aSaveThatWaitedAcrossANewLinkSendsNothing() = runTest {
        val source = FakeSource()
        source.locationAnswer = LocationConfig(cell = CELL8, resolution = 8, country = "")
        val found = CompletableDeferred<String?>()
        val c = controller(source, countryOf = { found.await() })
        c.acceptLocationCell(OTHER_CELL8, 8)
        c.saveLocation()
        // The link drops and comes back. Page 1 is still being read when the lookup ends.
        source.snapshot.value = source.snapshot.value.copy(connection = ConnectionState.Disconnected)
        source.readGate = CompletableDeferred()
        source.snapshot.value = source.snapshot.value.copy(connection = ConnectionState.Ready(247))
        assertTrue(c.state.value.location.working)
        found.complete("GH")
        assertEquals(emptyList(), source.wire, "the reset form never reaches the board")
        source.readGate?.complete(Unit)
        assertEquals(CELL8, c.state.value.location.draft.cell)
        assertEquals(emptyList(), source.wire)
    }

    @Test
    fun aSaveThatWaitedOnASlowLookupSendsNothingWhileTheNewLinkReads() = runTest {
        val source = FakeSource()
        source.locationAnswer = LocationConfig(cell = CELL8, resolution = 8, country = "")
        val found = CompletableDeferred<String?>()
        // A lookup in the middle of reading the file does not stop at once when it is cancelled.
        val c = controller(source, countryOf = { withContext(NonCancellable) { found.await() } })
        c.acceptLocationCell(OTHER_CELL8, 8)
        c.saveLocation()
        source.snapshot.value = source.snapshot.value.copy(connection = ConnectionState.Disconnected)
        source.readGate = CompletableDeferred()
        source.snapshot.value = source.snapshot.value.copy(connection = ConnectionState.Ready(247))
        // The new link is reading page 1, so the form is working again when the waiting Save resumes.
        assertTrue(c.state.value.location.working)
        found.complete("GH")
        assertEquals(emptyList(), source.wire, "the reset form never reaches the board")
        source.readGate?.complete(Unit)
        assertEquals(CELL8, c.state.value.location.draft.cell)
        assertEquals(emptyList(), source.wire)
    }

    @Test
    fun aSavedCountryIsNeverReplacedByALaterCell() = runTest {
        val source = FakeSource()
        source.locationAnswer = LocationConfig(cell = "", resolution = 8, country = "")
        val c = controller(source, countryOf = { cell -> if (cell == CELL8) "GH" else "TG" })
        c.acceptLocationCell(CELL8, 8)
        source.locationAnswer = LocationConfig(cell = CELL8, resolution = 8, country = "GH")
        c.saveLocation()
        assertEquals(DeviceLocationResult.SAVED, c.state.value.location.result)
        c.acceptLocationCell(OTHER_CELL8, 8)
        assertEquals("GH", c.state.value.location.draft.country)
    }

    @Test
    fun saveWaitsForTheCountryLookup() = runTest {
        val source = FakeSource()
        source.locationAnswer = LocationConfig(cell = "", resolution = 8, country = "")
        val found = CompletableDeferred<String?>()
        val c = controller(source, countryOf = { found.await() })
        c.acceptLocationCell(CELL8, 8)
        c.saveLocation()
        assertEquals(emptyList(), source.wire, "nothing is sent while the country is looked up")
        assertTrue(c.state.value.location.working)
        source.locationAnswer = LocationConfig(cell = CELL8, resolution = 8, country = "GH")
        found.complete("GH")
        assertEquals(listOf("location.cell=$CELL8\nlocation.resolution=8\nlocation.country=GH\n"), source.wire)
        assertEquals(DeviceLocationResult.SAVED, c.state.value.location.result)
    }

    @Test
    fun aSlowPhoneFixTimesOutAsFailed() = runTest {
        val c = controller(FakeSource())
        var cancelled = false
        c.locate {
            try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        }
        assertTrue(c.state.value.phoneFix.locating)
        advanceTimeBy(DeviceConfigController.FIX_TIMEOUT_MS - 1)
        assertTrue(c.state.value.phoneFix.locating)
        advanceTimeBy(2)
        assertEquals(PhoneFixState(failed = true), c.state.value.phoneFix)
        assertTrue(cancelled, "the platform fix is stopped at the timeout")
    }

    @Test
    fun stopCancelsTheFixAndKeepsNothingFromIt() = runTest {
        val c = controller(FakeSource())
        var cancelled = false
        val answer = CompletableDeferred<String>()
        c.locate {
            try {
                answer.await()
            } finally {
                cancelled = true
            }
        }
        assertTrue(c.state.value.phoneFix.locating)
        c.stopLocating()
        assertTrue(cancelled)
        answer.complete(CELL8)
        advanceTimeBy(DeviceConfigController.FIX_TIMEOUT_MS + 1)
        assertEquals(PhoneFixState(), c.state.value.phoneFix)
        // A declined permission reads as a failed fix, and a new fix may start after a stop.
        c.locationDeclined()
        assertEquals(PhoneFixState(failed = true), c.state.value.phoneFix)
        c.locate { CELL8 }
        assertEquals(PhoneFixState(cell = CELL8, serial = 1), c.state.value.phoneFix)
    }

    /** The platform answers null when the phone has no location service or no provider is on. */
    @Test
    fun aPhoneWithoutALocationServiceReportsAFailedFix() = runTest {
        val c = controller(FakeSource())
        c.locate { null }
        assertEquals(PhoneFixState(failed = true), c.state.value.phoneFix)
        assertEquals("", c.state.value.location.draft.cell)
        // The owner helps themselves with a tap on the map, so the words about the phone location go.
        c.acceptLocationCell(CELL8, 8)
        assertEquals(PhoneFixState(), c.state.value.phoneFix)
    }

    @Test
    fun aFixThatThrowsFailsAndANotReadyLinkStartsNone() = runTest {
        val source = FakeSource()
        val c = controller(source)
        c.locate { error("no provider") }
        assertEquals(PhoneFixState(failed = true), c.state.value.phoneFix)
        source.snapshot.value = source.snapshot.value.copy(connection = ConnectionState.Disconnected)
        var asked = false
        c.locate {
            asked = true
            CELL8
        }
        assertFalse(asked, "the picker is read only without a ready link")
    }

    @Test
    fun onlyAPickedResolution8CellReachesTheWire() = runTest {
        val source = FakeSource()
        source.locationAnswer = LocationConfig(cell = "", resolution = 8, country = "")
        val c = controller(source)
        // A coordinate, a finer or coarser cell, or another resolution is never drafted.
        c.acceptLocationCell("5.5600,-0.2000", 8)
        c.acceptLocationCell("8928308280fffff", 8)
        c.acceptLocationCell("85283083fffffff", 8)
        c.acceptLocationCell("872830828ffffff", 8)
        c.acceptLocationCell(CELL8, 9)
        assertEquals("", c.state.value.location.draft.cell)
        c.acceptLocationCell(CELL8, 8)
        assertEquals(CELL8, c.state.value.location.draft.cell)
        c.selectLocationCountry("gh")
        assertEquals(emptyList(), source.wire, "a pick alone sends nothing")
        c.saveLocation()
        assertEquals(listOf("location.cell=$CELL8\nlocation.resolution=8\nlocation.country=GH\n"), source.wire)
    }

    @Test
    fun onlyAConfirmedValidCellCountsAsSaved() = runTest {
        val source = FakeSource()
        source.locationAnswer = LocationConfig(cell = "", resolution = 8, country = "GH")
        val c = controller(source)
        assertFalse(c.state.value.location.saved)
        c.acceptLocationCell(CELL8, 8)
        assertFalse(c.state.value.location.saved)
        source.locationAnswer = LocationConfig(cell = CELL8, resolution = 8, cellResolution = 8, country = "")
        c.saveLocation()
        assertTrue(c.state.value.location.saved)
        c.clearLocation()
        assertTrue(c.state.value.location.saved)
        source.locationAnswer = LocationConfig(cell = "", resolution = 8, country = "")
        c.saveLocation()
        assertFalse(c.state.value.location.saved)
    }

    @Test
    fun aCellFinerThanTheMaximumOrBadHexIsNoLocation() {
        assertTrue(LocationConfig(cell = "85283083fffffff", resolution = 8).hasCell())
        assertFalse(LocationConfig(cell = "8928308280fffff", resolution = 5).hasCell())
        assertFalse(LocationConfig(cell = "85283083fffffff", resolution = 5, cellResolution = 9).hasCell())
        assertFalse(LocationConfig(cell = "nothex", resolution = 5).hasCell())
        assertFalse(LocationConfig(cell = null, country = "GH").hasCell())
        assertFalse(LocationConfig(cell = "000000000000000", resolution = 8).hasCell(), "hex that is no H3 cell")
    }

    @Test
    fun unsupportedBusyOrCoarserWithoutFreshFixCannotWriteLocation() = runTest {
        val old = FakeSource()
        val unsupported = controller(old)
        unsupported.saveLocation()
        assertEquals(emptyList(), old.wire)
        val source = FakeSource()
        // A res 5 cell kept from before the res 8 rule cannot be refined without a fresh fix.
        source.locationAnswer = LocationConfig(cell = "85283083fffffff", resolution = 5, country = "US")
        val c = controller(source)
        assertTrue(c.state.value.location.draft.needsFix)
        c.saveLocation()
        assertEquals(emptyList(), source.wire)
        c.acceptLocationCell(CELL8, 8)
        source.snapshot.value = source.snapshot.value.copy(syncRunning = true)
        c.saveLocation()
        assertEquals(emptyList(), source.wire)
    }

    @Test
    fun aCountryFoundDuringAMobilityWriteIsKept() = runTest {
        val source = FakeSource()
        source.locationAnswer = LocationConfig(cell = "", resolution = 8, country = "")
        source.mobilityAnswer = ThingMobility.FIXED
        val found = CompletableDeferred<String?>()
        val c = controller(source, countryOf = { found.await() })
        c.acceptLocationCell(CELL8, 8)
        source.writeGate = CompletableDeferred()
        source.mobilityAnswer = ThingMobility.MOVING
        c.saveMobility(ThingMobility.MOVING)
        // This board says it has no upload pages, which proves nothing, so the notice shows.
        assertEquals(DeviceConfigDialog.PublishTrips(null), c.dialog.value)
        c.confirm()
        found.complete("GH")
        source.writeGate?.complete(Unit)
        val loc = c.state.value.location
        assertEquals(DeviceLocationResult.SAVED, loc.result)
        assertEquals(ThingMobility.MOVING, loc.mobility)
        assertEquals(CELL8, loc.draft.cell)
        assertEquals("GH", loc.draft.country, "the readback keeps the country found while it was sent")
    }

    @Test
    fun aMobilityWriteAcrossANewLinkLeavesTheResetForm() = runTest {
        val source = FakeSource()
        source.locationAnswer = LocationConfig(cell = CELL8, resolution = 8, country = "GH")
        source.mobilityAnswer = ThingMobility.FIXED
        val c = controller(source)
        source.writeGate = CompletableDeferred()
        source.mobilityAnswer = ThingMobility.MOVING
        c.saveMobility(ThingMobility.MOVING)
        // This board says it has no upload pages, which proves nothing, so the notice shows.
        assertEquals(DeviceConfigDialog.PublishTrips(null), c.dialog.value)
        c.confirm()
        source.snapshot.value = source.snapshot.value.copy(connection = ConnectionState.Disconnected)
        source.readGate = CompletableDeferred()
        source.snapshot.value = source.snapshot.value.copy(connection = ConnectionState.Ready(247))
        source.writeGate?.complete(Unit)
        // The new link is still reading page 1, so the old write leaves its form alone.
        assertTrue(c.state.value.location.working)
        assertEquals(null, c.state.value.location.result)
        source.readGate?.complete(Unit)
        assertEquals(ThingMobility.MOVING, c.state.value.location.mobility)
        assertEquals(null, c.state.value.location.result)
    }

    @Test
    fun aCountryFoundDuringAnAckIsKept() = runTest {
        val source = located(FakeSource(), cell = CELL8)
        val found = CompletableDeferred<String?>()
        val c = controller(source, manifest = board, countryOf = { found.await() })
        c.acceptLocationCell(OTHER_CELL8, 8)
        source.writeGate = CompletableDeferred()
        val ack = async(UnconfinedTestDispatcher(testScheduler)) { c.ackSetup(listOf(StepId.NAME)) }
        found.complete("GH")
        source.writeGate?.complete(Unit)
        assertTrue(ack.await())
        val loc = c.state.value.location
        assertFalse(loc.working)
        assertEquals(OTHER_CELL8, loc.draft.cell)
        assertEquals("GH", loc.draft.country, "the readback keeps the country found while the ack was sent")
    }

    @Test
    fun anAckAcrossANewLinkLeavesTheResetForm() = runTest {
        val source = located(FakeSource(), cell = CELL8)
        val c = controller(source, manifest = board)
        source.writeGate = CompletableDeferred()
        val ack = async(UnconfinedTestDispatcher(testScheduler)) { c.ackSetup(listOf(StepId.NAME)) }
        source.snapshot.value = source.snapshot.value.copy(connection = ConnectionState.Disconnected)
        source.readGate = CompletableDeferred()
        source.snapshot.value = source.snapshot.value.copy(connection = ConnectionState.Ready(247))
        source.writeGate?.complete(Unit)
        ack.await()
        // The new link is still reading page 1, so the old ack leaves its form alone.
        assertTrue(c.state.value.location.working)
        source.readGate?.complete(Unit)
        assertFalse(c.state.value.location.working)
        assertEquals(CELL8, c.state.value.location.draft.cell)
    }

    @Test
    fun aDraftThatDiffersFromTheBoardIsUnsaved() = runTest {
        val source = FakeSource()
        source.locationAnswer = LocationConfig(cell = CELL8, resolution = 8, country = "GH")
        source.mobilityAnswer = ThingMobility.FIXED
        val c = controller(source)
        assertFalse(c.state.value.location.unsaved)
        c.acceptLocationCell(OTHER_CELL8, 8)
        assertTrue(c.state.value.location.unsaved, "a new cell is not on the board yet")
        source.locationAnswer = LocationConfig(cell = OTHER_CELL8, resolution = 8, country = "GH")
        c.saveLocation()
        assertEquals(DeviceLocationResult.SAVED, c.state.value.location.result)
        assertFalse(c.state.value.location.unsaved)
        c.selectLocationCountry("EG")
        assertTrue(c.state.value.location.unsaved, "a new country is not on the board yet")
        c.selectLocationCountry("GH")
        assertFalse(c.state.value.location.unsaved)
        c.clearLocation()
        assertTrue(c.state.value.location.unsaved, "a cleared cell is not on the board yet")
    }

    @Test
    fun mobilityIsAnExplicitTapSentAloneAndReadBack() = runTest {
        val source = FakeSource()
        source.locationAnswer = LocationConfig(cell = CELL8, resolution = 8, country = "GH")
        source.mobilityAnswer = ThingMobility.FIXED
        val c = controller(source)
        assertEquals(ThingMobility.FIXED, c.state.value.location.mobility)
        assertTrue(c.state.value.location.located)
        c.saveMobility(ThingMobility.FIXED)
        assertEquals(emptyList(), source.wire, "the stored mobility is not sent again")
        source.mobilityAnswer = ThingMobility.MOVING
        c.saveMobility(ThingMobility.MOVING)
        // This board says it has no upload pages, which proves nothing, so the notice shows.
        assertEquals(DeviceConfigDialog.PublishTrips(null), c.dialog.value)
        c.confirm()
        assertEquals(listOf("thing.mobility=moving\n"), source.wire)
        assertEquals(DeviceLocationResult.SAVED, c.state.value.location.result)
        assertEquals(ThingMobility.MOVING, c.state.value.location.mobility)
        // The board did not keep the change, so the app says so and shows what it reads.
        source.mobilityAnswer = ThingMobility.MOVING
        c.saveMobility(ThingMobility.FIXED)
        assertEquals(DeviceLocationResult.NOT_CONFIRMED, c.state.value.location.result)
        assertEquals(ThingMobility.MOVING, c.state.value.location.mobility)
    }

    @Test
    fun firmwareWithoutMobilityIsNeverSentIt() = runTest {
        val source = FakeSource()
        source.locationAnswer = LocationConfig(cell = "", resolution = 8, country = "")
        val c = controller(source)
        assertEquals(null, c.state.value.location.mobility)
        c.saveMobility(ThingMobility.MOVING)
        assertEquals(emptyList(), source.wire)
        assertFalse(c.state.value.location.located)
    }

    @Test
    fun aMovingThingIsLocatedWithoutACellAndWarnsWithoutAReceiver() = runTest {
        val source = FakeSource()
        source.locationAnswer = LocationConfig(cell = "", resolution = 8, country = "")
        source.mobilityAnswer = ThingMobility.MOVING
        val c = controller(source)
        assertTrue(c.state.value.location.located)
        assertTrue(c.state.value.location.movingWithoutGnss)
        assertEquals(null, c.state.value.location.gnssCell)
        // A receiver with no fresh fix offers nothing, and a fix is offered as a cell only.
        source.locationAnswer = LocationConfig(cell = "", resolution = 8, country = "", gnssCellText = "")
        val noFix = controller(source).state.value.location
        assertFalse(noFix.movingWithoutGnss)
        assertEquals(null, noFix.gnssCell)
        source.locationAnswer = LocationConfig(cell = "", resolution = 8, country = "", gnssCellText = CELL8)
        assertEquals(CELL8, controller(source).state.value.location.gnssCell)
    }

    @Test
    fun aNewCellOverAStoredOneIsFlaggedAsASplit() = runTest {
        val source = FakeSource()
        source.locationAnswer = LocationConfig(cell = "", resolution = 8, country = "")
        val empty = controller(source)
        empty.acceptLocationCell(CELL8, 8)
        assertFalse(empty.state.value.location.cellChanges, "a first cell splits nothing")
        source.locationAnswer = LocationConfig(cell = CELL8, resolution = 8, country = "")
        val c = controller(source)
        assertFalse(c.state.value.location.cellChanges)
        c.acceptLocationCell(OTHER_CELL8, 8)
        assertTrue(c.state.value.location.cellChanges)
        source.locationAnswer = LocationConfig(cell = OTHER_CELL8, resolution = 8, country = "")
        c.saveLocation()
        assertFalse(c.state.value.location.cellChanges)
    }

    // ------------------------------------------------------------------ owner site (#272)

    private val roof = ThingSite(title = "Roof", provider = "", url = "", description = "", deploymentId = "accra-1")

    @Test
    fun siteFieldsShowOnlyWhenPage5AnswersAndAreHiddenOnError1() = runTest {
        val supported = FakeSource().apply { siteAnswer = roof }
        val c = controller(supported)
        assertEquals(true, c.state.value.site.supported)
        assertEquals(roof, c.state.value.site.draft)
        assertEquals(1, supported.siteReads, "read once when the link turns ready")
        val legacy = FakeSource()
        assertEquals(false, controller(legacy).state.value.site.supported, "page 5 ERROR 1 hides the fields")
    }

    @Test
    fun aPage6FailureAfterPage5IsAnErrorNotUnsupported() = runTest {
        val source = FakeSource().apply { siteError = IllegalStateException("page 6 ERROR 1") }
        val c = controller(source)
        advanceTimeBy(1_000)
        assertEquals(null, c.state.value.site.supported)
        assertEquals(DeviceSiteResult.READ_FAILED, c.state.value.site.result)
        assertFalse(c.state.value.site.canSave)
        assertEquals(3, source.siteReads, "a failed read is tried three times in all")
    }

    @Test
    fun retryReadsTheSiteAgainAndSendsNothing() = runTest {
        val source = FakeSource().apply { siteError = IllegalStateException("page 6 ERROR 1") }
        val c = controller(source)
        advanceTimeBy(1_000)
        assertEquals(DeviceSiteResult.READ_FAILED, c.state.value.site.result)
        source.calls.clear()
        source.siteError = null
        source.siteAnswer = roof
        c.onAction(DeviceConfigAction.RetrySite)
        assertEquals(true, c.state.value.site.supported)
        assertEquals(null, c.state.value.site.result)
        assertEquals(4, source.siteReads)
        assertEquals(emptyList(), source.calls, "Retry reads pages 5 and 6 only")
        assertEquals(emptyList(), source.wire)
    }

    @Test
    fun aRefreshWhoseSiteReadMeetsTheConfigReadStillShowsTheSite() = runTest {
        val source = FakeSource().apply { siteAnswer = roof }
        val c = controller(source)
        assertEquals(true, c.state.value.site.supported)
        assertEquals(1, source.siteReads)
        source.siteBusyReads = 1
        source.snapshot.value = source.snapshot.value.copy(busy = true)
        c.refresh()
        assertEquals(listOf("refresh"), source.calls)
        assertEquals(2, source.siteReads, "the first read met the page 0 read")
        advanceTimeBy(1_000)
        assertEquals(2, source.siteReads, "the next read waits for the link")
        assertEquals(null, c.state.value.site.result)
        source.snapshot.value = source.snapshot.value.copy(busy = false)
        assertEquals(3, source.siteReads)
        assertEquals(true, c.state.value.site.supported)
        assertEquals(roof, c.state.value.site.draft)
        assertEquals(null, c.state.value.site.result, "no read failure from the race")
    }

    @Test
    fun aSiteReadThatMeetsABusyLinkIsTriedAgain() = runTest {
        val source = FakeSource().apply {
            siteAnswer = roof
            siteError = IllegalStateException("link busy")
        }
        val c = controller(source)
        assertEquals(null, c.state.value.site.result, "no failure while tries remain")
        source.siteError = null
        advanceTimeBy(1_000)
        assertEquals(true, c.state.value.site.supported)
        assertEquals(roof, c.state.value.site.draft)
        assertEquals(2, source.siteReads)
    }

    /** The page where people share asks for the name alone, so it sends no other draft, and keeps those for the Site card. */
    @Test
    fun thePublicNameIsSavedAlone() = runTest {
        val source = FakeSource().apply { siteAnswer = roof }
        val c = controller(source)
        c.onAction(DeviceConfigAction.SiteValue(SiteField.TITLE, "x".repeat(200)))
        c.onAction(DeviceConfigAction.SavePublicName)
        assertEquals(emptyList(), source.sitePatches, "there is no name yet")
        c.onAction(DeviceConfigAction.SiteValue(SiteField.PROVIDER, "Our street"))
        source.siteAnswer = roof.copy(provider = "Our street")
        c.onAction(DeviceConfigAction.SavePublicName)
        assertEquals("owner.provider=Our street", source.sitePatches.single().encode().trim())
        assertEquals("Our street", c.state.value.site.stored.provider)
        assertEquals("x".repeat(200), c.state.value.site.draft.title, "the other draft stays")
        assertEquals(DeviceSiteResult.SAVED, c.state.value.site.result)
    }

    /** The missing detail of a storage is on the settings page, so the page over it goes. */
    @Test
    fun theWayToADetailLeavesThePage() = runTest {
        val c = controller(FakeSource().apply { siteAnswer = roof })
        c.onAction(DeviceConfigAction.OpenUploadPage(UploadPage.STORAGE))
        assertEquals(UploadPage.STORAGE, c.state.value.uploadPage)
        c.onAction(DeviceConfigAction.FixCollection(CollectionGap.NO_HOST_URL))
        assertEquals(null, c.state.value.uploadPage)
    }

    @Test
    fun typingNeverWritesOnlySaveDoes() = runTest {
        val source = FakeSource().apply { siteAnswer = roof }
        val c = controller(source)
        c.onAction(DeviceConfigAction.SiteValue(SiteField.TITLE, "School roof"))
        c.onAction(DeviceConfigAction.SiteValue(SiteField.URL, "https://opensensor.space"))
        assertEquals(emptyList(), source.wire, "a draft sends nothing")
        assertTrue(c.state.value.site.dirty)
        source.siteAnswer = roof.copy(title = "School roof", url = "https://opensensor.space")
        c.onAction(DeviceConfigAction.SaveSite)
        assertEquals(listOf("owner.title=School roof\nowner.url=https://opensensor.space\n"), source.wire)
        assertEquals(DeviceSiteResult.SAVED, c.state.value.site.result)
        assertFalse(c.state.value.site.dirty)
    }

    @Test
    fun anEmptiedValueIsSentAndAnUnchangedEmptyOneIsNot() = runTest {
        val source = FakeSource().apply { siteAnswer = roof }
        val c = controller(source)
        c.editSite(SiteField.DEPLOYMENT_ID, "")
        c.editSite(SiteField.PROVIDER, "")
        source.siteAnswer = roof.copy(deploymentId = "")
        c.saveSite()
        assertEquals(listOf("thing.deployment_id=\n"), source.wire)
        assertTrue(source.sitePatches.single().isSite, "site keys go in their own SET_CONFIG")
        assertEquals(listOf(ConfigFields.THING_DEPLOYMENT_ID), source.sitePatches.single().keys)
    }

    @Test
    fun anInvalidOrUnchangedDraftSendsNothing() = runTest {
        val source = FakeSource().apply { siteAnswer = roof }
        val c = controller(source)
        c.saveSite()
        assertEquals(emptyList(), source.wire, "nothing changed")
        c.editSite(SiteField.URL, "http://opensensor.space")
        assertEquals(mapOf(SiteField.URL to SiteProblem.SCHEME), c.state.value.site.problems)
        assertFalse(c.state.value.canSaveSite)
        c.saveSite()
        c.editSite(SiteField.URL, "https://opensensor.space")
        c.editSite(SiteField.DEPLOYMENT_ID, "unknown")
        c.saveSite()
        assertEquals(emptyList(), source.wire)
    }

    @Test
    fun siteSaveNeedsAnEditableIdleLinkAndASupportedBoard() = runTest {
        val legacy = FakeSource()
        val unsupported = controller(legacy)
        unsupported.editSite(SiteField.TITLE, "Roof")
        assertEquals(ThingSite(), unsupported.state.value.site.draft, "a board without site keys takes no typing")
        unsupported.saveSite()
        assertEquals(emptyList(), legacy.wire)

        val source = FakeSource().apply { siteAnswer = roof }
        val c = controller(source)
        c.editSite(SiteField.TITLE, "School")
        source.snapshot.value = source.snapshot.value.copy(syncRunning = true)
        c.saveSite()
        assertEquals(emptyList(), source.wire, "not during a sync")
        source.snapshot.value = source.snapshot.value.copy(syncRunning = false, busy = true)
        assertTrue(c.state.value.site.canSave, "the draft alone would allow a save")
        c.saveSite()
        assertEquals(emptyList(), source.sitePatches, "not while the link runs another command")
        source.snapshot.value = source.snapshot.value.copy(busy = false, connection = ConnectionState.Disconnected)
        c.saveSite()
        assertEquals(emptyList(), source.wire, "not without a link")
    }

    @Test
    fun aSiteWriteAcrossANewLinkLeavesTheResetForm() = runTest {
        val source = FakeSource().apply { siteAnswer = roof }
        val c = controller(source)
        c.editSite(SiteField.TITLE, "School")
        source.siteWriteGate = CompletableDeferred()
        c.saveSite()
        source.snapshot.value = source.snapshot.value.copy(connection = ConnectionState.Disconnected)
        source.siteReadGate = CompletableDeferred()
        source.snapshot.value = source.snapshot.value.copy(connection = ConnectionState.Ready(247))
        source.siteWriteGate?.complete(Unit)
        // The new link is still reading pages 5 and 6, so the old write leaves its form alone.
        assertTrue(c.state.value.site.working)
        assertEquals(null, c.state.value.site.result)
        source.siteReadGate?.complete(Unit)
        assertEquals(roof, c.state.value.site.draft)
        assertEquals(null, c.state.value.site.result)
    }

    @Test
    fun saveAndWaitReportsHowTheSaveEnded() = runTest {
        val source = FakeSource().apply { siteAnswer = roof }
        val c = controller(source)
        assertEquals(null, c.saveSiteAndWait(), "nothing changed, nothing sent")
        c.editSite(SiteField.TITLE, "School")
        assertEquals(DeviceSiteResult.NOT_CONFIRMED, c.saveSiteAndWait())
        source.siteWriteError = IllegalStateException("ERROR 12 nvs")
        assertEquals(DeviceSiteResult.FAILED, c.saveSiteAndWait())
        source.siteWriteError = null
        source.siteAnswer = roof.copy(title = "School")
        assertEquals(DeviceSiteResult.SAVED, c.saveSiteAndWait())
        assertEquals(3, source.sitePatches.size)
    }

    @Test
    fun aReadbackThatDiffersOrIsMissingIsNotConfirmed() = runTest {
        val source = FakeSource().apply { siteAnswer = roof }
        val c = controller(source)
        c.editSite(SiteField.TITLE, "School")
        source.siteAnswer = roof
        c.saveSite()
        assertEquals(DeviceSiteResult.NOT_CONFIRMED, c.state.value.site.result)
        assertEquals("School", c.state.value.site.draft.title, "the draft is kept to try again")
        source.siteAnswer = null
        c.saveSite()
        assertEquals(DeviceSiteResult.NOT_CONFIRMED, c.state.value.site.result)
    }

    @Test
    fun aRefusedSiteWriteFailsAndTheNextSuccessReadsEveryPageAgain() = runTest {
        val source = FakeSource().apply { siteAnswer = roof }
        val c = controller(source)
        source.calls.clear()
        c.editSite(SiteField.TITLE, "School")
        source.siteWriteError = IllegalStateException("ERROR 12 nvs")
        c.saveSite()
        assertEquals(DeviceSiteResult.FAILED, c.state.value.site.result)
        assertEquals("School", c.state.value.site.draft.title)
        assertEquals(emptyList(), source.calls, "no re-read yet")
        source.siteWriteError = null
        source.siteAnswer = roof.copy(title = "School")
        c.saveSite()
        assertEquals(DeviceSiteResult.SAVED, c.state.value.site.result)
        assertEquals(listOf("refresh"), source.calls, "page 0 is read again after the next success")
        c.editSite(SiteField.TITLE, "Roof")
        source.siteAnswer = roof
        c.saveSite()
        assertEquals(listOf("refresh"), source.calls, "only once")
    }

    private val theme = ConfigKeySpec("panel.theme", ConfigKeyType.ENUM, ConfigValues.Choices(listOf("light", "dark")), ConfigApplies.IMMEDIATELY, page = 7)
    private val reset = ConfigKeySpec("panel.reset", ConfigKeyType.BOOLEAN, null, ConfigApplies.ACTION, page = 7)

    /** Name, a required location and a board step with one setting and one action. */
    private val board = SetupManifest(
        setup = listOf(ManifestStep(StepId.NAME, false, emptyList()), ManifestStep(StepId.LOCATION, true, emptyList()), ManifestStep(StepId("panel"), false, listOf("panel.theme", "panel.reset"))),
        configKeys = mapOf(theme.key to theme, reset.key to reset),
    )
    private val boardV = SetupAck.version(listOf("name", "location", "panel"))

    private fun located(source: FakeSource, cell: String = "") = source.apply {
        locationAnswer = LocationConfig(cell = cell, resolution = 8, country = "")
        mobilityAnswer = ThingMobility.FIXED
    }

    @Test
    fun thePlanFollowsPageOneAndTheTemplate() = runTest {
        val source = located(FakeSource())
        val c = controller(source, manifest = board)
        val plan = assertNotNull(c.state.value.setupPlan)
        assertEquals(listOf(StepId.NAME, StepId.LOCATION, StepId("panel")), plan.steps.map { it.id })
        assertFalse(assertNotNull(plan.step(StepId.LOCATION)).satisfied)
        assertEquals(boardV, plan.version)
    }

    @Test
    fun noPlanBeforePageOneIsRead() = runTest {
        val c = controller(FakeSource(), manifest = board)
        assertNull(c.state.value.setupPlan)
    }

    @Test
    fun anAckSendsTheVersionWithTheBitsAndReadsThemBack() = runTest {
        val source = located(FakeSource())
        val c = controller(source, manifest = board)
        assertTrue(c.ackSetup(listOf(StepId.NAME)))
        assertEquals(listOf("thing.setup_v=$boardV\nthing.setup_ack=1\n"), source.wire)
        assertTrue(assertNotNull(c.state.value.setupPlan?.step(StepId.NAME)).acked)
        // A step already acked, or one without a bit, sends nothing more.
        assertTrue(c.ackSetup(listOf(StepId.NAME, StepId.SITE)))
        assertEquals(1, source.wire.size)
        assertTrue(c.ackSetup(listOf(StepId("panel"))))
        assertEquals("thing.setup_v=$boardV\nthing.setup_ack=5\n", source.wire.last())
    }

    @Test
    fun withoutDeclaredStepsAnAckSendsNothing() = runTest {
        val source = located(FakeSource(), cell = CELL8)
        val c = controller(source)
        assertTrue(c.ackSetup(listOf(StepId.LOCATION)))
        assertEquals(emptyList(), source.wire)
    }

    @Test
    fun anAckTheBoardDoesNotKeepFails() = runTest {
        val source = located(FakeSource()).apply { keepsSetup = false }
        val c = controller(source, manifest = board)
        val notices = collectNotices(c)
        assertFalse(c.ackSetup(listOf(StepId.NAME)))
        assertEquals(listOf<DeviceConfigNotice>(DeviceConfigNotice.Device(DeviceMessage.CommandFailed(DeviceMessage.Command.SET_CONFIG))), notices)
    }

    @Test
    fun anAckWaitsForAnEditableLink() = runTest {
        val source = located(FakeSource())
        val c = controller(source, manifest = board)
        val notices = collectNotices(c)
        source.snapshot.value = source.snapshot.value.copy(busy = true)
        assertFalse(c.ackSetup(listOf(StepId.NAME)))
        assertEquals(emptyList(), source.wire)
        assertEquals(listOf<DeviceConfigNotice>(DeviceConfigNotice.Device(DeviceMessage.Busy)), notices)
    }

    @Test
    fun pageSevenIsReadOnlyForATemplateWithBoardKeys() = runTest {
        val plain = located(FakeSource()).apply { boardAnswer = BoardSettings(mapOf("panel.theme" to "light")) }
        controller(plain)
        assertEquals(0, plain.boardReads)
        val source = located(FakeSource()).apply { boardAnswer = BoardSettings(mapOf("panel.theme" to "light")) }
        val c = controller(source, manifest = board)
        assertEquals(1, source.boardReads)
        assertEquals("light", c.state.value.board.value("panel.theme"))
    }

    @Test
    fun aBoardSaveSendsOnlyChangedValuesAndChecksTheReadback() = runTest {
        val source = located(FakeSource()).apply { boardAnswer = BoardSettings(mapOf("panel.theme" to "light")) }
        val c = controller(source, manifest = board)
        val fields = assertNotNull(c.state.value.setupPlan?.step(StepId("panel"))).fields
        assertTrue(c.saveBoardAndWait(fields), "nothing changed")
        assertEquals(emptyList(), source.wire)
        c.editBoard("panel.theme", "dark")
        assertTrue(c.saveBoardAndWait(fields))
        assertEquals(listOf("panel.theme=dark\n"), source.wire)
        assertEquals(DeviceBoardResult.SAVED, c.state.value.board.result)
        assertEquals("dark", c.state.value.board.value("panel.theme"))
        source.keepsBoard = false
        c.editBoard("panel.theme", "light")
        assertFalse(c.saveBoardAndWait(fields))
        assertEquals(DeviceBoardResult.NOT_CONFIRMED, c.state.value.board.result)
    }

    @Test
    fun aBoardWriteAcrossANewLinkLeavesTheResetForm() = runTest {
        val source = located(FakeSource()).apply { boardAnswer = BoardSettings(mapOf("panel.theme" to "light")) }
        val c = controller(source, manifest = board)
        val fields = assertNotNull(c.state.value.setupPlan?.step(StepId("panel"))).fields
        c.editBoard("panel.theme", "dark")
        source.boardWriteGate = CompletableDeferred()
        val save = async(UnconfinedTestDispatcher(testScheduler)) { c.saveBoardAndWait(fields) }
        source.snapshot.value = source.snapshot.value.copy(connection = ConnectionState.Disconnected)
        source.boardReadGate = CompletableDeferred()
        source.snapshot.value = source.snapshot.value.copy(connection = ConnectionState.Ready(247))
        source.boardWriteGate?.complete(Unit)
        save.await()
        // The new link is still reading page 7, so the old write leaves its form alone.
        assertTrue(c.state.value.board.working)
        assertEquals(null, c.state.value.board.result)
        source.boardReadGate?.complete(Unit)
        assertEquals("dark", c.state.value.board.value("panel.theme"))
        assertEquals(null, c.state.value.board.result)
    }

    @Test
    fun theSettingsSaveSendsTheSectionValues() = runTest {
        val manifest = board.copy(settings = listOf(ManifestSection(StepId("panel"), listOf("panel.theme"))))
        val source = located(FakeSource()).apply { boardAnswer = BoardSettings(mapOf("panel.theme" to "light")) }
        val c = controller(source, manifest = manifest)
        val section = c.state.value.sections.filterIsInstance<DeviceSection.Board>().single()
        assertEquals(StepId("panel"), section.id)
        c.onAction(DeviceConfigAction.BoardValue("panel.theme", "dark"))
        c.onAction(DeviceConfigAction.SaveBoard(section.fields))
        assertEquals(listOf("panel.theme=dark\n"), source.wire)
        assertEquals(DeviceBoardResult.SAVED, c.state.value.board.result)
    }

    @Test
    fun aBoardValueOutsideItsTypeIsNeverSent() = runTest {
        val source = located(FakeSource()).apply { boardAnswer = BoardSettings(mapOf("panel.theme" to "light")) }
        val c = controller(source, manifest = board)
        val notices = collectNotices(c)
        val fields = assertNotNull(c.state.value.setupPlan?.step(StepId("panel"))).fields
        c.editBoard("panel.theme", "neon")
        assertFalse(c.saveBoardAndWait(fields))
        assertEquals(emptyList(), source.wire)
        assertEquals(listOf<DeviceConfigNotice>(DeviceConfigNotice.Problem(ConfigProblem.FIELD_VALUE)), notices)
    }

    @Test
    fun aBoardActionAlwaysConfirmsFirst() = runTest {
        val source = located(FakeSource()).apply { boardAnswer = BoardSettings(emptyMap()) }
        val c = controller(source, manifest = board)
        val action = assertNotNull(c.state.value.setupPlan?.step(StepId("panel"))).fields.single { it.field.key == "panel.reset" }
        c.requestBoardAction(action)
        assertEquals(DeviceConfigDialog.BoardAction(action), c.dialog.value)
        assertEquals(emptyList(), source.wire)
        c.dismiss()
        assertEquals(emptyList(), source.wire)
        c.requestBoardAction(action)
        c.confirm()
        assertEquals(listOf("panel.reset=1\n"), source.wire)
        assertNull(c.dialog.value)
    }

    @Test
    fun aBoardActionWaitsForAQuietLink() = runTest {
        val source = located(FakeSource(syncRunning = true)).apply { boardAnswer = BoardSettings(emptyMap()) }
        val c = controller(source, manifest = board)
        val action = assertNotNull(c.state.value.setupPlan?.step(StepId("panel"))).fields.single { it.field.key == "panel.reset" }
        c.requestBoardAction(action)
        assertNull(c.dialog.value)
        c.requestBoardAction(assertNotNull(c.state.value.setupPlan?.step(StepId("panel"))).fields.first())
        assertNull(c.dialog.value, "only an action opens the dialog")
    }

    private fun gnssPage(cell: String) = DeviceConfig.parse("""{"location":{"cell":"","resolution":8,"gnss_cell":"$cell"},"thing":{"mobility":"fixed"}}""")

    @Test
    fun anOpenLocationFormReadsTheReceiverAndKeepsWhatWasTyped() = runTest {
        val source = FakeSource().apply { locationAnswer = gnssPage("").location }
        val c = controller(source)
        assertNull(c.state.value.location.gnssCell)
        c.selectLocationCountry("EG")
        source.peekAnswer = gnssPage(CELL8)
        advanceTimeBy(600_000)
        assertEquals(0, source.peeks, "the form is not on the screen")
        c.showGps(true)
        runCurrent()
        assertEquals(1, source.peeks)
        assertEquals(CELL8, c.state.value.location.gnssCell, "the area map offers the new position")
        assertEquals("EG", c.state.value.location.draft.country)
        c.showGps(false)
        advanceTimeBy(600_000)
        assertEquals(1, source.peeks)
    }

    @Test
    fun aQuietReadWaitsForARunningSync() = runTest {
        val source = FakeSource(syncRunning = true).apply { peekAnswer = gnssPage("") }
        val c = controller(source)
        c.showGps(true)
        advanceTimeBy(60_000)
        assertEquals(0, source.peeks)
        source.snapshot.update { it.copy(syncRunning = false) }
        runCurrent()
        assertEquals(1, source.peeks)
    }

    @Test
    fun theGpsOfTheConnectedSensorIsInTheState() = runTest {
        val sights = GpsSights()
        val source = FakeSource().apply { snapshot.update { it.copy(info = v2Info.copy(thing = "thing-1")) } }
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        val c = DeviceConfigController(scope, source, MutableStateFlow(DetailLevel.SIMPLE), templates = MutableStateFlow(emptyList()), sights = sights.all)
        sights.record("thing-2", gnssPage(CELL8), 1)
        assertNull(c.state.value.gps)
        sights.record("thing-1", gnssPage(CELL8), 1)
        assertEquals(GpsState.FOUND, c.state.value.gps?.state)
    }
}
