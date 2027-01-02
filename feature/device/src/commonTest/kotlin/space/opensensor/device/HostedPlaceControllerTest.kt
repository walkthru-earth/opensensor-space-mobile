package space.opensensor.device

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.ble.DeviceErrorException
import space.opensensor.data.ble.TransportKind
import space.opensensor.data.history.Metrics
import space.opensensor.data.protocol.ConfigFields
import space.opensensor.data.protocol.Frame
import space.opensensor.data.protocol.Opcode
import space.opensensor.data.protocol.ParquetVerify
import space.opensensor.data.protocol.ProtocolError
import space.opensensor.data.protocol.S3Flavor
import space.opensensor.data.protocol.S3Target
import space.opensensor.data.protocol.ThingMobility
import space.opensensor.data.protocol.UploadError
import space.opensensor.data.protocol.UploadKind
import space.opensensor.data.protocol.UploadState
import space.opensensor.data.protocol.UploadTarget
import space.opensensor.data.protocol.UploadTest
import space.opensensor.data.protocol.UploadTestResult
import space.opensensor.data.protocol.UploadTestState
import space.opensensor.data.protocol.sha256Hex
import space.opensensor.net.HttpJsonAnswer
import space.opensensor.net.HttpJsonEngine
import space.opensensor.net.HttpTransportException
import space.opensensor.settings.DetailLevel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val THING = "3f2b9c1e-6a7d-4e58-9b1c-2d4f6a8e0c13"
private const val OTHER = "3f2b9c1e-6a7d-4e58-9b1c-2d4f6a8e0c14"
private const val CELL = "883f5a98b7fffff"
private const val NOW_S = 1_900_000_000L

/**
 * A small stand in for the desk, with the rules of docs/desk.md. A yes on the page is good for one key. The same
 * receipt gets a new key after a new yes, until the board has sent its first file.
 */
private class StandInDesk(private val host: String = "https://place.opensensor.space") : HttpJsonEngine {
    var state = "open"
    private val yes = mutableSetOf<String>()

    /** The receipt that got the last key of each sensor, and how many keys it had. */
    private val first = mutableMapOf<String, String>()
    var keys = 0

    /** The board sent a file, or the sensor is public already. */
    val known = mutableSetOf<String>()

    /** Runs before each request for a key. It can throw as a network does. */
    var onKey: suspend () -> Unit = {}

    /** The next answer is lost after the key was made. */
    var losesAnswer = false
    var offline = false
    var overrides: HttpJsonAnswer? = null
    val asked = mutableListOf<String>()

    /** A person opens [link] and says yes. */
    fun sayYes(link: String) {
        yes += link.substringAfter("#proof=").substringBefore('&')
    }

    override suspend fun send(url: String, json: String?): HttpJsonAnswer {
        asked += url.substringAfter(host, "another host")
        if (offline) throw HttpTransportException("offline")
        if (json == null) return HttpJsonAnswer(200, """{"state":"$state"}""")
        onKey()
        overrides?.let { return it }
        val body = Json.parseToJsonElement(json).jsonObject.mapValues { it.value.jsonPrimitive.content }
        val (thing, receipt) = body.getValue("thing") to body.getValue("receipt")
        val may = yes.remove(ParquetVerify.sha256Hex("$thing.$receipt".encodeToByteArray())) && state == "open" && thing !in known && first.getOrPut(thing) { receipt } == receipt
        if (!may) return HttpJsonAnswer(403, """{"error":"refused"}""")
        keys++
        if (losesAnswer) {
            losesAnswer = false
            throw HttpTransportException("lost")
        }
        return HttpJsonAnswer(200, """{"secret":"${key(keys)}"}""")
    }

    val keyRequests get() = asked.count { it == "/v1/key" }

    /** As a day with no file. */
    fun aDayLater() = first.clear()

    fun key(number: Int) = "key-number-$number-of-the-desk"
}

@OptIn(ExperimentalCoroutinesApi::class)
class HostedPlaceControllerTest {
    init {
        Metrics.install(emptyList())
    }

    private val desk = StandInDesk()
    private val testsDesk = StandInDesk("https://place-dev.opensensor.space")
    private val vault = MemoryVault()
    private val allowed = MutableStateFlow(true)
    private val links = mutableListOf<String>()
    private var made = 0
    private var now = NOW_S

    private fun source() = UploadSource().apply {
        snapshot.value = snapshot.value.copy(info = snapshot.value.info?.copy(thing = THING))
        target = UploadTarget(on = false, complete = false, gen = 0, publicEndpoint = "")
        mobility = ThingMobility.FIXED
        cell = CELL
    }

    /** What the vault holds of the tries, and not to which store a sensor belongs. */
    private val tries get() = vault.texts.filterKeys { !it.endsWith(" store") }

    private fun receipts() = PlaceReceipts(vault) { ByteArray(32) { made.toByte() }.also { made++ } }

    private var scope: CoroutineScope? = null

    /** A fresh start of the app over the same [vault], as after it was killed. */
    private fun TestScope.app(source: UploadSource, offers: Boolean = true, level: DetailLevel = DetailLevel.SIMPLE): DeviceConfigController {
        scope?.cancel()
        val scope = CoroutineScope(backgroundScope.coroutineContext + Job(backgroundScope.coroutineContext[Job]) + UnconfinedTestDispatcher(testScheduler))
        this@HostedPlaceControllerTest.scope = scope
        val ports = HostedPlacePorts(listOf(PlaceDesk(HostedPlace.PRODUCTION, desk), PlaceDesk(HostedPlace.DEVELOPMENT, testsDesk)), receipts(), allowed)
        return DeviceConfigController(
            scope,
            source,
            MutableStateFlow(level),
            templates = MutableStateFlow(emptyList()),
            nowEpochS = { now },
            time = testTimeSource,
            place = ports.takeIf { offers },
            receipts = ports.receipts,
        )
    }

    private fun TestScope.opened(source: UploadSource) = app(source).also { it.showUpload(true) }

    private val DeviceConfigController.step get() = state.value.place.step

    /** The tap that opens the page, and the yes of the person there. */
    private fun DeviceConfigController.page(yes: Boolean = true) {
        openPlacePage(PlaceLanguage.ENGLISH) { links.add(it) }
        placeInFront(false)
        if (yes) desk.sayYes(links.last())
    }

    private fun UploadSource.secrets() = sent.mapNotNull { it[ConfigFields.UP_S3_SECRET] }

    /** Nobody finds a key or a receipt where a person or a log could. */
    private fun assertPrivate(c: DeviceConfigController) {
        val seen = c.state.value.toString() + c.dialog.value
        assertFalse("of-the-desk" in seen, "the key")
        tries.values.forEach { text -> assertFalse(text.split(' ')[1] in seen, "the receipt") }
        assertFalse(links.any { it in seen }, "the link")
    }

