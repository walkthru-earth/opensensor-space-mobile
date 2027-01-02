package space.opensensor.device

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import space.opensensor.data.DeviceMessage
import space.opensensor.data.ble.ConfigSnapshot
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.ble.TransportKind
import space.opensensor.data.history.Metrics
import space.opensensor.data.protocol.BleConfig
import space.opensensor.data.protocol.ConfigPatch
import space.opensensor.data.protocol.DeviceConfig
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.LanConfig
import space.opensensor.data.protocol.LocationConfig
import space.opensensor.data.protocol.ThingConfig
import space.opensensor.data.protocol.UploadKind
import space.opensensor.data.protocol.UploadTarget
import space.opensensor.data.protocol.WifiConfig
import space.opensensor.model.SiteField
import space.opensensor.model.ThingSite
import space.opensensor.settings.DetailLevel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val THING = "53315f5f-cb85-4d8d-b623-d56266084189"
private const val OTHER_THING = "0f0e0d0c-cb85-4d8d-b623-d56266084189"

/** A board that somebody used: an upload with keys, a name, a place, Wi-Fi and two phones. */
internal class UsedBoard(transport: TransportKind = TransportKind.BLE) : DeviceConfigSource {
    override val snapshot = MutableStateFlow(
        DeviceConfigSnapshot(address = "AA", connection = ConnectionState.Ready(247), transport = transport, info = DeviceInfo(proto = 3, thing = THING)),
    )
    override val notices = MutableSharedFlow<DeviceConfigNotice>()

    var target: UploadTarget? = UploadTarget(on = true, kind = UploadKind.S3, complete = true, gen = 3)
    var site: ThingSite? = ThingSite(title = "Kitchen", provider = "Me", url = "", description = "", deploymentId = "")
    var cell = "8828308281fffff"
    var country = "US"
    var mobility = "moving"
    var setupAck = 7
    var hasPlace = true
    var wifi: WifiConfig? = WifiConfig(on = 1, ssid = "home", pskSet = 1, state = "connected")
    var bonds: Int? = 2
    var pair = "random"

    /** Each request the board took, as its lines. */
    val sent = mutableListOf<String>()

    /** The link drops when the request with this key comes, before or after the board took it. */
    var cutOn: String? = null
    var cutAfterTaking = false

    /** The board answers a request with this key with an error each time, and changes nothing. */
    var refuses: String? = null

    /** The board says yes to a request with this key and changes nothing. */
    var ignores: String? = null

    /** Runs after each request the board took. */
    var afterWrite: (String) -> Unit = {}

    /** How often `ble.clear_bonds` is answered before the count falls. */
    var bondsLag = 0
    var gate: CompletableDeferred<Unit>? = null

    fun cut() {
        snapshot.value = snapshot.value.copy(connection = ConnectionState.Disconnected, info = null)
    }

    /** The automatic sync takes or leaves the link. */
    fun sync(on: Boolean) {
        snapshot.value = snapshot.value.copy(syncRunning = on)
    }

    fun back(thing: String = THING, transport: TransportKind = TransportKind.BLE) {
        snapshot.value = snapshot.value.copy(connection = ConnectionState.Ready(247), info = DeviceInfo(proto = 3, thing = thing), transport = transport)
    }

    private fun linked() = check(snapshot.value.connection.isReady) { "no link" }

    private suspend fun take(patch: ConfigPatch, change: (Map<String, String>) -> Unit) {
        linked()
        gate?.await()
        val lines = patch.encode().lines().filter { it.isNotEmpty() }.associate { it.substringBefore('=') to it.substringAfter('=') }
        if (refuses in lines) error("ERROR 12")
        val cuts = cutOn in lines
        if (cuts) cutOn = null
        if (cuts && !cutAfterTaking) {
            cut()
            error("link lost")
        }
        sent += lines.keys.joinToString(",")
        if (ignores !in lines) change(lines)
        afterWrite(lines.keys.first())
        if (cuts) {
            cut()
            error("link lost")
        }
    }

    override suspend fun readUploadTarget(): UploadTarget? = linked().let { target }
    override suspend fun readSite(): ThingSite? = linked().let { site }
    override suspend fun readLocation(): DeviceConfig? {
        linked()
        if (!hasPlace) return null
        return DeviceConfig(location = LocationConfig(cell = cell, resolution = 8, country = country), thing = ThingConfig(mobility = mobility, setupV = 99, setupAck = setupAck))
    }

