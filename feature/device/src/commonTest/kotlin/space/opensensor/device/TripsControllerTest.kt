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
import kotlinx.datetime.format
import kotlinx.datetime.format.DateTimeComponents
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.history.Metrics
import space.opensensor.data.protocol.ConfigFields
import space.opensensor.data.protocol.ParquetVerify
import space.opensensor.data.protocol.ThingMobility
import space.opensensor.data.protocol.UploadError
import space.opensensor.data.protocol.UploadState
import space.opensensor.data.protocol.UploadStatus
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
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

private const val THING = "3f2b9c1e-6a7d-4e58-9b1c-2d4f6a8e0c13"
private const val START_S = 1_900_000_000L
private const val FROM_S = 1_900_000_800L
private val TESTS = HostedPlace.DEVELOPMENT

/** The desk of development with the rules of "A sensor that moves" in docs/desk.md. */
private class TripsDesk(private val now: () -> Long) : HttpJsonEngine {
    var moving: String? = "open"
    val yes = mutableSetOf<String>()

    /** The last yes was on the page for a fixed sensor. Its key ends the one to trips, and then the desk has no time. */
    private val fixed = mutableSetOf<String>()
    private val ended = mutableSetOf<String>()
    var noAnswerForTime = false

    /** What the answer with a key says under `for`. Null leaves the field out, as a desk from before does. */
    var says: (String) -> String? = { it }
    val asked = mutableListOf<String>()

    /** A key was made and no file was sent yet, or one was and only a maintainer has the next key. */
    var noKey = false

    /** A maintainer holds the sensor, or gave it a new key. */
    var noTime = false
    var offline = false
    var clockOff = 0L

    override suspend fun send(url: String, json: String?): HttpJsonAnswer {
        asked += url.substringAfter("https://place-dev.opensensor.space", "another host")
        if (offline) throw HttpTransportException("offline")
        if (json == null) return HttpJsonAnswer(200, """{"state":"open"${moving?.let { ""","moving":"$it"""" }.orEmpty()}}""")
        val body = Json.parseToJsonElement(json).jsonObject.mapValues { it.value.jsonPrimitive.content }
        val proof = ParquetVerify.sha256Hex("${body["thing"]}.${body["receipt"]}".encodeToByteArray())
        if (proof !in yes) return HttpJsonAnswer(403, """{"error":"refused"}""")
        if (if (url.endsWith("/v1/key")) noKey else noTime) return HttpJsonAnswer(403, """{"error":"refused"}""")
        if (url.endsWith("/v1/key")) {
            if (proof in fixed) ended += proof
            val word = says(if (proof in fixed) "fixed" else "trips")
            return HttpJsonAnswer(200, """{"secret":"key-of-the-desk"${word?.let { ""","for":"$it"""" }.orEmpty()}}""")
        }
        if (noAnswerForTime) return HttpJsonAnswer(503, """{"error":"again"}""")
        if (proof in ended) return HttpJsonAnswer(403, """{"error":"refused"}""")
        return HttpJsonAnswer(200, """{"from":"${Instant.fromEpochSeconds(FROM_S)}"}""", Instant.fromEpochSeconds(now() + clockOff).format(DateTimeComponents.Formats.RFC_1123))
    }

    fun count(path: String) = asked.count { it == path }