    @Test
    fun withTheSwitchInTheCodeOffNothingIsAskedOrShown() = runTest {
        val c = app(source(), offers = false)
        c.showUpload(true)
        c.page(yes = false.also { links += "" })
        c.goOnWithPlace()
        advanceTimeBy(60_000)
        assertNull(c.step)
        assertEquals(DeskState.CLOSED, c.state.value.place.shut)
        assertEquals(emptyList(), desk.asked)
        assertEquals(emptyMap(), tries)
    }

    /** An open storage form keeps every key away, so the tap that goes on closes it. */
    @Test
    fun aStorageFormLeftOpenDoesNotStopTheWay() = runTest {
        val source = source()
        val c = opened(source)
        c.openUploadForm()
        assertNotNull(c.state.value.upload.form)
        assertEquals(PlaceStep.OFFER, c.step)
        c.page()
        c.placeInFront(true)
        advanceTimeBy(1_000)
        assertEquals(PlaceStep.ON, c.step)
        assertNull(c.state.value.upload.form)
    }

    @Test
    fun theWholeWayWithNothingTyped() = runTest {
        val source = source()
        val c = opened(source)
        assertEquals(HostedPlaceState(PlaceStep.OFFER, "0c13"), c.state.value.place.copy(open = false))
        assertEquals(listOf("/v1/state"), desk.asked)
        c.page()
        assertEquals(PlaceStep.PAGE, c.step)
        assertTrue(links.single().startsWith("https://place.opensensor.space/#proof=") && links.single().endsWith("&end=0c13&lang=en"))
        c.placeInFront(true)
        advanceTimeBy(1_000)
        assertEquals(PlaceStep.ON, c.step)
        assertNull(c.dialog.value, "the yes on the page is the yes")
        assertEquals("1", source.sent.last()[ConfigFields.UP_ON])
        assertEquals(mapOf(ConfigFields.UP_ON to "0"), source.sent.first(), "upload is off while the target changes")
        assertEquals(listOf(desk.key(1)), source.secrets())
        assertTrue(source.sent.single { ConfigFields.UP_S3_SECRET in it }.let { it[ConfigFields.UP_S3_KEY_ID] == THING && it[ConfigFields.UP_COMMIT] == "1" })
        assertTrue(source.sentOn.all { it == TransportKind.BLE })
        val target = checkNotNull(source.target)
        assertTrue(target.on == true && target.holds(HostedPlace.PRODUCTION.draft(THING)))
        assertPrivate(c)

        // The receipt stays also after the first file, and the try is done then.
        assertEquals(listOf(false), tries.values.map { it.endsWith(" done") })
        source.status = source.status.copy(state = UploadState.IDLE, lastOk = NOW_S)
        c.retryUploadRead()
        advanceTimeBy(1_000)
        assertEquals(listOf(true), tries.values.map { it.endsWith(" done") })
        assertPrivate(c)
        assertEquals(1, desk.keyRequests)
    }

    /** Page 11 forgets the first file when the board starts again, and the receipt of the phone does not. */
    @Test
    fun aSensorThatSentAFileAndLostItsPlaceGetsNoButton() = runTest {
        for (sent in listOf(true, false)) {
            vault.texts.clear()
            links.clear()
            desk.aDayLater()
            val source = source()
            val c = opened(source)
            c.page()
            c.placeInFront(true)
            advanceTimeBy(1_000)
            if (sent) source.status = source.status.copy(state = UploadState.IDLE, lastOk = NOW_S)
            c.retryUploadRead()
            advanceTimeBy(1_000)
            source.target = UploadTarget(on = false, complete = false, gen = 9, publicEndpoint = "")
            source.status = source.status.copy(state = UploadState.OFF, lastOk = null, test = null)
            desk.asked.clear()
            val again = opened(source)
            assertEquals(if (sent) PlaceStep.NEEDS_NEW_KEY else PlaceStep.PAGE, again.step)
            assertEquals(emptyList(), desk.asked)
        }
    }

    @Test
    fun onlyASensorThatCanHaveAPlaceIsAskedFor() = runTest {
        val cases = mapOf<String, (UploadSource) -> Unit>(
            "moving" to { it.mobility = ThingMobility.MOVING },
            "a board that does not say" to { it.mobility = null },
            "no cell" to { it.cell = "" },
            "old firmware" to { it.target = it.target?.copy(publicEndpoint = null) },
            "no upload" to { it.target = null },
            "a store of its own" to { it.commitFromAnotherLink("mine") },
            "a store of its own that lost its keys" to {
                it.commitFromAnotherLink("mine")
                it.target = it.target?.copy(complete = false)
            },
            "no name" to { it.snapshot.value = it.snapshot.value.copy(info = it.snapshot.value.info?.copy(thing = null)) },
        )
        for ((name, change) in cases) {
            val c = opened(source().also(change))
            advanceTimeBy(60_000)
            assertNull(c.step, name)
            assertEquals(emptyList(), desk.asked, name)
        }
        val c = app(source())
        advanceTimeBy(60_000)
        assertEquals(emptyList(), desk.asked, "the card is not open")
        allowed.value = false
        c.showUpload(true)
        advanceTimeBy(60_000)
        assertEquals(emptyList(), desk.asked, "the requests to the internet are off")
        assertFalse(c.state.value.place.allowed, "the page names the switch")
        allowed.value = true
        assertEquals(PlaceStep.OFFER, c.step)
        allowed.value = false
        assertNull(c.step)
    }

    @Test
    fun theButtonIsThereOnlyWhenTheDeskSaysThatItIsOpen() = runTest {
        for ((state, step) in listOf("open" to PlaceStep.OFFER, "full" to PlaceStep.FULL, "closed" to null, "other" to null)) {
            desk.state = state
            val c = opened(source())
            assertEquals(step, c.step, state)
            advanceTimeBy(600_000)
            assertEquals(1, desk.asked.size, "$state is asked once")
            assertEquals(mapOf("closed" to DeskState.CLOSED, "other" to DeskState.UNKNOWN)[state], c.state.value.place.shut, "the page says why it offers nothing")
            desk.asked.clear()
        }
        desk.offline = true
        assertNull(opened(source()).step)
        assertEquals(emptyMap(), tries, "nobody tapped")
    }