    private fun page0() = ConfigSnapshot(DeviceConfig(ble = BleConfig(pair = pair, bonds = bonds), wifi = wifi, lan = LanConfig(on = 1)), false, "{}", 1)
    override suspend fun readConfig(): ConfigSnapshot {
        linked()
        if (bondsAsked && bondsLag > 0 && --bondsLag == 0) bonds = 0
        return page0()
    }
    private var bondsAsked = false

    override suspend fun <T> onUploadLink(bluetoothOnly: Boolean, block: suspend (UploadLink) -> T): T = block(
        object : UploadLink {
            override suspend fun write(patch: ConfigPatch) = take(patch) { if (it["up.forget"] == "1") target = UploadTarget(on = false, complete = false, gen = 4) }
            override suspend fun discard() = Unit
            override suspend fun gen(): Long? = target?.gen
        },
    )

    override suspend fun writeSite(patch: ConfigPatch): ThingSite? {
        check(patch.isSite)
        take(patch) { lines -> if (lines.size == SiteField.entries.size && lines.values.all { it.isEmpty() }) site = ThingSite("", "", "", "", "") }
        return site
    }

    override suspend fun writeLocation(patch: ConfigPatch): DeviceConfig? {
        take(patch) {
            cell = it.getValue("location.cell")
            country = it.getValue("location.country")
            mobility = it.getValue("thing.mobility")
            setupAck = it.getValue("thing.setup_ack").toInt()
        }
        return readLocation()
    }

    override suspend fun applySensorConfig(patch: ConfigPatch): ConfigSnapshot {
        take(patch) {
            if (it["wifi.on"] == "0") wifi = WifiConfig(on = 0, ssid = it["wifi.ssid"], pskSet = if (it["wifi.psk"].isNullOrEmpty()) 0 else 1, state = "off")
            if (it["ble.clear_bonds"] == "1") {
                bondsAsked = true
                if (bondsLag == 0) bonds = 0
            }
        }
        return page0()
    }

    override fun refreshConfig() = Unit
    override fun applyConfig(patch: ConfigPatch, change: DeviceMessage.ConfigChange) = error("not used")
    override fun reboot() = error("never")
    override fun scanWifi() = Unit
    override fun clearWifiScan() = Unit
    override fun fetchToken() = Unit
    override fun rotateToken() = error("never on its own")
    override fun clearBonds() = error("never on its own")
    override suspend fun recordSensor(serial: String, vendor: String, model: String, batch: String, source: String) = Unit
    override fun reconnect() = Unit
    override fun reconnectOverBluetooth() = Unit
}

private const val UPLOAD = "up.forget"
private const val NAME = "owner.title"
private const val PLACE = "location.cell"
private const val WIFI = "wifi.on"
private const val PHONES = "ble.clear_bonds"

@OptIn(ExperimentalCoroutinesApi::class)
class GiveAwayControllerTest {
    init {
        Metrics.install(emptyList())
    }