    /** A yes on the page of [link]. The last page counts. */
    fun saysYes(link: String) {
        val proof = link.substringAfter("#proof=").substringBefore('&')
        yes += proof
        if ("/moving/" in link) {
            fixed -= proof
            ended -= proof
        } else {
            fixed += proof
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class TripsControllerTest {
    init {
        Metrics.install(emptyList())
    }

    private var now = START_S
    private val desk = TripsDesk { now }
    private val vault = MemoryVault()
    private val links = mutableListOf<String>()
    private var made = 0
    private var scope: CoroutineScope? = null
    private val allowed = MutableStateFlow(true)

    private fun source(fw: String = "idf-cores3-parquet-v6.51") = UploadSource().apply {
        snapshot.value = snapshot.value.copy(info = snapshot.value.info?.copy(thing = THING, fw = fw))
        target = UploadTarget(on = false, complete = false, gen = 0, publicEndpoint = "")
        mobility = ThingMobility.FIXED
        receiver = true
    }

    /** A fresh start of the app over the same [vault] with the card open. */
    private fun TestScope.app(source: UploadSource, vault: PlaceVault = this@TripsControllerTest.vault, trips: Boolean = true, place: HostedPlace = TESTS): DeviceConfigController {
        scope?.cancel()
        val scope = CoroutineScope(backgroundScope.coroutineContext + Job(backgroundScope.coroutineContext[Job]) + UnconfinedTestDispatcher(testScheduler))
        this@TripsControllerTest.scope = scope
        val receipts = PlaceReceipts(vault) { ByteArray(32) { made.toByte() }.also { made++ } }
        return DeviceConfigController(
            scope,
            source,
            MutableStateFlow(DetailLevel.DEVELOPER),
            templates = MutableStateFlow(emptyList()),
            nowEpochS = { now },
            time = testTimeSource,
            place = HostedPlacePorts(HostedPlace.entries.map { PlaceDesk(it, desk) }, receipts, allowed, trips),
            receipts = receipts,
        ).also {
            it.chooseStore(place)
            it.showUpload(true)
            advanceTimeBy(1_000)
        }
    }

    private val DeviceConfigController.step get() = state.value.trips.step

    private fun DeviceConfigController.page(yes: Boolean = true) {
        openTripsPage(PlaceLanguage.ENGLISH) { links.add(it) }
        placeInFront(false)
        if (yes) desk.saysYes(links.last())
    }

    private fun TestScope.back(c: DeviceConfigController) {
        c.placeInFront(true)
        advanceTimeBy(1_000)
    }

    private fun TestScope.move(c: DeviceConfigController) {
        c.startTrips()
        advanceTimeBy(5_000)
    }

    @Test
    fun aNewSensorGetsItsPlaceAndMovesOnlyAfterItsTimeAndByATap() = runTest {
        val source = source()
        val c = app(source)
        assertEquals(TripsState(PlaceStep.OFFER, "0c13"), c.state.value.trips)
        c.page()
        assertTrue(links.single().startsWith("https://place-dev.opensensor.space/moving/#proof=") && links.single().endsWith("&end=0c13&lang=en"))
        back(c)
        assertEquals(TripsState(PlaceStep.TRIPS_AGREED, "0c13", stays = true, from = FROM_S, visitAt = START_S), c.state.value.trips)
        assertEquals(FROM_S + 900, c.state.value.trips.readyAt)
        assertEquals(1, source.clockSets)
        assertTrue(checkNotNull(source.target).let { it.holds(TESTS.draft(THING)) && it.complete == true && it.on == false })
        assertTrue(source.sent.none { it[ConfigFields.UP_ON] == "1" }, "upload stays off")

        for (early in listOf(START_S, FROM_S, FROM_S + 899)) {
            now = early
            move(c)
            assertEquals(PlaceStep.TRIPS_AGREED, c.step)
        }
        assertEquals(emptyList(), source.mobilitySent)
        now = FROM_S + 900
        advanceTimeBy(3_600_000)
        assertEquals(emptyList(), source.mobilitySent, "never by itself")
        move(c)
        assertEquals(PlaceStep.TRIPS_ON, c.step)
        assertEquals(ThingMobility.MOVING, source.mobility)
        assertEquals(true, source.target?.on)
        assertNull(c.dialog.value, "the yes on the page is the yes")
        assertEquals(1, desk.count("/v1/key"))

        val seen = c.state.value.toString()
        assertFalse("key-of-the-desk" in seen || links.any { it in seen } || vault.texts.values.any { text -> text.split(' ').any { it.length == 43 && it in seen } })
    }

    @Test
    fun aSensorWithItsPlaceFromThisPhoneKeepsItsKey() = runTest {
        val source = source().apply { cell = "883f5a98b7fffff" }
        val c = app(source)
        c.openPlacePage(PlaceLanguage.ENGLISH) { links.add(it) }
        desk.saysYes(links.last())
        c.goOnWithPlace()
        advanceTimeBy(5_000)
        assertEquals(PlaceStep.ON, c.state.value.place.step)
        source.status = source.status.copy(state = UploadState.IDLE, lastOk = START_S)
        c.retryUploadRead()
        advanceTimeBy(5_000)
        c.setUploadOn(false)
        advanceTimeBy(5_000)
        desk.yes.clear()

        val again = app(source)
        assertEquals(PlaceStep.OFFER, again.step)
        assertTrue(again.state.value.trips.stays)
        again.page()
        back(again)
        assertEquals(PlaceStep.TRIPS_AGREED, again.step)
        now = FROM_S + 900
        move(again)
        assertEquals(PlaceStep.TRIPS_OFF, again.step)
        assertEquals(1, desk.count("/v1/key"), "the one of the fixed way")
        assertEquals(links.map { it.substringAfter('#') }.toSet().size, 1, "the same receipt")
        assertEquals(false, source.target?.on, "the person turned it off")
    }

    @Test
    fun aPhoneWithNoReceiptSaysThatAnotherOneDidIt() = runTest {
        val source = source()
        val first = app(source, MemoryVault())
        first.page()
        back(first)
        assertEquals(PlaceStep.TRIPS_AGREED, first.step)
        links.clear()
        val c = app(source)
        assertEquals(PlaceStep.OTHER_PHONE, c.step)
        c.page(yes = false.also { links += "" })
        assertEquals(listOf(""), links)
    }

    @Test
    fun thereIsNoButtonWhereTripsCannotGo() = runTest {
        assertEquals(PlaceStep.NEEDS_UPDATE, app(source("idf-cores3-parquet-v6.50")).step)
        for (said in listOf("closed", "other", null)) {
            desk.moving = said
            assertNull(app(source()).step, "$said")
        }
        desk.moving = "full"
        assertEquals(PlaceStep.FULL, app(source()).step)
        desk.moving = "open"
        assertNull(app(source().apply { receiver = false }).step, "no receiver")
        assertNull(app(source().apply { target = target?.copy(publicEndpoint = null) }).step, "old firmware")
        assertNull(app(source().apply { commitFromAnotherLink("mine") }).step, "a store of its own")
        assertNull(app(source(), place = HostedPlace.PRODUCTION).step, "the public network")
        desk.asked.clear()
        val off = app(source(), trips = false)
        off.page(yes = false.also { links += "" })
        off.goOnWithTrips()
        advanceTimeBy(60_000)
        assertNull(off.step)
        assertEquals(emptyList(), desk.asked, "with the switch in the code off")
    }

    @Test
    fun aPhoneWithAWrongClockSetsNothing() = runTest {
        for (off in listOf(-121L, 121L)) {
            vault.texts.clear()
            val source = source()
            val c = app(source)
            c.page()
            desk.clockOff = off
            back(c)
            assertEquals(PlaceStep.CLOCK_WRONG, c.step)
            assertEquals(0, source.clockSets)
            desk.clockOff = 0
            c.goOnWithTrips()
            advanceTimeBy(5_000)
            assertEquals(PlaceStep.TRIPS_AGREED, c.step)
            assertEquals(1, source.clockSets)
        }
    }

    @Test
    fun aBoardThatDoesNotTakeItsClockOrMovingIsAskedAgain() = runTest {
        val source = source()
        val c = app(source)
        c.page()
        source.takesClock = false
        back(c)
        assertEquals(PlaceStep.SENSOR_BUSY, c.step)
        source.takesClock = true
        c.goOnWithTrips()
        advanceTimeBy(5_000)
        assertEquals(PlaceStep.TRIPS_AGREED, c.step)
        now = FROM_S + 900
        source.locationFails = true
        move(c)
        assertEquals(PlaceStep.SENSOR_BUSY, c.step)
        assertEquals(false, source.target?.on)
    }

    @Test
    fun theTimeStaysAfterARestartAndADayWithNoNetwork() = runTest {
        val source = source()
        app(source).run {
            page()
            back(this)
        }
        desk.offline = true
        val c = app(source)
        assertEquals(TripsState(PlaceStep.TRIPS_AGREED, "0c13", stays = true, from = FROM_S, visitAt = START_S), c.state.value.trips)
        now = FROM_S + 900
        c.startTrips()
        advanceTimeBy(600_000)
        assertEquals(PlaceStep.NO_ANSWER, c.step)
        assertEquals(emptyList(), source.mobilitySent, "the desk has to say it again")
    }

    @Test
    fun aYesThatEndedShowsWithTheFirstRefusedFile() = runTest {
        val source = source()
        val c = app(source)
        c.page()
        back(c)
        now = FROM_S + 900
        move(c)
        val asked = desk.count("/v1/moving")
        fun refused(count: Long) {
            source.status = source.status.copy(state = UploadState.IDLE, refused = count)
            c.retryUploadRead()
            advanceTimeBy(5_000)
        }
        refused(1)
        assertEquals(PlaceStep.TRIPS_ON, c.step)
        assertEquals(asked + 1, desk.count("/v1/moving"))
        desk.yes.clear()
        refused(1)
        assertEquals(asked + 1, desk.count("/v1/moving"), "no new file was refused")
        refused(2)
        assertEquals(PlaceStep.TRIPS_ENDED, c.step)
        assertNull(c.state.value.trips.from)
        assertEquals(PlaceStep.TRIPS_ENDED, app(source).step)
    }

    @Test
    fun fixedAgainSaysSoAndNotNowBringsTheOtherWayBack() = runTest {
        val source = source().apply { cell = "883f5a98b7fffff" }
        val c = app(source)
        assertEquals(PlaceStep.OFFER, c.state.value.place.step)
        c.page(yes = false)
        assertNull(c.state.value.place.step, "one way at a time")
        back(c)
        assertEquals(PlaceStep.REFUSED, c.step)
        c.leaveTrips()
        advanceTimeBy(5_000)
        assertEquals(PlaceStep.OFFER, c.state.value.place.step)
        app(source).run {
            assertEquals(PlaceStep.OFFER, step)
            assertEquals(PlaceStep.OFFER, state.value.place.step)
            openPlacePage(PlaceLanguage.ENGLISH) { true }
        }
        assertEquals(PlaceStep.PAGE, app(source).state.value.place.step, "now that way was started")

        val moved = app(source)
        moved.page()
        back(moved)
        now = FROM_S + 900
        move(moved)
        assertEquals(PlaceStep.TRIPS_ON, moved.step)
        source.mobility = ThingMobility.FIXED
        assertEquals(PlaceStep.TRIPS_FIXED, app(source).step)
    }

    /** The answer with the key got lost, or there was no yes. The desk never says which, so the same page opens for an hour and the next one a day later. */
    @Test
    fun aKeyThatIsRefusedBringsTheSamePageForAnHourAndThenOnceADay() = runTest {
        desk.noKey = true
        val source = source()
        val c = app(source)
        c.page()
        back(c)
        assertEquals(PlaceStep.REFUSED, c.step)
        now = START_S + 3_599
        c.page(yes = false)
        back(c)
        assertEquals(PlaceStep.REFUSED, c.step)
        assertEquals(1, links.toSet().size)
        assertEquals(START_S, c.state.value.trips.visitAt, "the same visit")
        now = START_S + 3_600
        assertEquals(PlaceStep.LATER, c.state.value.trips.stepAt(now))
        val pages = links.size
        val later = app(source)
        assertEquals(PlaceStep.LATER, later.step)
        assertEquals(START_S + 86_400, later.state.value.trips.laterAt)
        later.openTripsPage(PlaceLanguage.ENGLISH) { links.add(it) }
        assertEquals(pages, links.size, "no page before its day")
        now = START_S + 86_399
        assertEquals(PlaceStep.LATER, app(source).step)
        now = START_S + 86_400
        desk.noKey = false
        val due = app(source)
        assertEquals(PlaceStep.OFFER, due.step)
        due.page()
        assertEquals(1, links.toSet().size, "always the same receipt")
        back(due)
        assertEquals(PlaceStep.TRIPS_AGREED, due.step)
        assertEquals(START_S + 86_400, due.state.value.trips.visitAt)
        assertEquals(false, source.target?.on)
    }

    /** One count for both pages. It decides about the sentence with the address, and the first file ends it. */
    @Test
    fun bothPagesCountTogetherAndEachHasItsOwnDay() = runTest {
        val source = source().apply { cell = "883f5a98b7fffff" }
        val c = app(source)
        c.openPlacePage(PlaceLanguage.ENGLISH) { true }
        now = START_S + 10_000
        val second = app(source)
        assertEquals(PlaceStep.LATER, second.state.value.place.step)
        assertEquals(PlaceStep.OFFER, second.step, "the other page was not open yet")
        second.page(yes = false)
        assertFalse(second.state.value.trips.often)
        now = START_S + 86_400
        val third = app(source)
        assertEquals(PlaceStep.LATER, third.step, "its visit began later")
        third.leaveTrips()
        advanceTimeBy(5_000)
        assertEquals(PlaceStep.OFFER, third.state.value.place.step)
        third.openPlacePage(PlaceLanguage.ENGLISH) { true }
        assertTrue(third.state.value.place.often)
        now = START_S + 96_400
        val fourth = app(source)
        assertEquals(PlaceStep.OFFER, fourth.step)
        fourth.page()
        assertTrue(fourth.state.value.trips.often)
        back(fourth)
        assertEquals(PlaceStep.TRIPS_AGREED, fourth.step)
        says(source, fourth) { copy(state = UploadState.IDLE, lastOk = now) }
        assertFalse(app(source).state.value.trips.often, "a file went up")
    }

    /** Somebody who wants no trips hears nothing of them until the page can be opened again, and the normal button is there. */
    @Test
    fun afterNotNowTheCardSaysNothingOfTripsUntilTheNextVisit() = runTest {
        val source = source().apply { cell = "883f5a98b7fffff" }
        val c = app(source)
        c.page(yes = false)
        back(c)
        c.leaveTrips()
        advanceTimeBy(5_000)
        val hour = app(source)
        assertEquals(PlaceStep.OFFER, hour.step, "the same page")
        now = START_S + 7_200
        advanceTimeBy(61_000)
        assertNull(hour.step, "the card stayed open")
        val again = app(source)
        assertNull(again.step)
        assertEquals(PlaceStep.OFFER, again.state.value.place.step)
        now = START_S + 86_400
        desk.moving = "closed"
        assertNull(app(source).step, "a closed desk is nothing to hear either")
        desk.moving = "open"
        assertEquals(PlaceStep.OFFER, app(source).step)
    }

    /** One whose yes ended hears that no new trips go up, which is so, and from when on the page is there. */
    @Test
    fun afterAYesThatEndedNotNowSaysThatAlone() = runTest {
        val source = source()
        val c = agreed(source)
        move(c)
        desk.yes.clear()
        says(source, c) { copy(state = UploadState.IDLE, refused = 1) }
        c.page(yes = false)
        c.leaveTrips()
        advanceTimeBy(1_000)
        assertEquals(PlaceStep.TRIPS_ENDED, c.step)
        now = START_S + 7_200
        val later = app(source).state.value.trips
        assertEquals(PlaceStep.LATER, later.step)
        assertTrue(later.over && !later.leaves)
    }

    /** The desk said yes and the phone never kept the time, as the board was busy. A day with no places must not hide it. */
    @Test
    fun aDeskThatIsFullOrClosedStillGivesATimeThatIsThere() = runTest {
        for ((said, step) in listOf("full" to PlaceStep.FULL, "closed" to PlaceStep.PAGE_CLOSED, null to PlaceStep.PAGE_CLOSED)) {
            vault.texts.clear()
            now = START_S
            desk.moving = "open"
            val source = source()
            val c = app(source)
            assertFalse(c.state.value.trips.asks)
            c.page()
            source.takesClock = false
            back(c)
            assertEquals(PlaceStep.SENSOR_BUSY, c.step)
            source.takesClock = true
            desk.moving = said
            now = START_S + 86_400
            val day = app(source)
            assertEquals(step, day.step, "$said")
            assertTrue(day.state.value.trips.asks)
            day.goOnWithTrips()
            advanceTimeBy(5_000)
            assertEquals(PlaceStep.TRIPS_AGREED, day.step, "$said")
            assertFalse(day.state.value.trips.asks)
        }
        // With no time at the desk the card goes back to what it said, and Not now still leads to the other way.
        vault.texts.clear()
        now = START_S
        desk.moving = "open"
        desk.noKey = true
        val source = source().apply { cell = "883f5a98b7fffff" }
        app(source).page(yes = false)
        desk.moving = "full"
        now = START_S + 86_400
        val c = app(source)
        c.goOnWithTrips()
        advanceTimeBy(5_000)
        assertEquals(PlaceStep.FULL, c.step)
        c.leaveTrips()
        advanceTimeBy(5_000)
        assertEquals(PlaceStep.OFFER, c.state.value.place.step)
    }

    /** The question of a closed card hears that the desk is full. A card that opens later asks anew. */
    @Test
    fun anAnswerThatCameAfterTheCardClosedIsNotKept() = runTest {
        val source = source()
        app(source).page(yes = false)
        now = START_S + 86_399
        val c = app(source)
        assertEquals(PlaceStep.LATER, c.step)
        desk.offline = true
        c.goOnWithTrips()
        advanceTimeBy(1_000)
        c.showUpload(false)
        now = START_S + 86_400
        desk.offline = false
        desk.moving = "full"
        val asked = desk.count("/v1/state")
        advanceTimeBy(30_000)
        assertEquals(PlaceStep.FULL, c.step)
        desk.moving = "open"
        c.showUpload(true)
        advanceTimeBy(5_000)
        assertEquals(PlaceStep.OFFER, c.step)
        assertEquals(asked + 2, desk.count("/v1/state"))
    }

    /** The answer of the day before says nothing about a visit that came due while the link was gone. */
    @Test
    fun aVisitThatCameDueWithNoLinkAsksTheDeskOnce() = runTest {
        val source = source()
        val c = app(source)
        c.page(yes = false)
        back(c)
        assertEquals(PlaceStep.REFUSED, c.step)
        val ready = source.snapshot.value
        source.snapshot.value = ready.copy(connection = ConnectionState.Disconnected)
        advanceTimeBy(5_000)
        now = START_S + 86_500
        desk.moving = "full"
        val asked = desk.count("/v1/state")
        repeat(3) {
            source.snapshot.value = ready
            advanceTimeBy(70_000)
            assertEquals(PlaceStep.FULL, c.step)
            source.snapshot.value = ready.copy(connection = ConnectionState.Disconnected)
            advanceTimeBy(5_000)
        }
        assertEquals(asked + 1, desk.count("/v1/state"))
    }

    /** The desk is full when the next visit is due, and the phone loses the internet with the tap. The card names no time that is over. */
    @Test
    fun noAnswerOnADayWithNoPlacesNamesNoTime() = runTest {
        val source = source()
        app(source).page(yes = false)
        now = START_S + 90_000
        desk.moving = "full"
        val c = app(source)
        assertEquals(PlaceStep.FULL, c.step)
        desk.offline = true
        c.goOnWithTrips()
        advanceTimeBy(600_000)
        assertEquals(PlaceStep.NO_ANSWER, c.state.value.trips.stepAt(now))
        desk.offline = false
        c.showUpload(false)
        c.showUpload(true)
        advanceTimeBy(5_000)
        assertEquals(PlaceStep.FULL, c.step, "a card that opens anew asks the desk")
    }

    @Test
    fun aVisitThatBeganWithTheCardOpenIsDueThereADayLater() = runTest {
        val c = app(source())
        advanceTimeBy(7_200_000)
        c.page(yes = false)
        back(c)
        assertEquals(PlaceStep.REFUSED, c.step)
        val asked = desk.count("/v1/state")
        now = START_S + 86_399
        advanceTimeBy(120_000)
        assertEquals(PlaceStep.LATER, c.step)
        assertEquals(asked, desk.count("/v1/state"))
        now = START_S + 86_400
        advanceTimeBy(61_000)
        assertEquals(PlaceStep.OFFER, c.step)
        advanceTimeBy(600_000_000)
        assertEquals(asked + 1, desk.count("/v1/state"), "it asks once")
    }

    @Test
    fun aPageThatCouldNotOpenIsNoVisit() = runTest {
        val c = app(source())
        c.openTripsPage(PlaceLanguage.ENGLISH) { false }
        advanceTimeBy(1_000)
        assertEquals(PlaceStep.NO_BROWSER, c.step)
        assertNull(c.state.value.trips.visitAt)
        now = START_S + 7_200
        c.page()
        assertEquals(now, c.state.value.trips.visitAt)
    }

    @Test
    fun aClockThatWasSetBackBringsThePageAtOnce() = runTest {
        desk.noKey = true
        val source = source()
        app(source).run {
            page()
            back(this)
        }
        now = START_S - 1
        assertEquals(PlaceStep.OFFER, app(source).step)
    }

    /** A due page needs an open desk, and the card says so to somebody who was there before. */
    @Test
    fun aDuePageWaitsForTheDesk() = runTest {
        val source = source()
        app(source).page(yes = false)
        now = START_S + 86_400
        for ((said, step) in listOf("closed" to PlaceStep.PAGE_CLOSED, null to PlaceStep.PAGE_CLOSED, "full" to PlaceStep.FULL, "open" to PlaceStep.OFFER)) {
            desk.moving = said
            assertEquals(step, app(source).step, "$said")
        }
    }

    private fun TestScope.says(source: UploadSource, c: DeviceConfigController, change: UploadStatus.() -> UploadStatus) {
        source.status = source.status.change()
        c.retryUploadRead()
        advanceTimeBy(5_000)
    }

    /** A new sensor whose page got its yes and whose time has come. */
    private fun TestScope.agreed(source: UploadSource): DeviceConfigController = app(source).also {
        it.page()
        back(it)
        assertEquals(if (source.mobility == ThingMobility.MOVING) PlaceStep.TRIPS_OFF else PlaceStep.TRIPS_AGREED, it.step)
        now = FROM_S + 900
    }

    /** The link can end between Moving and the upload. The card must not say that files go up, and the next tap turns it on. */
    @Test
    fun anUploadThatDidNotComeOnIsSaidAndTurnedOnByTheNextTap() = runTest {
        val source = source()
        val c = agreed(source)
        source.failOn = ConfigFields.UP_ON to IllegalStateException("no answer")
        move(c)
        assertEquals(ThingMobility.MOVING, source.mobility)
        assertEquals(PlaceStep.TRIPS_OFF, c.step)
        source.failOn = null
        val again = app(source)
        assertEquals(PlaceStep.TRIPS_OFF, again.step)
        move(again)
        assertEquals(PlaceStep.TRIPS_ON, again.step)
        assertEquals(true, source.target?.on)
        assertEquals(1, source.mobilitySent.size)
    }

    @Test
    fun aGoodTestBeforeMovingDoesNotKeepUploadOff() = runTest {
        val source = source()
        val c = agreed(source)
        says(source, c) { copy(test = UploadTest(UploadTestState.DONE, UploadTestResult.OK, at = START_S + 60)) }
        move(c)
        assertEquals(PlaceStep.TRIPS_ON, c.step)
        assertEquals(true, source.target?.on)
    }

    /** The place came by the button for a fixed sensor, so its upload is not for this way to turn on. */
    @Test
    fun anUploadThatThePersonTurnedOffStaysOffUntilTheTapThatSaysSo() = runTest {
        val source = source().apply { cell = "883f5a98b7fffff" }
        val c = app(source)
        c.openPlacePage(PlaceLanguage.ENGLISH) { links.add(it) }
        desk.saysYes(links.last())
        c.goOnWithPlace()
        advanceTimeBy(5_000)
        c.setUploadOn(false)
        advanceTimeBy(5_000)
        val again = agreed(source)
        move(again)
        assertEquals(PlaceStep.TRIPS_OFF, again.step)
        assertEquals(false, source.target?.on)
        move(again)
        assertEquals(PlaceStep.TRIPS_ON, again.step)
        assertEquals(true, source.target?.on)
        // The same by the switch of the card, and back.
        again.setUploadOn(false)
        advanceTimeBy(5_000)
        assertEquals(PlaceStep.TRIPS_OFF, again.step)
        assertFalse(vault.texts.getValue("$THING trips").substringAfterLast(' ').contains('u'), "the app does not turn it on again")
    }

    /** The next key comes by the page for trips a day after the visit, upload stays off, and the tap turns it on, also after a restart. */
    @Test
    fun aKeyThatEndedBeforeTheFirstFileBringsThePageForTripsADayLater() = runTest {
        val source = source()
        val c = agreed(source)
        move(c)
        source.keyEnds()
        says(source, c) { this }
        assertEquals(PlaceStep.LATER, c.step, "the yes of this hour is used")
        assertEquals(PlaceStep.LATER, app(source).step)
        assertEquals(PlaceStep.OTHER_PHONE, app(source, MemoryVault()).step, "a phone that did not set it up")
        now = START_S + 86_400
        val due = app(source)
        assertEquals(PlaceStep.KEY_ENDED, due.step)
        assertNull(due.state.value.place.step)
        due.page()
        assertTrue("/moving/#" in links.last())
        back(due)
        assertEquals(2, desk.count("/v1/key"))
        assertEquals(PlaceStep.TRIPS_OFF, due.step)
        assertEquals(false, source.target?.on)
        assertEquals("mu", marks().toSet().sorted().joinToString(""))
        val again = app(source)
        move(again)
        assertEquals(PlaceStep.TRIPS_ON, again.step)
        assertEquals(true, source.target?.on)
    }

    /** After a file only a maintainer has the next key, so no page comes back. */
    @Test
    fun aKeyThatEndedAfterAFileNeverBringsAPage() = runTest {
        val source = source()
        val c = agreed(source)
        move(c)
        says(source, c) { copy(state = UploadState.IDLE, lastOk = now) }
        says(source, c) { copy(state = UploadState.STOPPED, err = UploadError.AUTH, code = "InvalidAccessKeyId") }
        for (at in listOf(now, START_S + 86_400, START_S + 900_000)) {
            now = at
            assertEquals(PlaceStep.ENDED, app(source).step)
        }
    }

    /** The board still has the settings of the place, and no file goes up with that key. So the way does not go on as with a good one. */
    @Test
    fun aKeyThatHasEndedIsNoPlaceOnTheBoard() = runTest {
        val source = source()
        val c = agreed(source)
        val keys = desk.count("/v1/key")
        // It ended since the card was read, so only the read at the tap says it.
        source.status = source.status.copy(state = UploadState.STOPPED, err = UploadError.AUTH, code = "InvalidAccessKeyId")
        move(c)
        assertEquals(PlaceStep.LATER, c.step)
        assertEquals(emptyList(), source.mobilitySent)
        assertEquals(false, source.target?.on)
        assertEquals(keys, desk.count("/v1/key"))

        // A page that is open from before asks for a key, and never for the time alone.
        vault.texts.clear()
        val open = source()
        val second = agreed(open)
        move(second)
        desk.yes.clear()
        says(open, second) { copy(state = UploadState.IDLE, refused = 1) }
        second.page()
        desk.noKey = true
        open.status = open.status.copy(state = UploadState.STOPPED, err = UploadError.AUTH, code = "InvalidAccessKeyId")
        val again = app(open)
        again.goOnWithTrips()
        advanceTimeBy(5_000)
        assertFalse(again.step in setOf(PlaceStep.TRIPS_ON, PlaceStep.TRIPS_OFF, PlaceStep.TRIPS_AGREED), "${again.step}")
        assertEquals("/v1/key", desk.asked.last { it != "/v1/state" && it != "/v1/moving" })
    }

    /** The phone can end the app while the browser is open. The second yes is there all the same, and its time can be ahead. */
    @Test
    fun aSecondYesGoesOnAfterARestartAndSaysFromWhenOn() = runTest {
        val source = source()
        val c = agreed(source)
        move(c)
        desk.yes.clear()
        says(source, c) { copy(state = UploadState.IDLE, refused = 1) }
        assertEquals(PlaceStep.TRIPS_ENDED, c.step)
        c.page(yes = false)
        c.leaveTrips()
        advanceTimeBy(1_000)
        assertEquals(PlaceStep.TRIPS_ENDED, c.step, "nobody wanted it")
        c.page()
        val again = app(source)
        assertEquals(PlaceStep.PAGE, again.step)
        now = START_S
        again.goOnWithTrips()
        advanceTimeBy(5_000)
        assertEquals(TripsState(PlaceStep.TRIPS_ON, "0c13", stays = true, from = FROM_S, on = true, visitAt = START_S), again.state.value.trips)
    }

    /** Nothing sets it to Moving again, and the tap is for the upload alone. */
    @Test
    fun aSensorOnMovingOnlyGetsItsUpload() = runTest {
        val source = source().apply { mobility = ThingMobility.MOVING }
        val c = agreed(source)
        assertTrue(c.state.value.trips.agreed, "nobody has to ask first")
        now = FROM_S + 899
        move(c)
        assertEquals(PlaceStep.TRIPS_OFF, c.step)
        now = FROM_S + 900
        move(c)
        assertEquals(PlaceStep.TRIPS_ON, c.step)
        assertEquals(emptyList(), source.mobilitySent)
        assertEquals(true, source.target?.on)
    }

    @Test
    fun aYesThatEndedAlsoShowsOnASensorThatIsFixedAgain() = runTest {
        val source = source()
        move(agreed(source))
        source.mobility = ThingMobility.FIXED
        val c = app(source)
        assertEquals(PlaceStep.TRIPS_FIXED, c.step)
        desk.yes.clear()
        val asked = desk.count("/v1/moving")
        says(source, c) { copy(state = UploadState.IDLE, refused = 4) }
        assertEquals(asked + 1, desk.count("/v1/moving"))
        assertEquals(PlaceStep.TRIPS_ENDED, c.step)
    }

    /** The gateway refuses no file of a sensor on hold, so its error alone is the sign. */
    @Test
    fun aHoldShowsWithNoRefusedFile() = runTest {
        val source = source()
        val c = agreed(source)
        move(c)
        desk.noTime = true
        says(source, c) { copy(state = UploadState.BACKOFF, err = UploadError.SERVER) }
        assertEquals(PlaceStep.TRIPS_HELD, c.step)
    }

    @Test
    fun theStateOfTheDeskIsAskedOncePerOpenCard() = runTest {
        val source = source()
        val c = app(source)
        val asked = desk.count("/v1/state")
        for (i in 1L..3L) says(source, c) { copy(refused = i) }
        assertEquals(asked, desk.count("/v1/state"))
        c.showUpload(false)
        c.showUpload(true)
        advanceTimeBy(5_000)
        assertEquals(asked + 1, desk.count("/v1/state"))
    }

    private fun marks() = vault.texts.getValue("$THING trips").substringAfterLast(' ')

    /** The app can be closed at any step, and the next start goes on from what the phone noted and the board holds. */
    @Test
    fun aRestartWithThePageOpenGoesOn() = runTest {
        val source = source()
        app(source).page()
        val again = app(source)
        assertEquals(PlaceStep.PAGE, again.step)
        again.goOnWithTrips()
        advanceTimeBy(5_000)
        assertEquals(PlaceStep.TRIPS_AGREED, again.step)
    }

    @Test
    fun aRestartWhileTheKeyGoesToTheBoardGoesOn() = runTest {
        val source = source()
        val c = app(source)
        c.page()
        source.gate = CompletableDeferred()
        back(c)
        assertEquals(PlaceStep.SENDING, c.step)
        scope?.cancel()
        source.gate = null
        val again = app(source)
        assertEquals(PlaceStep.PAGE, again.step)
        again.goOnWithTrips()
        advanceTimeBy(5_000)
        assertEquals(PlaceStep.TRIPS_AGREED, again.step)
        now = FROM_S + 900
        move(again)
        assertEquals(PlaceStep.TRIPS_ON, again.step)
        assertEquals(true, source.target?.on)
    }

    @Test
    fun aRestartAfterTheKeyAndBeforeTheTimeNeedsNoSecondKey() = runTest {
        val source = source()
        val c = app(source)
        c.page()
        source.takesClock = false
        back(c)
        assertEquals(PlaceStep.SENSOR_BUSY, c.step)
        source.takesClock = true
        val again = app(source)
        assertEquals(PlaceStep.PAGE, again.step)
        again.goOnWithTrips()
        advanceTimeBy(5_000)
        now = FROM_S + 900
        move(again)
        assertEquals(PlaceStep.TRIPS_ON, again.step)
        assertEquals(true, source.target?.on)
        assertEquals(1, desk.count("/v1/key"))
    }

    @Test
    fun aRestartAfterALostKeySaysSoAgain() = runTest {
        desk.noKey = true
        val source = source()
        val c = app(source)
        c.page()
        back(c)
        val again = app(source)
        assertEquals(PlaceStep.PAGE, again.step)
        again.goOnWithTrips()
        advanceTimeBy(5_000)
        assertEquals(PlaceStep.REFUSED, again.step)
        desk.noKey = false
        again.page()
        back(again)
        assertEquals(PlaceStep.TRIPS_AGREED, again.step)
    }

    @Test
    fun aRestartBetweenMovingAndTheUploadNeedsOneTap() = runTest {
        val source = source()
        val c = agreed(source)
        source.gate = CompletableDeferred()
        move(c)
        scope?.cancel()
        source.gate = null
        assertEquals(ThingMobility.MOVING, source.mobility)
        val again = app(source)
        assertEquals(PlaceStep.TRIPS_OFF, again.step)
        move(again)
        assertEquals(PlaceStep.TRIPS_ON, again.step)
        assertEquals(1, source.mobilitySent.size)
    }

    @Test
    fun aRestartOnHoldSaysSoAgainAndEndsWithIt() = runTest {
        val source = source()
        move(agreed(source))
        desk.noTime = true
        source.status = source.status.copy(state = UploadState.BACKOFF, err = UploadError.SERVER)
        val again = app(source)
        assertEquals(PlaceStep.TRIPS_HELD, again.step)
        desk.noTime = false
        says(source, again) { copy(state = UploadState.IDLE, err = null) }
        assertEquals(PlaceStep.TRIPS_ON, again.step)
    }

    /** What the card says after Not now is what the board says, with no word of Fixed for a sensor on Moving. */
    @Test
    fun notNowAfterNoAnswerGoesBackToWhereTheSensorIs() = runTest {
        for ((mobility, step) in listOf(ThingMobility.MOVING to PlaceStep.TRIPS_OFF, ThingMobility.FIXED to PlaceStep.TRIPS_AGREED)) {
            vault.texts.clear()
            desk.offline = false
            now = START_S
            val source = source().apply { this.mobility = mobility }
            val c = agreed(source)
            desk.offline = true
            move(c)
            advanceTimeBy(900_000)
            assertEquals(PlaceStep.NO_ANSWER, c.step)
            c.leaveTrips()
            advanceTimeBy(5_000)
            assertEquals(step, c.step, "$mobility")
            assertEquals(FROM_S, c.state.value.trips.from)
        }
    }

    /** The board turned upload on and nobody heard it. So the card names the link and says nothing of the upload. */
    @Test
    fun aLinkThatEndsWithTheUploadIsNotToldAsUploadOff() = runTest {
        val source = source()
        val c = agreed(source)
        val up = source.snapshot.value
        source.afterWrite = { if (it[ConfigFields.UP_ON] == "1") source.snapshot.value = up.copy(connection = ConnectionState.Disconnected) }
        source.silentOn = ConfigFields.UP_ON
        move(c)
        assertEquals(PlaceStep.NEEDS_BLUETOOTH, c.step)
        assertEquals(true, source.target?.on)
        source.afterWrite = null
        source.snapshot.value = up
        advanceTimeBy(20_000)
        assertEquals(PlaceStep.TRIPS_ON, c.step, "with no tap")
        assertEquals(PlaceStep.TRIPS_ON, app(source).step)
    }

    @Test
    fun aLostAnswerOnALinkThatStaysIsReadFromTheBoard() = runTest {
        val source = source()
        val c = agreed(source)
        source.silentOn = ConfigFields.UP_ON
        move(c)
        assertEquals(PlaceStep.TRIPS_ON, c.step)
        assertEquals(true, source.target?.on)
    }

    /** Another phone set it to Fixed a moment before, and the button is for the upload alone. */
    @Test
    fun turnUploadOnNeverSetsTheSensorToMoving() = runTest {
        val source = source().apply { mobility = ThingMobility.MOVING }
        val c = agreed(source)
        source.mobility = ThingMobility.FIXED
        move(c)
        assertEquals(PlaceStep.TRIPS_FIXED, c.step)
        assertEquals(emptyList(), source.mobilitySent)
        assertEquals(false, source.target?.on)
    }

    /** Somebody turned upload on and off by the switch before Moving, so it is theirs and the tap leaves it off. */
    @Test
    fun theSwitchOfTheCardEndsWhatTheAppWouldTurnOn() = runTest {
        val source = source()
        val c = agreed(source)
        assertEquals("u", marks())
        c.setUploadOn(true)
        advanceTimeBy(3_000)
        c.confirm()
        advanceTimeBy(5_000)
        assertEquals(true, source.target?.on)
        assertEquals("-", marks())
        c.setUploadOn(false)
        advanceTimeBy(5_000)
        val again = app(source)
        move(again)
        assertEquals(PlaceStep.TRIPS_OFF, again.step)
        assertEquals(false, source.target?.on)
    }

    @Test
    fun aTimeThatIsOverNeedsNoWait() = runTest {
        now = FROM_S + 5_000
        val source = source()
        val c = app(source)
        c.page()
        back(c)
        assertEquals(PlaceStep.TRIPS_AGREED, c.step)
        move(c)
        assertEquals(PlaceStep.TRIPS_ON, c.step)
    }

    /** A maintainer gave it a new key, so this phone hears no for good. The desk does not say so, and the card goes on by the same rule. */
    @Test
    fun aTimeThatIsRefusedFollowsTheSameRule() = runTest {
        desk.noTime = true
        val source = source()
        val c = app(source)
        c.page()
        back(c)
        assertEquals(PlaceStep.REFUSED, c.step)
        c.goOnWithTrips()
        advanceTimeBy(1_000)
        assertEquals(PlaceStep.REFUSED, c.step)
        assertEquals(1, desk.count("/v1/key"), "the board has its key")
        now = START_S + 3_600
        assertEquals(PlaceStep.LATER, app(source).step)
        now = START_S + 86_400
        assertEquals(PlaceStep.OFFER, app(source).step)
    }

    /** The key is still good while the gateway has an error of its own, so there is no page for it. */
    @Test
    fun anErrorOfTheGatewayBringsNoPage() = runTest {
        desk.noTime = true
        val source = source()
        val c = app(source)
        c.page()
        back(c)
        now = START_S + 86_400
        source.status = source.status.copy(state = UploadState.BACKOFF, err = UploadError.SERVER)
        val held = app(source)
        assertEquals(PlaceStep.TRIPS_HELD, held.step)
        val pages = links.size
        held.openTripsPage(PlaceLanguage.ENGLISH) { links.add(it) }
        assertEquals(pages, links.size)
    }

    /** The desk says no here too, and a new yes would be for nothing. */
    @Test
    fun aSensorOnHoldWaitsAndAsksAgainAfterIt() = runTest {
        for (ends in listOf(false, true)) {
            vault.texts.clear()
            desk.noTime = false
            now = START_S
            val source = source()
            val c = app(source)
            c.page()
            back(c)
            now = FROM_S + 900
            move(c)
            fun says(change: UploadStatus.() -> UploadStatus) {
                source.status = source.status.change()
                c.retryUploadRead()
                advanceTimeBy(5_000)
            }
            desk.noTime = true
            says { copy(state = UploadState.BACKOFF, err = UploadError.SERVER, refused = 1) }
            assertEquals(PlaceStep.TRIPS_HELD, c.step)
            val asked = desk.count("/v1/moving")
            says { copy(refused = 2) }
            assertEquals(PlaceStep.TRIPS_HELD, c.step)
            assertEquals(asked, desk.count("/v1/moving"))
            desk.noTime = ends
            says { copy(state = UploadState.IDLE, err = null) }
            assertEquals(if (ends) PlaceStep.TRIPS_ENDED else PlaceStep.TRIPS_ON, c.step)
            assertEquals(asked + 1, desk.count("/v1/moving"))
        }
    }

    @Test
    fun aSensorThatSentAFileAndLostItsPlaceGetsNoButton() = runTest {
        val source = source()
        val c = app(source)
        c.page()
        back(c)
        source.status = source.status.copy(state = UploadState.IDLE, lastOk = START_S)
        c.retryUploadRead()
        advanceTimeBy(5_000)
        source.target = UploadTarget(on = false, complete = false, gen = 9, publicEndpoint = "")
        source.status = source.status.copy(state = UploadState.OFF, lastOk = null)
        assertEquals(PlaceStep.NEEDS_NEW_KEY, app(source).step)
    }

    private val DeviceConfigController.place get() = state.value.place

    private fun UploadSource.forgets() {
        target = UploadTarget(on = false, complete = false, gen = (target?.gen ?: 0) + 1, publicEndpoint = "")
    }

    private fun UploadSource.sentKey() = sent.any { ConfigFields.UP_S3_SECRET in it }

    /** A yes for trips with its time, on a Fixed sensor whose storage was forgotten before the first file. */
    private fun TestScope.agreedAndForgot(): UploadSource = source().apply { cell = "883f5a98b7fffff" }.also {
        agreed(it)
        it.forgets()
        it.sent.clear()
    }

    private fun TestScope.taps(tap: () -> Unit) {
        tap()
        advanceTimeBy(5_000)
    }

    /** The page for a fixed sensor ends a yes for trips, so the contract opens it only for a person who wants the sensor Fixed from now on. */
    @Test
    fun aPersonWithAYesForTripsCanHaveOnlyAFixedPlace() = runTest {
        for (later in listOf(60L, 7_200L, 86_500L)) {
            vault.texts.clear()
            links.clear()
            desk.yes.clear()
            now = START_S
            val source = agreedAndForgot()
            now = START_S + later
            val c = app(source)
            assertNull(c.place.step, "not by itself")
            assertTrue(c.state.value.trips.counted && c.place.open)
            val keys = desk.count("/v1/key")
            taps { c.openPlacePage(PlaceLanguage.ENGLISH) { links.add(it) } }
            assertEquals(1, links.size, "no page before the tap that says what it ends")

            taps { c.fixedInsteadOfTrips() }
            assertEquals(PlaceStep.OFFER, c.place.step, "after $later s")
            assertTrue(c.place.endsTrips)
            assertNull(c.step, "one way at a time")
            val again = app(source)
            assertEquals(PlaceStep.OFFER, again.place.step)
            assertTrue(again.place.endsTrips && again.step == null)

            desk.yes.clear()
            again.openPlacePage(PlaceLanguage.ENGLISH) { links.add(it) }
            again.placeInFront(false)
            assertFalse("/moving/" in links.last())
            assertEquals(1, links.map { it.substringAfter('#') }.toSet().size, "the same receipt")
            assertTrue(FROM_S.toString() in vault.texts.getValue("$THING trips"), "the yes counts until the key is here")
            desk.saysYes(links.last())
            back(again)
            assertEquals(PlaceStep.ON, again.place.step)
            assertFalse(again.place.endsTrips)
            assertEquals(keys + 1, desk.count("/v1/key"))
            assertEquals(true, source.target?.on)
            assertEquals(emptyList(), source.mobilitySent)
            assertNull(vault.texts["$THING trips"], "that yes has ended")
            assertFalse(app(source).state.value.trips.agreed)
        }
    }

    @Test
    fun theWayToAFixedPlaceLeadsBackToTripsUntilItsKeyIsThere() = runTest {
        val source = agreedAndForgot()
        val c = app(source)
        val before = c.state.value.trips
        taps { c.fixedInsteadOfTrips() }
        taps { c.backToTrips() }
        assertEquals(before, c.state.value.trips)
        assertNull(c.place.step)
        assertFalse(c.place.endsTrips)

        taps { c.fixedInsteadOfTrips() }
        desk.yes.clear()
        c.openPlacePage(PlaceLanguage.ENGLISH) { true }
        c.placeInFront(false)
        back(c)
        assertEquals(PlaceStep.REFUSED, c.place.step)
        assertTrue(c.place.endsTrips)
        val again = app(source)
        assertEquals(PlaceStep.PAGE, again.place.step)
        taps { again.backToTrips() }
        assertNull(again.place.step)
        assertEquals(FROM_S, again.state.value.trips.from, "nobody ended it")
        assertEquals(before.step, app(source).step)
        assertFalse(source.sentKey())
    }

    /** No place for a fixed sensor while it is on Moving, and the yes for trips shows again. */
    @Test
    fun aSensorSetToMovingHasNoWayToAFixedPlace() = runTest {
        val source = agreedAndForgot()
        val c = app(source)
        taps { c.fixedInsteadOfTrips() }
        c.openPlacePage(PlaceLanguage.ENGLISH) { true }
        c.placeInFront(false)
        // The link is lost while the browser is open, and another phone sets it to Moving.
        source.mobility = ThingMobility.MOVING
        val keys = desk.count("/v1/key")
        val moving = app(source)
        assertNull(moving.place.step)
        assertFalse(moving.place.open)
        assertEquals(FROM_S, moving.state.value.trips.from)
        assertTrue(moving.step != null)
        taps { moving.fixedInsteadOfTrips() }
        taps { moving.openPlacePage(PlaceLanguage.ENGLISH) { links.add(it) } }
        taps { moving.goOnWithPlace() }
        assertEquals(1, links.size)
        assertEquals(keys, desk.count("/v1/key"), "a key would end the yes for nothing")
        assertFalse(source.sentKey())
        source.mobility = ThingMobility.FIXED
        val fixed = app(source)
        assertNull(fixed.place.step, "it moved since, so the person says it again")
        assertTrue(fixed.step != null)
    }

    /** Only a maintainer has the next key then, whatever the person wants. */
    @Test
    fun aSensorThatSentAFileGetsNoFixedPlaceInsteadOfTrips() = runTest {
        for (chosen in listOf(false, true)) {
            vault.texts.clear()
            links.clear()
            val source = agreedAndForgot()
            val c = app(source)
            if (chosen) taps { c.fixedInsteadOfTrips() }
            PlaceReceipts(vault) { ByteArray(32) }.sentFile(THING, TESTS)
            val keys = desk.count("/v1/key")
            val again = app(source)
            assertEquals(PlaceStep.NEEDS_NEW_KEY, again.step)
            assertEquals(if (chosen) PlaceStep.NEEDS_NEW_KEY else null, again.place.step)
            assertFalse(again.place.endsTrips)
            taps { again.fixedInsteadOfTrips() }
            taps { again.openPlacePage(PlaceLanguage.ENGLISH) { links.add(it) } }
            assertEquals(1, links.size)
            assertEquals(keys, desk.count("/v1/key"))
        }
    }

    /** Opens the page for a fixed sensor and comes back from it. */
    private fun TestScope.fixedPage(c: DeviceConfigController, yes: Boolean) {
        c.openPlacePage(PlaceLanguage.ENGLISH) { links.add(it) }
        assertFalse("/moving/" in links.last())
        c.placeInFront(false)
        if (yes) desk.saysYes(links.last())
        back(c)
    }

    private fun assertNothingWentOut(source: UploadSource, c: DeviceConfigController) {
        assertFalse(source.sentKey(), "no board gets that key")
        assertTrue(source.sent.none { it[ConfigFields.UP_ON] == "1" })
        assertEquals(false, source.target?.on)
        assertFalse("key-of-the-desk" in c.state.value.toString())
    }

    /** The desk gives a key for the last yes, on whichever page it was. By the one for trips, trips on the card would become public. */
    @Test
    fun aKeyThatCameByTheYesForTripsGoesToNoBoard() = runTest {
        val source = source().apply { cell = "883f5a98b7fffff" }
        val first = agreed(source)
        move(first)
        assertEquals(PlaceStep.TRIPS_ON, first.step)
        source.mobility = ThingMobility.FIXED
        source.forgets()
        source.sent.clear()
        now = START_S + 86_400
        val times = desk.count("/v1/moving")
        // The yes for trips once more, and the app ends before it asks.
        app(source).page()
        val c = app(source)
        taps { c.fixedInsteadOfTrips() }
        fixedPage(c, yes = false)
        assertNothingWentOut(source, c)
        assertEquals(PlaceStep.REFUSED, c.place.step)
        assertTrue(c.place.endsTrips, "the words about the yes stay")
        assertEquals(0, desk.count("/v1/moving") - times, "the key says it")
        assertTrue(PlaceReceipts(vault) { ByteArray(32) }.trips(THING)?.note?.counted == true)
        val again = app(source)
        assertEquals(PlaceStep.PAGE, again.place.step)
        assertTrue(again.place.endsTrips && again.step == null)

        val keys = desk.count("/v1/key")
        fixedPage(again, yes = true)
        assertEquals(PlaceStep.ON, again.place.step)
        assertEquals(keys + 1, desk.count("/v1/key"))
        assertEquals(true, source.target?.on)
        assertEquals(ThingMobility.FIXED, source.mobility)
        assertNull(vault.texts["$THING trips"])
    }

    /** The same with a first yes that the app never picked up. Then it learns only from the desk that there is one. */
    @Test
    fun afterNotNowAKeyByTheYesForTripsGoesToNoBoardEither() = runTest {
        val source = source().apply { cell = "883f5a98b7fffff" }
        app(source).page()
        val c = app(source)
        taps { c.leaveTrips() }
        assertEquals(PlaceStep.OFFER, c.place.step)
        assertTrue(c.place.endsTrips, "nobody heard a time, and there can be one")
        assertFalse(c.place.leadsBack)
        fixedPage(c, yes = false)
        assertNothingWentOut(source, c)
        assertEquals(PlaceStep.REFUSED, c.place.step)
        assertTrue(c.place.endsTrips && c.place.leadsBack)
        taps { c.backToTrips() }
        assertTrue(c.state.value.trips.counted)
        taps { c.fixedInsteadOfTrips() }
        fixedPage(c, yes = true)
        assertEquals(PlaceStep.ON, c.place.step)
        assertEquals(true, source.target?.on)
    }

    /** Nobody knows then by which page the key came, so it waits in the app. */
    @Test
    fun aKeyWaitsUntilTheDeskSaysThatTheYesForTripsIsOver() = runTest {
        desk.says = { null }
        for (yes in listOf(true, false)) {
            vault.texts.clear()
            val source = agreedAndForgot()
            val c = app(source)
            taps { c.fixedInsteadOfTrips() }
            desk.noAnswerForTime = true
            val keys = desk.count("/v1/key")
            fixedPage(c, yes)
            assertEquals(PlaceStep.WAITING, c.place.step)
            assertNothingWentOut(source, c)
            advanceTimeBy(600_000)
            assertEquals(PlaceStep.NO_ANSWER, c.place.step)
            assertTrue(c.place.endsTrips)
            allowed.value = false
            taps { c.goOnWithPlace() }
            assertNothingWentOut(source, c)
            allowed.value = true
            advanceTimeBy(1_000)
            desk.noAnswerForTime = false
            taps { c.goOnWithPlace() }
            assertEquals(keys + 1, desk.count("/v1/key"), "the same key")
            if (yes) {
                assertEquals(PlaceStep.ON, c.place.step)
                assertEquals(true, source.target?.on)
            } else {
                assertNothingWentOut(source, c)
                assertEquals(PlaceStep.REFUSED, c.place.step)
            }
        }
    }

    /** The words of `for` that help nobody, no field at all and one that no version of the contract has. */
    private val unsaid = listOf<(String) -> String?>({ null }, { "boat" })

    /** The table of step 4 in docs/desk.md, on the way to a fixed place. */
    @Test
    fun onTheWayToAFixedPlaceTheKeySaysWhetherTheBoardGetsIt() = runTest {
        for (says in unsaid + { it }) {
            for (yes in listOf(true, false)) {
                vault.texts.clear()
                desk.says = { it }
                val source = agreedAndForgot()
                val c = app(source)
                taps { c.fixedInsteadOfTrips() }
                desk.says = says
                val (keys, times) = desk.count("/v1/key") to desk.count("/v1/moving")
                fixedPage(c, yes)
                val asks = if (says("fixed") == "fixed") 0 else 1
                assertEquals(keys + 1 to times + asks, desk.count("/v1/key") to desk.count("/v1/moving"), "it asks only when the key does not say it")
                if (yes) {
                    assertEquals(PlaceStep.ON, c.place.step)
                    assertEquals(true, source.target?.on)
                    assertNull(vault.texts["$THING trips"], "that yes has ended")
                    assertFalse(c.place.endsTrips || c.place.leadsBack)
                } else {
                    assertNothingWentOut(source, c)
                    assertEquals(PlaceStep.REFUSED, c.place.step)
                    assertTrue(c.place.endsTrips && c.place.leadsBack)
                    // The key is forgotten, so the next one comes by a yes on this page.
                    fixedPage(c, yes = true)
                    assertEquals(PlaceStep.ON, c.place.step)
                    assertEquals(keys + 2, desk.count("/v1/key"))
                }
            }
        }
    }

    /** The same table on the way to trips. A key for a fixed place sets the board up too, with upload off, and the next yes needs no other key. */
    @Test
    fun onTheWayToTripsAKeyForAFixedPlaceBringsThePageForTripsAgain() = runTest {
        for (says in unsaid + { it }) {
            vault.texts.clear()
            now = START_S
            desk.says = { it }
            val source = agreedAndForgot()
            val c = app(source)
            taps { c.fixedInsteadOfTrips() }
            c.openPlacePage(PlaceLanguage.ENGLISH) { links.add(it) }
            desk.saysYes(links.last())
            val again = app(source)
            taps { again.backToTrips() }
            desk.says = says
            val (keys, times) = desk.count("/v1/key") to desk.count("/v1/moving")
            taps { again.goOnWithTrips() }
            val asks = if (says("fixed") == "fixed") 0 else 1
            assertEquals(keys + 1 to times + asks, desk.count("/v1/key") to desk.count("/v1/moving"))
            assertTrue(source.target?.complete == true)
            assertEquals(false, source.target?.on)
            assertEquals(PlaceStep.REFUSED, again.step, "the same page, in its hour")
            assertNull(again.state.value.trips.from)
            assertNull(again.place.step)
            assertEquals(emptyList(), source.mobilitySent)

            // The one rule for the page for trips, an hour and a day after its visit began.
            now = START_S + 3_600
            assertEquals(PlaceStep.LATER, app(source).step)
            now = START_S + 86_400
            val due = app(source)
            assertEquals(PlaceStep.OFFER, due.step)
            due.page()
            assertTrue("/moving/" in links.last())
            back(due)
            assertEquals(PlaceStep.TRIPS_AGREED, due.step)
            assertEquals(keys + 1, desk.count("/v1/key"), "no other key")
            assertEquals(false, source.target?.on)
            move(due)
            assertEquals(PlaceStep.TRIPS_ON, due.step)
            assertEquals(true, source.target?.on)
        }
    }

    @Test
    fun onTheWayToTripsAKeyForTripsGoesOnWithItsTime() = runTest {
        for (says in unsaid + { it }) {
            vault.texts.clear()
            desk.says = says
            now = START_S
            val (keys, times) = desk.count("/v1/key") to desk.count("/v1/moving")
            val source = source()
            agreed(source)
            assertEquals(keys + 1 to times + 1, desk.count("/v1/key") to desk.count("/v1/moving"))
            assertEquals(false, source.target?.on)
        }
    }

    /** The public network has no page for trips, so nothing is asked there. A key that says trips all the same goes to no board. */
    @Test
    fun thePublicNetworkGoesOnAtOnce() = runTest {
        for (says in unsaid + listOf<(String) -> String?>({ "fixed" }, { "trips" })) {
            vault.texts.clear()
            desk.says = says
            desk.asked.clear()
            val source = source().apply { cell = "883f5a98b7fffff" }
            val c = app(source, place = HostedPlace.PRODUCTION)
            fixedPage(c, yes = true)
            assertTrue(desk.asked.none { "/v1/moving" in it })
            if (says("") == "trips") {
                assertNothingWentOut(source, c)
                assertEquals(PlaceStep.REFUSED, c.place.step)
                assertNull(vault.texts["$THING trips"])
            } else {
                assertEquals(PlaceStep.ON, c.place.step)
                assertEquals(true, source.target?.on)
            }
            assertFalse(c.place.endsTrips)
        }
    }

    /** A yes for trips that nobody picked up can count at the desk, so the words stay from *Not now* until a key ends it. */
    @Test
    fun afterNotNowTheCardSaysWhatTheKeyEndsAlsoWithNoTime() = runTest {
        val source = source().apply { cell = "883f5a98b7fffff" }
        val c = app(source)
        assertFalse(c.place.endsTrips, "nobody opened the page for trips")
        c.page(yes = false)
        taps { c.leaveTrips() }
        fun says(card: DeviceConfigController, step: PlaceStep) {
            assertEquals(step, card.place.step)
            assertTrue(card.place.endsTrips)
            assertFalse(card.place.leadsBack, "the page for trips comes back by its own rule")
        }
        says(c, PlaceStep.OFFER)
        val again = app(source)
        says(again, PlaceStep.OFFER)
        again.openPlacePage(PlaceLanguage.ENGLISH) { links.add(it) }
        says(again, PlaceStep.PAGE)
        val third = app(source)
        says(third, PlaceStep.PAGE)
        fixedPage(third, yes = true)
        assertEquals(PlaceStep.ON, third.place.step)
        assertFalse(third.place.endsTrips)
        assertNull(vault.texts["$THING trips"])
    }

    /** The page for trips was opened again and closed, so no time shows. The yes from before can still count, and its end is said first. */
    @Test
    fun aTimeThatWasKnownOnceIsNotForgottenWithThePage() = runTest {
        val source = agreedAndForgot()
        now = START_S + 86_400
        val c = app(source)
        c.page(yes = false)
        assertNull(c.state.value.trips.from)
        assertTrue(c.state.value.trips.counted)
        assertTrue(app(source).state.value.trips.counted)
        val again = app(source)
        taps { again.leaveTrips() }
        for (card in listOf(again, app(source))) {
            assertEquals(PlaceStep.OFFER, card.place.step)
            assertTrue(card.place.endsTrips, "before the page opens")
            assertNull(card.step)
        }

        // On Moving nobody is offered a fixed place, and Not now stays quiet.
        source.mobility = ThingMobility.MOVING
        now += 7_200
        val moving = app(source)
        assertNull(moving.place.step)
        assertNull(moving.step)
        source.mobility = ThingMobility.FIXED
        val fixed = app(source)
        assertEquals(PlaceStep.OFFER, fixed.place.step)
        assertTrue(fixed.place.endsTrips)
        taps { fixed.backToTrips() }
        assertNull(fixed.place.step)
        assertEquals(PlaceStep.LATER, fixed.step)
        assertTrue(fixed.state.value.trips.counted)
    }

    @Test
    fun theWayBackToTripsNamesALinkThatIsGone() = runTest {
        val source = agreedAndForgot()
        val c = app(source)
        val before = c.step
        taps { c.fixedInsteadOfTrips() }
        val up = source.snapshot.value
        source.snapshot.value = up.copy(connection = ConnectionState.Disconnected)
        advanceTimeBy(1_000)
        taps { c.backToTrips() }
        assertEquals(PlaceStep.NEEDS_BLUETOOTH, c.step)
        assertNull(c.place.step)
        source.snapshot.value = up
        advanceTimeBy(20_000)
        assertEquals(before, c.step, "with no tap")
        assertEquals(FROM_S, c.state.value.trips.from)
        assertNull(c.place.step)
    }

    /** The switch turns upload on for a board that has its key, so no page is needed, and the yes stays. */
    @Test
    fun aBoardWithItsKeyNeedsNoOtherPlace() = runTest {
        val source = source().apply { cell = "883f5a98b7fffff" }
        val c = agreed(source)
        assertFalse(c.place.open)
        taps { c.fixedInsteadOfTrips() }
        assertEquals(PlaceStep.TRIPS_AGREED, c.step)
        assertNull(c.place.step)
        assertEquals(FROM_S, c.state.value.trips.from)
    }

    @Test
    fun aKeyThatEndedBeforeTheFirstFileCanBringOnlyAFixedPlace() = runTest {
        val source = source().apply { cell = "883f5a98b7fffff" }
        agreed(source)
        source.keyEnds()
        val c = app(source)
        assertNull(c.place.step)
        taps { c.fixedInsteadOfTrips() }
        assertEquals(PlaceStep.KEY_ENDED, c.place.step)
        assertTrue(c.place.endsTrips)
        taps { c.backToTrips() }
        assertNull(c.place.step)
        assertEquals(FROM_S, c.state.value.trips.from)
    }

    @Test
    fun onlyFirmwareThatWaitsForTheDayIsNamed() {
        for (fw in listOf("idf-cores3-parquet-v6.51", "idf-cores3-parquet-v7.0", "idf-waveshare-parquet-v2.45", "idf-crowpanel-parquet-v0.21", "idf-epaper397-parquet-v0.100")) assertTrue(TripsFirmware.waits(fw), fw)
        for (fw in listOf(null, "", "v0.3.0", "idf-cores3-parquet-v6.50", "idf-cores3-parquet-v5.99", "idf-waveshare-parquet-v2.44", "idf-other-parquet-v9.9", "idf-cores3-parquet-v6.51-dev")) assertFalse(TripsFirmware.waits(fw), "$fw")
    }
}