    @Test
    fun aPersonWhoDidNotSayYesOpensTheSamePageAgain() = runTest {
        val source = source()
        val c = opened(source)
        c.page(yes = false)
        c.placeInFront(true)
        assertEquals(PlaceStep.REFUSED, c.step)
        assertEquals(1, desk.keyRequests)
        // Coming back once more asks nothing by itself.
        c.placeInFront(false)
        c.placeInFront(true)
        assertEquals(1, desk.keyRequests)
        c.page()
        assertEquals(links[0], links[1], "the same receipt")
        c.placeInFront(true)
        advanceTimeBy(1_000)
        assertEquals(PlaceStep.ON, c.step)
    }

    @Test
    fun withNoNetworkItTriesAgainByItselfAndThenByATap() = runTest {
        val c = opened(source())
        c.page()
        desk.offline = true
        c.placeInFront(true)
        assertEquals(PlaceStep.WAITING, c.step)
        advanceTimeBy(600_000)
        assertEquals(PlaceStep.NO_ANSWER, c.step)
        assertEquals(HostedPlaceController.PAUSES_S.size + 1, desk.keyRequests)
        advanceTimeBy(3_600_000)
        assertEquals(HostedPlaceController.PAUSES_S.size + 1, desk.keyRequests, "it ends")
        desk.offline = false
        c.goOnWithPlace()
        advanceTimeBy(1_000)
        assertEquals(PlaceStep.ON, c.step)
    }

    @Test
    fun aTapDoesNotWaitForThePause() = runTest {
        val c = opened(source())
        c.page()
        desk.offline = true
        c.placeInFront(true)
        advanceTimeBy(25_000)
        assertEquals(PlaceStep.WAITING, c.step)
        desk.offline = false
        c.goOnWithPlace()
        advanceTimeBy(1_000)
        assertEquals(PlaceStep.ON, c.step)
        val asked = desk.keyRequests
        advanceTimeBy(600_000)
        assertEquals(asked, desk.keyRequests, "the old pause asks no more")
    }

    /** The desk made the key and its answer never came. Its next word is that there is none. */
    @Test
    fun aLostAnswerEndsWithANewYesAndANewKey() = runTest {
        val source = source()
        val c = opened(source)
        c.page()
        desk.losesAnswer = true
        c.placeInFront(true)
        advanceTimeBy(10_000)
        assertEquals(PlaceStep.REFUSED, c.step)
        c.page()
        c.placeInFront(true)
        advanceTimeBy(1_000)
        assertEquals(PlaceStep.ON, c.step)
        assertEquals(listOf(desk.key(2)), source.secrets())
    }

    @Test
    fun theAppIsKilledWhileThePageIsOpen() = runTest {
        val source = source()
        opened(source).page()
        val c = opened(source)
        assertEquals(PlaceStep.PAGE, c.step)
        assertEquals(0, desk.keyRequests, "the person goes on by a tap")
        c.goOnWithPlace()
        advanceTimeBy(1_000)
        assertEquals(PlaceStep.ON, c.step)
        assertEquals(1, made, "one receipt")
    }

    @Test
    fun theAppIsKilledAfterTheKeyCame() = runTest {
        val source = source()
        val first = opened(source)
        first.page()
        source.gate = CompletableDeferred()
        first.placeInFront(true)
        assertEquals(PlaceStep.SENDING, first.step)
        source.gate = null
        val c = opened(source)
        assertEquals(PlaceStep.PAGE, c.step)
        c.goOnWithPlace()
        assertEquals(PlaceStep.REFUSED, c.step)
        c.page()
        c.placeInFront(true)
        advanceTimeBy(1_000)
        assertEquals(PlaceStep.ON, c.step)
        assertEquals(listOf(desk.key(2)), source.secrets())
    }

    /** The yes of a person holds for an hour, whatever the desk says about itself. */
    @Test
    fun somebodyWhoStartedGoesOnWhateverTheDeskSaysAboutItself() = runTest {
        opened(source()).page(yes = false)
        desk.asked.clear()
        for (state in listOf("closed", "full", "open", "other")) {
            desk.state = state
            assertEquals(PlaceStep.PAGE, opened(source()).step, state)
        }
        desk.offline = true
        assertEquals(PlaceStep.PAGE, opened(source()).step)
        assertEquals(emptyList(), desk.asked)
    }

    /** The desk gives the key once, so the app asks for it only when the board could take it. */
    @Test
    fun withoutPairedBluetoothNoKeyIsAskedFor() = runTest {
        val cases = mapOf<PlaceStep, (UploadSource) -> Unit>(
            PlaceStep.NEEDS_BLUETOOTH to { it.snapshot.value = it.snapshot.value.copy(transport = TransportKind.LAN) },
            PlaceStep.NEEDS_PAIRING to { s -> s.snapshot.value = s.snapshot.value.let { it.copy(config = it.config?.copy(config = it.config!!.config.copy(ble = it.config!!.config.ble?.copy(pair = "none")))) } },
        )
        for ((step, change) in cases) {
            val source = source()
            val good = source.snapshot.value
            val c = opened(source)
            c.page()
            change(source)
            val asked = desk.keyRequests
            c.placeInFront(true)
            advanceTimeBy(11_000)
            assertEquals(step, c.step)
            assertEquals(asked, desk.keyRequests, "$step")
            source.snapshot.value = good
            c.goOnWithPlace()
            advanceTimeBy(1_000)
            assertEquals(PlaceStep.ON, c.step, "$step")
        }
    }

    @Test
    fun aLinkThatComesBackSoonIsWaitedFor() = runTest {
        val source = source()
        val ready = source.snapshot.value
        val c = opened(source)
        c.page()
        source.snapshot.value = ready.copy(connection = ConnectionState.Disconnected)
        c.placeInFront(true)
        advanceTimeBy(5_000)
        assertEquals(0, desk.keyRequests)
        source.snapshot.value = ready
        advanceTimeBy(1_000)
        assertEquals(PlaceStep.ON, c.step)
    }

    @Test
    fun bluetoothLostBeforeTheBoardHasTheKeyGoesOnWithTheSameKey() = runTest {
        val source = source()
        val ready = source.snapshot.value
        val c = opened(source)
        c.page()
        source.gate = CompletableDeferred()
        c.placeInFront(true)
        assertEquals(PlaceStep.SENDING, c.step)
        source.snapshot.value = ready.copy(connection = ConnectionState.Disconnected)
        assertEquals(PlaceStep.NEEDS_BLUETOOTH, c.step)
        assertPrivate(c)
        source.gate = null
        source.snapshot.value = ready
        advanceTimeBy(1_000)
        assertEquals(PlaceStep.NEEDS_BLUETOOTH, c.step, "the person goes on")
        c.goOnWithPlace()
        advanceTimeBy(1_000)
        assertEquals(PlaceStep.ON, c.step)
        assertEquals(listOf(desk.key(1)), source.secrets())
        assertEquals(1, desk.keyRequests)
    }