    private fun TestScope.controller(board: DeviceConfigSource): DeviceConfigController =
        DeviceConfigController(CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)), board, flowOf(DetailLevel.SIMPLE), time = testTimeSource)

    private val DeviceConfigController.page get() = state.value.giveAway

    private fun TestScope.pass(ms: Long = 60_000) = advanceTimeBy(ms)

    /** The first key of each request, in the order the board took them. */
    private val UsedBoard.order get() = sent.map { it.substringBefore(',') }

    private fun TestScope.started(board: UsedBoard): DeviceConfigController = controller(board).also {
        it.openGiveAway()
        pass()
        it.askGiveAway()
        it.confirmGiveAway()
        pass()
    }

    @Test
    fun openingThePageAndItsButtonSendNothing() = runTest {
        val board = UsedBoard()
        val c = controller(board)
        c.openGiveAway()
        pass()
        assertEquals(GiveAwayPart.entries.toList(), c.page.left)
        // No yes without the question.
        c.confirmGiveAway()
        pass()
        c.askGiveAway()
        assertTrue(c.page.asking)
        pass()
        c.dismissGiveAway()
        c.confirmGiveAway()
        pass()
        assertEquals(emptyList(), board.sent)
        assertFalse(c.page.done)
    }

    @Test
    fun oneYesClearsAllInOrderWithThePhonesLast() = runTest {
        val board = UsedBoard()
        val c = started(board)
        assertEquals(listOf(UPLOAD, NAME, PLACE, WIFI, PHONES), board.order)
        assertEquals("wifi.on,wifi.ssid,wifi.psk", board.sent[3])
        assertEquals("ble.clear_bonds,lan.rotate_token", board.sent[4])
        assertTrue(c.page.done)
        assertEquals(GiveAwayPart.entries.toSet(), c.page.cleared)
        assertEquals("fixed", board.mobility)
        assertEquals(0, board.setupAck)
        assertEquals(0, board.bonds)
        assertTrue(c.page.mayLeavePhone)
    }

    /** The link drops at each step, with the request lost or only its answer. The page goes on by itself and says nothing too early. */
    @Test
    fun itGoesOnAfterALostLinkAtEachStep() = runTest {
        for (key in listOf(UPLOAD, NAME, PLACE, WIFI)) {
            for (taken in listOf(false, true)) {
                val case = "$key, taken $taken"
                val board = UsedBoard().apply {
                    cutOn = key
                    cutAfterTaking = taken
                }
                val c = started(board)
                val at = GiveAwayPart.entries[listOf(UPLOAD, NAME, PLACE, WIFI).indexOf(key)]
                assertTrue(c.page.open && c.page.agreed && !c.page.working, case)
                assertEquals(GiveAwayFound.UNKNOWN, c.page.of(at), case)
                assertEquals(GiveAwayPart.entries.take(at.ordinal).toSet(), c.page.cleared, case)
                assertTrue(GiveAwayPart.PHONES in c.page.left, case)
                assertFalse(c.page.done || c.page.mayLeavePhone, case)
                assertEquals(THING, c.page.thing, case)
                board.back()
                pass()
                assertTrue(c.page.done, case)
                assertEquals(PHONES, board.order.last(), case)
                assertEquals(1, board.order.count { it == PHONES }, case)
                c.closeGiveAway()
            }
        }
    }

    @Test
    fun aLinkLostWithThePhonesIsNeverCalledCleared() = runTest {
        val board = UsedBoard().apply {
            cutOn = PHONES
            cutAfterTaking = true
        }
        val c = started(board)
        assertFalse(c.page.done)
        assertFalse(GiveAwayPart.PHONES in c.page.cleared)
        assertTrue(c.page.phonesAsked && c.page.mayLeavePhone)
        assertFalse(c.page.agreed)
        // A phone that pairs now may be the one of the next owner, so nothing goes on by itself.
        board.bonds = 1
        val before = board.sent.size
        board.back()
        pass()
        assertEquals(before, board.sent.size)
        assertEquals(listOf(GiveAwayPart.PHONES), c.page.left)
    }

    @Test
    fun aCountThatFallsLateIsReadAgain() = runTest {
        val board = UsedBoard().apply { bondsLag = 2 }
        val c = started(board)
        assertTrue(c.page.done)
        assertEquals(1, board.order.count { it == PHONES })
    }

    @Test
    fun phonesThatStayAreSaid() = runTest {
        val board = UsedBoard().apply { ignores = PHONES }
        val c = started(board)
        assertEquals(2, board.order.count { it == PHONES })
        assertFalse(c.page.done)
        assertEquals(GiveAwayPart.PHONES, c.page.failed)
        assertEquals(listOf(GiveAwayPart.PHONES), c.page.left)
    }

    /** A board that refuses a part, or says yes and keeps it, stops the page there, and the phones keep their pairing. */
    @Test
    fun aPartThatIsNotConfirmedStopsThePage() = runTest {
        for (key in listOf(UPLOAD, NAME, PLACE, WIFI)) {
            for (silent in listOf(false, true)) {
                val board = UsedBoard().apply { if (silent) ignores = key else refuses = key }
                val c = started(board)
                val part = GiveAwayPart.entries[listOf(UPLOAD, NAME, PLACE, WIFI).indexOf(key)]
                assertEquals(part, c.page.failed, "$key, $silent")
                assertTrue(part in c.page.left && part !in c.page.cleared, key)
                assertFalse(PHONES in board.order, key)
                assertEquals(2, board.bonds)
                // The same yes still holds for another try.
                board.refuses = null
                board.ignores = null
                c.giveAwayAgain()
                pass()
                assertTrue(c.page.done, key)
                c.closeGiveAway()
            }
        }
    }

    /** `ERROR` 12 `nvs` after the target is gone means that a key may be left, though page 8 is empty already. */
    @Test
    fun anEmptyTargetIsNotEnoughWhenTheSensorDidNotAnswer() = runTest {
        val board = UsedBoard().apply {
            target = UploadTarget(on = false, complete = false, gen = 4)
            refuses = UPLOAD
        }
        val c = started(board)
        assertEquals(GiveAwayFound.EMPTY, c.page.of(GiveAwayPart.UPLOAD))
        assertFalse(GiveAwayPart.UPLOAD in c.page.cleared)
        assertEquals(GiveAwayPart.UPLOAD, c.page.failed)
        assertEquals(emptyList(), board.sent)
    }

    @Test
    fun whatAnotherPhoneWritesMeanwhileKeepsThePhones() = runTest {
        val board = UsedBoard().apply { afterWrite = { if (it == WIFI) site = ThingSite("Again", "", "", "", "") } }
        val c = started(board)
        assertEquals(GiveAwayPart.NAME, c.page.failed)
        assertFalse(PHONES in board.order)
        assertFalse(GiveAwayPart.NAME in c.page.cleared)
    }

    /** Old firmware with no such pages. The app clears what it sees and says what the sensor does not show. */
    @Test
    fun whatTheFirmwareDoesNotShowIsNotCalledCleared() = runTest {
        val board = UsedBoard().apply {
            target = null
            site = null
            hasPlace = false
        }
        val c = started(board)
        assertEquals(listOf(WIFI, PHONES), board.order)
        assertTrue(c.page.done)
        assertEquals(listOf(GiveAwayPart.UPLOAD, GiveAwayPart.NAME, GiveAwayPart.PLACE), c.page.notShown)
        assertEquals(setOf(GiveAwayPart.WIFI, GiveAwayPart.PHONES), c.page.cleared)
    }

    /** A board that starts answers "no such page" for a while. What it showed before is not gone by that. */
    @Test
    fun aPartThatTheSensorShowedBeforeIsNotGoneWhenItsPageIsMissing() = runTest {
        for (key in listOf(NAME, PHONES)) {
            val board = UsedBoard()
            val (wifi, bonds) = board.wifi to board.bonds
            board.afterWrite = {
                if (key == NAME && (it == NAME || it == WIFI)) board.wifi = null
                if (key == PHONES && it == WIFI) board.bonds = null
            }
            val c = started(board)
            assertEquals(if (key == NAME) GiveAwayPart.WIFI else GiveAwayPart.PHONES, c.page.failed, key)
            assertFalse(PHONES in board.order, key)
            assertFalse(c.page.done || c.page.mayLeavePhone, key)
            board.afterWrite = {}
            if (key == NAME) board.wifi = wifi else board.bonds = bonds
            c.giveAwayAgain()
            pass()
            assertEquals(GiveAwayPart.entries.toSet(), c.page.cleared, key)
            c.closeGiveAway()
        }
    }

    @Test
    fun anotherSensorOnTheSameLinkIsNeverCleared() = runTest {
        val board = UsedBoard().apply { cutOn = NAME }
        val c = started(board)
        val before = board.sent.size
        board.back(thing = OTHER_THING)
        pass()
        assertEquals(before, board.sent.size)
        assertFalse(c.page.agreed)
        assertEquals(OTHER_THING, c.page.thing)
        assertEquals(emptySet(), c.page.cleared)
    }

    @Test
    fun aYesEndsWithItsTimeAndWithThePage() = runTest {
        val late = UsedBoard().apply { cutOn = PLACE }
        val c = started(late)
        pass(11 * 60_000)
        val before = late.sent.size
        late.back()
        pass()
        assertEquals(before, late.sent.size)
        assertFalse(c.page.agreed)
        assertTrue(GiveAwayPart.PLACE in c.page.left)

        val closed = UsedBoard().apply { cutOn = PLACE }
        val d = started(closed)
        d.closeGiveAway()
        d.openGiveAway()
        closed.back()
        pass()
        assertEquals(listOf(UPLOAD, NAME), closed.order)
    }

    @Test
    fun leavingThePageStopsAfterTheRequestOnItsWay() = runTest {
        val board = UsedBoard()
        val c = controller(board)
        c.openGiveAway()
        pass()
        c.askGiveAway()
        board.gate = CompletableDeferred()
        c.confirmGiveAway()
        c.closeGiveAway()
        board.gate?.complete(Unit)
        pass()
        assertEquals(listOf(UPLOAD), board.order)
        assertFalse(c.page.open)
    }

    /** The sensor is back and the automatic sync has the link first. A person who leaves then gets nothing cleared later. */
    @Test
    fun leavingWhileASyncHoldsTheLinkSendsNothingLater() = runTest {
        for (key in listOf(UPLOAD, NAME, PLACE, WIFI)) {
            for (opensAgain in listOf(false, true)) {
                val board = UsedBoard().apply { cutOn = key }
                val c = started(board)
                val before = board.sent.size
                board.sync(true)
                board.back()
                pass()
                assertTrue(c.page.agreed, key)
                c.closeGiveAway()
                if (opensAgain) c.openGiveAway()
                board.sync(false)
                pass()
                assertEquals(before, board.sent.size, "$key, opens again $opensAgain")
                if (opensAgain) assertEquals(GiveAwayPart.entries.size - before, c.page.left.size, key)
                c.closeGiveAway()
            }
        }
    }

    @Test
    fun leavingBetweenTwoTriesSendsNothingLater() = runTest {
        for (key in listOf(UPLOAD, NAME, PLACE, WIFI, PHONES)) {
            val board = UsedBoard()
            val c = controller(board)
            c.openGiveAway()
            pass()
            c.askGiveAway()
            board.refuses = key
            c.confirmGiveAway()
            pass(100)
            val before = board.sent.size
            assertTrue(c.page.working, key)
            c.closeGiveAway()
            board.refuses = null
            pass()
            assertEquals(before, board.sent.size, key)
            assertFalse(key in board.order, key)
        }
    }

    /** Waiting for a free link is no progress. */
    @Test
    fun aLongSyncInTheMiddleEndsTheYes() = runTest {
        for (key in listOf(UPLOAD, NAME, PLACE, WIFI)) {
            val board = UsedBoard().apply { afterWrite = { if (it == key) sync(true) } }
            val c = started(board)
            pass(20 * 60_000)
            val before = board.sent.size
            board.sync(false)
            pass()
            assertEquals(before, board.sent.size, key)
            assertFalse(c.page.agreed || c.page.working, key)
            assertNull(c.page.failed, key)
            assertTrue(GiveAwayPart.PHONES in c.page.left, key)
            c.closeGiveAway()
        }
    }

    @Test
    fun phonesAskedForWithNoAnswerAreClearedOnceTheSensorSaysSo() = runTest {
        val board = UsedBoard().apply {
            cutOn = PHONES
            cutAfterTaking = true
        }
        val c = started(board)
        assertFalse(GiveAwayPart.PHONES in c.page.cleared)
        val before = board.sent.size
        board.back()
        pass()
        assertEquals(before, board.sent.size)
        assertTrue(c.page.done)
        assertEquals(GiveAwayPart.entries.toSet(), c.page.cleared)
    }

    @Test
    fun itNeedsBluetoothAndAFreeSensor() = runTest {
        val lan = UsedBoard(TransportKind.LAN)
        val c = controller(lan)
        c.openGiveAway()
        pass()
        c.askGiveAway()
        assertFalse(c.page.asking)
        assertEquals(emptyMap(), c.page.found)

        val syncing = UsedBoard()
        val d = controller(syncing)
        d.openGiveAway()
        pass()
        d.askGiveAway()
        syncing.snapshot.value = syncing.snapshot.value.copy(syncRunning = true)
        d.confirmGiveAway()
        pass()
        assertEquals(emptyList(), syncing.sent)
        assertFalse(d.page.agreed)
    }

    @Test
    fun theFixedPinIsSaidAndNoRequestTouchesIt() = runTest {
        val board = UsedBoard().apply { pair = "fixed" }
        val c = started(board)
        assertTrue(c.page.fixedPin)
        assertTrue(board.sent.none { "ble.pin" in it || "ble.pair" in it })
    }

    @Test
    fun theMailHoldsTheIdAndNothingElse() {
        val mail = deletionMail("hi@example.org", "Delete & go", "Please.\nThing ID: $THING")
        assertEquals("mailto:hi@example.org?subject=Delete%20%26%20go&body=Please.%0D%0AThing%20ID%3A%20$THING", mail)
        assertEquals("mailto:a@b?subject=%D8%AD&body=", deletionMail("a@b", "ح", ""))
    }

    @Test
    fun theYesNamesNothingBeforeThePageKnowsTheSensor() = runTest {
        val board = UsedBoard().apply { cut() }
        val c = controller(board)
        c.openGiveAway()
        pass()
        assertNull(c.page.thing)
        c.askGiveAway()
        assertFalse(c.page.asking)
    }
}