    /** An iPhone has no ID of the sensor from the moment its link is gone. */
    private fun UploadSource.loseLink() {
        snapshot.value = snapshot.value.copy(connection = ConnectionState.Disconnected, info = null)
    }

    @Test
    fun aLinkLostWhileTheBrowserIsOpenKeepsTheWayOpen() = runTest {
        val source = source()
        val ready = source.snapshot.value
        val c = opened(source)
        c.page()
        source.loseLink()
        advanceTimeBy(60_000)
        assertEquals(HostedPlaceState(PlaceStep.PAGE, "0c13", visitAt = NOW_S), c.place.copy(open = false))
        c.placeInFront(true)
        advanceTimeBy(5_000)
        source.snapshot.value = ready
        advanceTimeBy(1_000)
        assertEquals(PlaceStep.ON, c.step, "it goes on with no tap")
    }

    @Test
    fun aKeyThatWaitsForBluetoothOutlivesEachLostLink() = runTest {
        val source = source()
        val ready = source.snapshot.value
        val c = opened(source)
        c.page()
        source.gate = CompletableDeferred()
        c.placeInFront(true)
        repeat(3) {
            source.loseLink()
            advanceTimeBy(1_000)
            assertEquals(PlaceStep.NEEDS_BLUETOOTH, c.step)
            source.gate = null
            source.snapshot.value = ready
            advanceTimeBy(1_000)
            assertEquals(PlaceStep.NEEDS_BLUETOOTH, c.step)
        }
        c.goOnWithPlace()
        advanceTimeBy(1_000)
        assertEquals(PlaceStep.ON, c.step)
        assertEquals(listOf(desk.key(1)), source.secrets(), "the person said yes once")
    }

    /** The ID can go before the rest of the app hears that the link is gone. */
    @Test
    fun anIdThatIsGoneIsALostLinkAndNotAnotherSensor() = runTest {
        val moments = mapOf<String, (UploadSource, () -> Unit) -> Unit>(
            "before the first request" to { s, lose -> s.beforeTargetRead = { if (desk.keys > 0) lose() } },
            "after the first request" to { s, lose -> s.afterWrite = { lose() } },
        )
        for ((name, at) in moments) {
            val source = source()
            val ready = source.snapshot.value
            val c = opened(source)
            c.page()
            var lost = false
            at(source) {
                if (!lost) source.snapshot.value = ready.copy(info = null)
                lost = true
            }
            c.placeInFront(true)
            advanceTimeBy(60_000)
            assertEquals(PlaceStep.NEEDS_BLUETOOTH, c.step, name)
            assertEquals(emptyList(), source.secrets(), name)
            source.snapshot.value = ready
            advanceTimeBy(1_000)
            c.goOnWithPlace()
            advanceTimeBy(1_000)
            assertEquals(PlaceStep.ON, c.step, name)
            assertEquals(listOf(desk.key(desk.keys)), source.secrets(), name)
            assertEquals(1, desk.keyRequests, name)
            desk.aDayLater()
            desk.keys = 0
            desk.asked.clear()
            vault.texts.clear()
        }
    }

    @Test
    fun aKeyNeverGoesToAnotherSensor() = runTest {
        val source = source()
        val c = opened(source)
        c.page()
        source.gate = CompletableDeferred()
        c.placeInFront(true)
        source.snapshot.value = source.snapshot.value.copy(connection = ConnectionState.Disconnected)
        source.gate = null
        source.snapshot.value = source().snapshot.value.let { it.copy(address = "BB", info = it.info?.copy(thing = OTHER)) }
        advanceTimeBy(1_000)
        assertEquals(HostedPlaceState(PlaceStep.OFFER, "0c14"), c.state.value.place.copy(open = false))
        c.goOnWithPlace()
        advanceTimeBy(1_000)
        assertEquals(emptyList(), source.secrets())
        assertEquals(1, desk.keyRequests)
    }

    /** The link stays ready, so nothing but the ID tells that it is another sensor. */
    @Test
    fun anIdThatChangesOnAReadyLinkStopsTheKey() = runTest {
        val moments = mapOf<String, (UploadSource, () -> Unit) -> Unit>(
            "before the first request" to { s, change -> s.beforeTargetRead = { if (desk.keys > 0) change() } },
            "after the first request" to { s, change -> s.afterWrite = { change() } },
        )
        for ((name, at) in moments) {
            val source = source()
            val c = opened(source)
            c.page()
            at(source) { source.snapshot.value = source.snapshot.value.let { it.copy(info = it.info?.copy(thing = OTHER)) } }
            c.placeInFront(true)
            advanceTimeBy(60_000)
            assertEquals(emptyList(), source.secrets(), name)
            assertTrue(source.sent.none { it[ConfigFields.UP_ON] == "1" }, name)
            assertEquals(HostedPlaceState(PlaceStep.OFFER, "0c14"), c.state.value.place.copy(open = false), name)
            desk.aDayLater()
            desk.keys = 0
            vault.texts.clear()
        }
    }

    @Test
    fun anIdThatChangesOnAReadyLinkIsReadAnew() = runTest {
        val source = source()
        val c = opened(source)
        assertEquals(false, c.state.value.upload.stored?.hasTarget)
        source.commitFromAnotherLink("mine")
        source.snapshot.value = source.snapshot.value.let { it.copy(info = it.info?.copy(thing = OTHER)) }
        advanceTimeBy(1_000)
        assertEquals(source.target, c.state.value.upload.stored)
        assertNull(c.step, "the other sensor has a store of its own")
    }

    @Test
    fun aBoardThatRefusesTheSettingsEndsTheKey() = runTest {
        val source = source()
        val c = opened(source)
        c.page()
        source.failOn = ConfigFields.UP_S3_SECRET to DeviceErrorException.of(Frame.Error(Opcode.SET_CONFIG, ProtocolError.INVALID_CONFIG.code, "up.prefix"))
        c.placeInFront(true)
        advanceTimeBy(60_000)
        assertEquals(PlaceStep.NOT_TAKEN, c.step)
        assertFalse(source.target?.on == true)
        c.goOnWithPlace()
        assertEquals(PlaceStep.REFUSED, c.step, "the key is gone from the phone")
        c.page()
        c.placeInFront(true)
        advanceTimeBy(1_000)
        assertEquals(PlaceStep.ON, c.step)
    }

    /** The commit arrived and its answer did not. The target read back says it all. */
    @Test
    fun aLostAnswerOfTheBoardIsReadBack() = runTest {
        val source = source()
        val c = opened(source)
        c.page()
        source.silentOn = ConfigFields.UP_COMMIT
        c.placeInFront(true)
        advanceTimeBy(60_000)
        assertEquals(PlaceStep.ON, c.step)
        assertEquals(1, source.secrets().size)
    }

    @Test
    fun anotherTargetOnTheBoardGetsNoUpload() = runTest {
        val source = source()
        val c = opened(source)
        c.page()
        source.afterWrite = { if (ConfigFields.UP_COMMIT in it) source.commitFromAnotherLink("other") }
        c.placeInFront(true)
        advanceTimeBy(60_000)
        assertNotEquals(PlaceStep.ON, c.step)
        assertEquals(false, source.target?.on)
        assertTrue(source.sent.none { it[ConfigFields.UP_ON] == "1" })
    }

    /** The target changes after the board had the key and before upload goes on, so the normal question comes. */
    @Test
    fun aTargetThatIsNotTheOneJustSetAsksTheNormalQuestion() = runTest {
        val source = source()
        val c = opened(source)
        c.page()
        // The read after the commit sees this phone's target, and the next one another.
        var reads = 0
        source.afterWrite = { if (ConfigFields.UP_COMMIT in it) reads = 1 }
        source.beforeTargetRead = { if (reads > 0 && reads++ == 2) source.target = source.target?.copy(prefix = "other") }
        c.placeInFront(true)
        advanceTimeBy(60_000)
        assertIs<DeviceConfigDialog.UploadConsent>(c.dialog.value)
        assertNull(c.step)
        assertEquals(false, source.target?.on)
    }

    @Test
    fun aSensorThatMovesByNowGetsNothing() = runTest {
        val source = source()
        val c = opened(source)
        c.page()
        source.mobility = ThingMobility.MOVING
        c.placeInFront(true)
        advanceTimeBy(60_000)
        assertEquals(PlaceStep.NOT_FOR_THIS, c.step)
        assertEquals(emptyList(), source.sent)
    }

    @Test
    fun aTestOnTheBoardGoesFirst() = runTest {
        val source = source()
        val c = opened(source)
        c.page()
        val free = source.status
        source.status = free.copy(test = UploadTest(state = UploadTestState.RUNNING))
        c.placeInFront(true)
        advanceTimeBy(60_000)
        assertEquals(PlaceStep.TEST_WAITS, c.step)
        assertEquals(emptyList(), source.sent)
        source.status = free
        c.goOnWithPlace()
        advanceTimeBy(1_000)
        assertEquals(PlaceStep.ON, c.step)
        assertEquals(1, desk.keyRequests)
    }

    @Test
    fun aPhoneThatCannotKeepTheReceiptOpensNoPage() = runTest {
        val c = opened(source())
        vault.fails = true
        c.openPlacePage(PlaceLanguage.ENGLISH) { links.add(it) }
        assertEquals(PlaceStep.NO_STORE, c.step)
        assertEquals(emptyList(), links)
        vault.fails = false
        c.openPlacePage(PlaceLanguage.ENGLISH) { throw IllegalStateException("no app for $it") }
        assertEquals(PlaceStep.NO_BROWSER, c.step)
        c.openPlacePage(PlaceLanguage.ENGLISH) { false }
        assertEquals(PlaceStep.NO_BROWSER, c.step)
        c.page()
        assertEquals(PlaceStep.PAGE, c.step)
    }

    @Test
    fun theOtherAnswersOfTheDeskHaveAStepOfTheirOwn() = runTest {
        val c = opened(source())
        c.page()
        desk.overrides = HttpJsonAnswer(429, """{"error":"slow"}""")
        c.placeInFront(true)
        assertEquals(PlaceStep.SLOW, c.step)
        advanceTimeBy(59_000)
        assertEquals(1, desk.keyRequests, "a minute")
        desk.overrides = HttpJsonAnswer(400, """{"error":"input"}""")
        advanceTimeBy(2_000)
        assertEquals(PlaceStep.FAULT, c.step)
    }

    @Test
    fun aDeskThatStaysSlowEndsWithATap() = runTest {
        val c = opened(source())
        c.page()
        desk.overrides = HttpJsonAnswer(429, """{"error":"slow"}""")
        c.placeInFront(true)
        advanceTimeBy(3_600_000)
        assertEquals(HostedPlaceController.PAUSES_S.size + 1, desk.keyRequests)
        assertEquals(PlaceStep.NO_ANSWER, c.step)
        desk.overrides = null
        c.goOnWithPlace()
        advanceTimeBy(1_000)
        assertEquals(PlaceStep.ON, c.step)
    }

    /** `last_ok` from before, or a file that went to another place, is not the first file. */
    @Test
    fun theTryIsDoneWithTheFirstFileAfterTheKeyOnly() = runTest {
        for ((name, file) in mapOf<String, (UploadSource) -> Unit>(
            "a file" to { s -> s.status = s.status.copy(lastOk = NOW_S + 1) },
            "a test" to { s -> s.status = s.status.copy(test = UploadTest(UploadTestState.DONE, UploadTestResult.OK, at = NOW_S + 1)) },
        )) {
            val source = source()
            source.status = source.status.copy(lastOk = NOW_S, test = UploadTest(UploadTestState.DONE, UploadTestResult.OK, at = NOW_S))
            val c = opened(source)
            c.page()
            c.placeInFront(true)
            advanceTimeBy(1_000)
            assertEquals(PlaceStep.ON, c.step, name)
            c.retryUploadRead()
            advanceTimeBy(1_000)
            assertFalse(tries.values.single().endsWith(" done"), "$name was there before")
            val here = source.target
            file(source)
            source.commitFromAnotherLink("mine")
            c.retryUploadRead()
            advanceTimeBy(1_000)
            assertFalse(tries.values.single().endsWith(" done"), "$name went elsewhere")
            source.target = here
            // The app was closed in between.
            opened(source)
            advanceTimeBy(1_000)
            assertTrue(tries.values.single().endsWith(" done"), name)
            desk.aDayLater()
            vault.texts.clear()
        }
    }

    /** Opens the page at [now], comes back and ends with the key on the board. */
    private fun TestScope.gets(c: DeviceConfigController) {
        c.page()
        c.placeInFront(true)
        advanceTimeBy(1_000)
        assertEquals(PlaceStep.ON, c.step)
    }

    private val DeviceConfigController.place get() = state.value.place

    @Test
    fun aKeyThatEndedAfterTheFirstFileOffersNothing() = runTest {
        val source = source()
        gets(opened(source))
        source.keyEnds()
        source.status = source.status.copy(lastOk = NOW_S)
        opened(source)
        advanceTimeBy(1_000)
        desk.asked.clear()
        now += 3 * 86_400
        val c = opened(source)
        assertEquals(PlaceStep.ENDED, c.step)
        c.openPlacePage(PlaceLanguage.ENGLISH) { links.add("again") }
        assertFalse("again" in links)
        assertEquals(emptyList(), desk.asked)
        vault.texts.clear()
        assertEquals(PlaceStep.ENDED, opened(source).step, "a phone that did not set it up makes no receipt")
        assertEquals(emptyMap(), tries)
    }

    @Test
    fun aKeyThatEndedBeforeTheFirstFileBringsThePageADayAfterTheVisit() = runTest {
        val source = source()
        gets(opened(source))
        source.keyEnds()
        desk.asked.clear()
        for (after in listOf(60L, 3_600L, 86_399L)) {
            now = NOW_S + after
            val c = opened(source)
            assertEquals(PlaceStep.LATER, c.step, "$after")
            assertEquals(NOW_S + 86_400, c.place.laterAt)
            c.openPlacePage(PlaceLanguage.ENGLISH) { links.add("early") }
            assertFalse("early" in links)
        }
        assertEquals(emptyList(), desk.asked)
        now = NOW_S + 86_400
        val c = opened(source)
        assertEquals(PlaceStep.KEY_ENDED, c.step)
        assertEquals(listOf("/v1/state"), desk.asked)
        gets(c)
        assertEquals(1, links.toSet().size, "the same receipt")
        assertEquals(listOf(desk.key(1), desk.key(2)), source.secrets())
        assertPrivate(c)
        c.showUpload(false)
        c.showUpload(true)
        assertNull(c.step, "the old error is not the one of the new key")
    }

    /** It goes on for as long as it is needed, and from the third visit on the card names somebody. The first file ends that. */
    @Test
    fun fromTheThirdVisitOnTheCardNamesSomebody() = runTest {
        val source = source()
        for (visit in 1..4) {
            val c = opened(source)
            assertEquals(visit > 3, c.place.often, "before visit $visit")
            gets(c)
            source.keyEnds()
            assertEquals(visit >= 3, opened(source).place.often, "after visit $visit")
            now += 86_400
        }
        gets(opened(source))
        source.status = source.status.copy(lastOk = NOW_S)
        opened(source)
        advanceTimeBy(1_000)
        assertTrue(tries.values.single().endsWith(" done"))
        assertFalse(opened(source).place.often)
        assertEquals(1, made)
    }

    @Test
    fun withNoKeyTheSamePageOpensForOneHourAndThenTheNextDay() = runTest {
        val source = source()
        val c = opened(source)
        c.page(yes = false)
        c.placeInFront(true)
        assertEquals(PlaceStep.REFUSED, c.step)
        now = NOW_S + 3_599
        c.page(yes = false)
        c.placeInFront(true)
        assertEquals(2, links.size)
        assertEquals(PlaceStep.REFUSED, c.place.stepAt(now))
        assertEquals(NOW_S, c.place.visitAt, "the same visit")
        now = NOW_S + 3_600
        assertEquals(PlaceStep.LATER, c.place.stepAt(now), "the open card says it too")
        c.openPlacePage(PlaceLanguage.ENGLISH) { links.add(it) }
        assertEquals(PlaceStep.LATER, c.step)
        assertEquals(2, links.size)
        assertEquals(PlaceStep.LATER, opened(source).step, "also after a restart")

        // A yes late in the hour still counts, so the app may ask at any moment.
        desk.sayYes(links.last())
        val again = opened(source)
        again.goOnWithPlace()
        advanceTimeBy(1_000)
        assertEquals(PlaceStep.ON, again.step)
    }

    @Test
    fun aVisitThatIsDueWaitsForTheDesk() = runTest {
        val source = source()
        opened(source).page(yes = false)
        now = NOW_S + 86_400
        for ((state, step) in listOf("full" to PlaceStep.FULL, "closed" to PlaceStep.PAGE_CLOSED, "other" to PlaceStep.PAGE_CLOSED, "open" to PlaceStep.OFFER)) {
            desk.state = state
            assertEquals(step, opened(source).step, state)
        }
        // Somebody set the clock of the phone back.
        now = NOW_S - 60
        assertEquals(PlaceStep.OFFER, opened(source).step)
        // The card stays open until the page is due.
        opened(source).page(yes = false)
        now += 3_600
        val c = opened(source)
        assertEquals(PlaceStep.LATER, c.step)
        now += 82_800
        advanceTimeBy(82_801_000)
        assertEquals(PlaceStep.OFFER, c.step)
    }

    /** As on a tablet with the browser beside the app, where the card never leaves the screen. */
    @Test
    fun aVisitThatBeganWithTheCardOpenIsDueThereADayLater() = runTest {
        val c = opened(source())
        advanceTimeBy(7_200_000)
        c.page(yes = false)
        c.placeInFront(true)
        assertEquals(PlaceStep.REFUSED, c.step)
        desk.asked.clear()
        now = NOW_S + 86_399
        advanceTimeBy(120_000)
        assertEquals(PlaceStep.LATER, c.step)
        assertEquals(emptyList(), desk.asked)
        now = NOW_S + 86_400
        advanceTimeBy(61_000)
        assertEquals(PlaceStep.OFFER, c.step)
        advanceTimeBy(600_000_000)
        assertEquals(listOf("/v1/state"), desk.asked, "it asks once")
        c.page()
        assertEquals(now, c.place.visitAt)
        now += 86_400
        advanceTimeBy(61_000)
        assertEquals(PlaceStep.OFFER, c.step, "and for the next visit too")
    }

    /** Bluetooth links get lost often. The desk has said already what the card shows, until the card closes or the other store is chosen. */
    @Test
    fun aLostLinkDoesNotAskTheDeskAgain() = runTest {
        for ((state, step) in listOf("open" to PlaceStep.OFFER, "full" to PlaceStep.FULL, "closed" to null)) {
            desk.state = state
            desk.asked.clear()
            val source = source()
            val c = opened(source)
            assertEquals(step, c.step, state)
            val ready = source.snapshot.value
            repeat(3) {
                source.snapshot.value = ready.copy(connection = ConnectionState.Disconnected)
                advanceTimeBy(5_000)
                source.snapshot.value = ready
                advanceTimeBy(20_000)
                assertEquals(step, c.step, state)
            }
            assertEquals(listOf("/v1/state"), desk.asked, state)
            c.showUpload(false)
            c.showUpload(true)
            advanceTimeBy(5_000)
            assertEquals(2, desk.asked.size, "a card that opens anew asks")
        }
        desk.state = "open"
        desk.asked.clear()
        val c = app(source(), level = DetailLevel.DEVELOPER).also { it.showUpload(true) }
        advanceTimeBy(5_000)
        c.chooseStore(HostedPlace.DEVELOPMENT)
        advanceTimeBy(5_000)
        assertEquals(1, testsDesk.asked.size)
        c.chooseStore(HostedPlace.PRODUCTION)
        advanceTimeBy(5_000)
        assertEquals(2, desk.asked.size, "another store is asked anew")
    }

    /** A question that runs on after the card closed can hear that the desk is full. A card that opens hours later asks anew. */
    @Test
    fun anAnswerThatCameAfterTheCardClosedIsNotKept() = runTest {
        val source = source()
        opened(source).page(yes = false)
        now = NOW_S + 86_399
        val c = opened(source)
        val goes = CompletableDeferred<Unit>()
        desk.onKey = { goes.await() }
        c.goOnWithPlace()
        c.showUpload(false)
        now = NOW_S + 86_400
        desk.state = "full"
        desk.asked.clear()
        goes.complete(Unit)
        advanceTimeBy(5_000)
        assertEquals(PlaceStep.FULL, c.step)
        desk.state = "open"
        now += 7_200
        advanceTimeBy(7_200_000)
        c.showUpload(true)
        advanceTimeBy(5_000)
        assertEquals(PlaceStep.OFFER, c.step)
        assertEquals(listOf("/v1/state", "/v1/state"), desk.asked)
    }

    /** The desk said that it is open when the card opened. That is a day old when the next visit comes due with no link. */
    @Test
    fun aVisitThatCameDueWithNoLinkAsksTheDeskOnce() = runTest {
        val source = source()
        val c = opened(source)
        c.page(yes = false)
        c.placeInFront(true)
        advanceTimeBy(1_000)
        assertEquals(PlaceStep.REFUSED, c.step)
        val ready = source.snapshot.value
        now = NOW_S + 7_200
        advanceTimeBy(61_000)
        source.snapshot.value = ready.copy(connection = ConnectionState.Disconnected)
        advanceTimeBy(5_000)
        now = NOW_S + 86_500
        desk.state = "full"
        desk.asked.clear()
        repeat(3) {
            source.snapshot.value = ready
            advanceTimeBy(70_000)
            assertEquals(PlaceStep.FULL, c.step)
            source.snapshot.value = ready.copy(connection = ConnectionState.Disconnected)
            advanceTimeBy(5_000)
        }
        assertEquals(listOf("/v1/state"), desk.asked)
    }

    /** The time of the next page can pass while the app asks. The card names no time that is over, and opening it again offers the page. */
    @Test
    fun noAnswerAfterTheNextVisitIsDueNamesNoTime() = runTest {
        val source = source()
        opened(source).page(yes = false)
        now = NOW_S + 86_399
        val c = opened(source)
        assertEquals(PlaceStep.LATER, c.step)
        desk.offline = true
        c.goOnWithPlace()
        now = NOW_S + 86_400
        // The first look after that waits for the question and finds no desk.
        c.showUpload(false)
        advanceTimeBy(600_000)
        assertEquals(PlaceStep.NO_ANSWER, c.place.stepAt(now))
        desk.offline = false
        c.showUpload(true)
        advanceTimeBy(5_000)
        assertEquals(PlaceStep.OFFER, c.step)
    }

    /** With no card on the screen nobody waits for the page, and the desk is not asked. */
    @Test
    fun aVisitThatIsDueWithTheCardClosedAsksNothing() = runTest {
        val c = opened(source())
        c.page(yes = false)
        c.showUpload(false)
        desk.asked.clear()
        now = NOW_S + 86_400
        advanceTimeBy(600_000)
        assertEquals(emptyList(), desk.asked)
    }

    @Test
    fun aPageThatCouldNotOpenIsNoVisit() = runTest {
        val source = source()
        val c = opened(source)
        c.openPlacePage(PlaceLanguage.ENGLISH) { false }
        assertEquals(PlaceStep.NO_BROWSER, c.step)
        assertNull(c.place.visitAt)
        now += 60
        c.page(yes = false)
        assertEquals(now, c.place.visitAt)
    }

    /** The receipt is the only thing that shows that this phone got the place, so it never changes for this sensor. */
    @Test
    fun theReceiptStaysAfterTheFirstFileAndAForgottenStorage() = runTest {
        val source = source()
        val c = opened(source)
        c.page()
        c.placeInFront(true)
        advanceTimeBy(1_000)
        source.status = source.status.copy(lastOk = NOW_S)
        c.retryUploadRead()
        advanceTimeBy(1_000)
        val receipt = tries.values.single().split(' ')[1]
        c.requestForgetUpload()
        c.confirm()
        advanceTimeBy(1_000)
        source.target = source.target?.copy(publicEndpoint = "")
        val again = opened(source)
        advanceTimeBy(1_000)
        assertEquals(PlaceStep.NEEDS_NEW_KEY, again.step, "the desk has no second key for it")
        assertEquals(receipt, tries.values.single().split(' ')[1])
    }

    @Test
    fun theSentenceGoesWithTheCardAndAPlaceInUseShowsNothing() = runTest {
        val source = source()
        val c = opened(source)
        c.page()
        c.placeInFront(true)
        advanceTimeBy(1_000)
        assertEquals(PlaceStep.ON, c.step)
        c.showUpload(false)
        assertNull(c.step)
        desk.asked.clear()
        c.showUpload(true)
        advanceTimeBy(60_000)
        assertNull(c.step)
        assertEquals(emptyList(), desk.asked)
    }

    /** The button takes the same choice as the form, and only the desk of the chosen store hears of the sensor. */
    @Test
    fun theWholeWayToTheStoreForTests() = runTest {
        val source = source()
        val c = opened(source)
        desk.asked.clear()
        c.chooseStore(HostedPlace.DEVELOPMENT)
        assertEquals(PlaceStep.OFFER, c.step)
        c.openPlacePage(PlaceLanguage.ENGLISH) { links.add(it) }
        c.placeInFront(false)
        assertTrue(links.single().startsWith("https://place-dev.opensensor.space/#proof="))
        testsDesk.sayYes(links.single())
        c.placeInFront(true)
        advanceTimeBy(1_000)
        assertEquals(PlaceStep.ON, c.step)
        assertTrue(checkNotNull(source.target).holds(HostedPlace.DEVELOPMENT.draft(THING)))
        assertEquals(emptyList(), desk.asked)
        assertNull(c.state.value.stores.used, "before the first file a person can still change")
        assertPrivate(c)
        source.status = source.status.copy(state = UploadState.IDLE, lastOk = NOW_S)
        c.retryUploadRead()
        advanceTimeBy(1_000)
        assertTrue(tries.values.single().endsWith(" done"))
        assertEquals(HostedPlace.DEVELOPMENT, c.state.value.stores.used)
        assertEquals(2, vault.texts.size, "the store and the receipt stay")
        c.chooseStore(HostedPlace.PRODUCTION)
        assertEquals(HostedPlace.DEVELOPMENT, c.state.value.store)
    }

    /** The sensor sent files to a store of its owner, who forgot it then. The board still counts them. */
    @Test
    fun aFileFromBeforeTheButtonDoesNotCountOnANewScreen() = runTest {
        val source = source()
        source.status = source.status.copy(lastOk = NOW_S - 10)
        val c = opened(source)
        c.openPlacePage(PlaceLanguage.ENGLISH) { links.add(it) }
        c.placeInFront(false)
        desk.sayYes(links.single())
        c.placeInFront(true)
        advanceTimeBy(1_000)
        assertEquals(PlaceStep.ON, c.step)
        assertNull(c.state.value.stores.used)
        assertNull(opened(source).state.value.stores.used)
    }

    /** The desk for tests may be closed or give no answer. That has words, and the public network has none as before. */
    @Test
    fun aStoreForTestsThatIsNotThereSaysSo() = runTest {
        for (state in listOf("closed", "other")) {
            testsDesk.state = state
            desk.state = "closed"
            val c = opened(source())
            assertNull(c.step)
            assertTrue(c.state.value.place.open, "the choice shows all the same")
            c.chooseStore(HostedPlace.DEVELOPMENT)
            assertEquals(PlaceStep.TESTS_CLOSED, c.step)
            c.chooseStore(HostedPlace.PRODUCTION)
            assertNull(c.step)
            desk.state = "open"
            c.chooseStore(HostedPlace.DEVELOPMENT)
            c.chooseStore(HostedPlace.PRODUCTION)
            assertEquals(PlaceStep.OFFER, c.step)
        }
        testsDesk.offline = true
        val c = opened(source())
        c.chooseStore(HostedPlace.DEVELOPMENT)
        assertEquals(PlaceStep.TESTS_CLOSED, c.step)
        assertEquals(emptyMap(), vault.texts)
    }

    @Test
    fun aTryAtTheStoreForTestsGoesOnThereAfterTheAppWasKilled() = runTest {
        val source = source()
        val first = opened(source)
        first.chooseStore(HostedPlace.DEVELOPMENT)
        first.openPlacePage(PlaceLanguage.ENGLISH) { links.add(it) }
        testsDesk.sayYes(links.single())
        val c = opened(source)
        assertEquals(PlaceStep.PAGE, c.step)
        assertEquals(HostedPlace.DEVELOPMENT, c.state.value.store)
        c.goOnWithPlace()
        advanceTimeBy(1_000)
        assertEquals(PlaceStep.ON, c.step)
        assertEquals(HostedPlace.DEVELOPMENT, HostedPlace.of(source.target))
        assertEquals(0, desk.keyRequests)
    }

    /** A key may exist at the store that was asked, so the choice waits until that is known. */
    @Test
    fun theStoreStaysWhileAKeyMayBeOnItsWay() = runTest {
        val source = source()
        val c = opened(source)
        c.page()
        desk.offline = true
        c.placeInFront(true)
        for (step in listOf(PlaceStep.WAITING, PlaceStep.NO_ANSWER)) {
            assertEquals(step, c.step)
            c.chooseStore(HostedPlace.DEVELOPMENT)
            assertEquals(HostedPlace.PRODUCTION, c.state.value.store, "$step")
            advanceTimeBy(600_000)
        }
        assertEquals(emptyList(), testsDesk.asked)
        desk.offline = false
        c.goOnWithPlace()
        advanceTimeBy(1_000)
        assertEquals(HostedPlace.PRODUCTION, HostedPlace.of(source.target))
    }

    @Test
    fun aPageWithNoYesLeavesTheChoiceOpen() = runTest {
        val c = opened(source())
        c.page(yes = false)
        c.placeInFront(true)
        assertEquals(PlaceStep.REFUSED, c.step)
        c.chooseStore(HostedPlace.DEVELOPMENT)
        assertEquals(PlaceStep.OFFER, c.step)
        assertEquals(0, testsDesk.keyRequests)
    }

    /** A key makes a place, so the app asks for none once the board holds the other store. */
    @Test
    fun anotherPhoneThatSetUpTheOtherStoreEndsTheWay() = runTest {
        val source = source()
        val c = opened(source)
        c.page()
        val draft = HostedPlace.DEVELOPMENT.draft(THING)
        source.target = UploadTarget(
            on = false, complete = true, gen = 5, kind = draft.kind, endpoint = draft.endpoint, publicEndpoint = draft.publicEndpoint, prefix = draft.prefix,
            s3 = S3Target(draft.flavor, region = draft.region, bucket = draft.bucket, style = draft.style, keyIdSet = true, secretSet = true),
            hostName = draft.hostName, hostUrl = draft.hostUrl, sourceUrl = draft.sourceUrl,
        )
        val stored = source.target
        c.retryUploadRead()
        advanceTimeBy(1_000)
        c.goOnWithPlace()
        advanceTimeBy(1_000)
        assertEquals(0, desk.keyRequests + testsDesk.keyRequests)
        assertEquals(stored, source.target)
        assertEquals(emptyList(), source.sent)
    }

    /** The same when the board changed after the last read. */
    @Test
    fun theOtherStoreOnTheBoardIsNeverOverwritten() = runTest {
        val source = source()
        val c = opened(source)
        c.page()
        source.target = UploadTarget(on = false, complete = true, gen = 5, kind = UploadKind.S3, endpoint = "https://${HostedPlace.DEVELOPMENT.gateway}", publicEndpoint = "", s3 = S3Target(S3Flavor.GENERIC, bucket = "walkthru-earth"))
        val stored = source.target
        c.placeInFront(true)
        advanceTimeBy(60_000)
        assertEquals(PlaceStep.NOT_FOR_THIS, c.step)
        assertEquals(stored, source.target)
        assertEquals(emptyList(), source.sent)
    }
}

/** The key of the board has ended. The board forgets that with the next commit. */
internal fun UploadSource.keyEnds() {
    status = status.copy(state = UploadState.STOPPED, err = UploadError.AUTH, code = "InvalidAccessKeyId")
    afterWrite = { if (ConfigFields.UP_COMMIT in it) status = status.copy(state = UploadState.OFF, err = null, code = null) }
}
