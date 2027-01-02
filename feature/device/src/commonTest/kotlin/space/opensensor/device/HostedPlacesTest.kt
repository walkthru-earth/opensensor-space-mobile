package space.opensensor.device

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import space.opensensor.data.protocol.S3Flavor
import space.opensensor.data.protocol.S3Style
import space.opensensor.data.protocol.UploadDraft
import space.opensensor.data.protocol.UploadKind
import space.opensensor.net.HttpJsonAnswer
import space.opensensor.net.HttpJsonEngine
import space.opensensor.net.HttpTransportException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val THING = "123e4567-e89b-12d3-a456-426614174000"
private const val RECEIPT = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8"
private const val SECRET = "example-key-of-the-desk"
private val receipt = PlaceReceipt.of(ByteArray(32) { it.toByte() })

/** The places, the receipt, the link and the answers of docs/desk.md in walkthru-earth/opensensor-registry. */
class HostedPlacesTest {
    @Test
    fun thePlacesAreThoseOfTheContract() {
        fun place(endpoint: String, prefix: String, hostUrl: String, sourceUrl: String) = UploadDraft(
            UploadKind.S3, S3Flavor.GENERIC, endpoint = endpoint, publicEndpoint = "https://data.source.coop", region = "us-west-2", bucket = "walkthru-earth",
            style = S3Style.PATH, prefix = prefix, hostName = "Source Cooperative", hostUrl = hostUrl, sourceUrl = sourceUrl,
        )
        assertEquals(
            place("https://upload.opensensor.space", "opensensor-space/dev", "https://source.coop/walkthru-earth/opensensor-space", "https://registry.opensensor.space/#$THING"),
            HostedPlace.PRODUCTION.draft(THING),
        )
        assertEquals(
            place("https://upload-dev.opensensor.space", "opensensor-space-dev/dev", "https://source.coop/walkthru-earth/opensensor-space-dev", "https://github.com/walkthru-earth/opensensor-registry/blob/main/docs/environments.md"),
            HostedPlace.DEVELOPMENT.draft(THING),
        )
        assertEquals(listOf("https://place.opensensor.space", "https://place-dev.opensensor.space"), HostedPlace.entries.map { it.desk })
        assertEquals(HostedPlace.PRODUCTION.draft(THING), UploadPreset.hostedDraft(THING), "the typed key goes to the same place")
        assertTrue(HostedPlace.entries.all { UploadPreset.atWalkthru(it.draft(THING)) && UploadPreset.atGateway(it.draft(THING)) })
    }

    @Test
    fun theReceiptAndTheLinkAreThoseOfTheContract() {
        assertEquals(RECEIPT, receipt.text)
        assertEquals(
            "https://place.opensensor.space/ar-EG/#proof=bb8df6b0d537e83c96c590e49413eb1399215ddb9cf6f2ac17e43e4bf9217ab3&end=4000&lang=ar-EG",
            HostedPlace.PRODUCTION.page(THING, receipt, PlaceLanguage.ARABIC),
        )
        val english = HostedPlace.DEVELOPMENT.page(THING, receipt, PlaceLanguage.ENGLISH)
        assertTrue(english.startsWith("https://place-dev.opensensor.space/#proof=") && english.endsWith("&end=4000&lang=en"))
        assertFalse(THING in english || RECEIPT in english)
        assertEquals(
            "https://place-dev.opensensor.space/ar-EG/moving/#proof=bb8df6b0d537e83c96c590e49413eb1399215ddb9cf6f2ac17e43e4bf9217ab3&end=4000&lang=ar-EG",
            HostedPlace.DEVELOPMENT.page(THING, receipt, PlaceLanguage.ARABIC, trips = true),
        )
        assertEquals(listOf(HostedPlace.DEVELOPMENT), HostedPlace.entries.filter { it.takesTrips })
        assertFailsWith<IllegalArgumentException> { PlaceReceipt.of(ByteArray(31)) }
        assertNull(PlaceReceipt.parse("$RECEIPT="))
    }

    @Test
    fun nothingPrintsAReceiptOrAKey() {
        val key = PlaceKey(SECRET)
        val draft = HostedPlace.PRODUCTION.draft(THING).copy(secret = SECRET)
        for (text in listOf("$receipt", "${PlaceTry(receipt)}", "$key", "${DeskAnswer.Given(key)}", "$draft", "${HostedPlaceState(PlaceStep.PAGE, "4000")}")) {
            assertFalse(RECEIPT in text || SECRET in text || THING in text, text)
        }
    }

    private class Engine(var answer: suspend () -> HttpJsonAnswer) : HttpJsonEngine {
        val sent = mutableListOf<Pair<String, String?>>()

        override suspend fun send(url: String, json: String?): HttpJsonAnswer {
            sent += url to json
            return answer()
        }
    }

    @Test
    fun theDeskIsAskedForItsStateWithNothingInTheRequest() = runTest {
        val engine = Engine { HttpJsonAnswer(200, """{"state":"open"}""") }
        val desk = PlaceDesk(HostedPlace.PRODUCTION, engine)
        assertEquals(DeskState.OPEN, desk.says().state)
        assertEquals(listOf<Pair<String, String?>>("https://place.opensensor.space/v1/state" to null), engine.sent)
        for ((status, body, state) in listOf(
            Triple(200, """{"state":"full"}""", DeskState.FULL),
            Triple(200, """{"state":"closed"}""", DeskState.CLOSED),
            Triple(200, """{"state":"other"}""", DeskState.UNKNOWN),
            Triple(200, "{}", DeskState.UNKNOWN),
            Triple(503, """{"state":"open"}""", DeskState.UNKNOWN),
            Triple(200, "<html>", DeskState.UNKNOWN),
            Triple(200, "[]", DeskState.UNKNOWN),
            Triple(503, """{"error":"again"}""", DeskState.UNKNOWN),
        )) {
            engine.answer = { HttpJsonAnswer(status, body) }
            assertEquals(state, desk.says().state, body)
        }
        engine.answer = { throw HttpTransportException("down") }
        assertEquals(DeskState.UNKNOWN, desk.says().state)
    }

    @Test
    fun eachAnswerMeansWhatTheContractSays() = runTest {
        val engine = Engine { HttpJsonAnswer(200, """{"secret":"$SECRET"}""") }
        val desk = PlaceDesk(HostedPlace.DEVELOPMENT, engine)
        assertEquals(SECRET, assertIs<DeskAnswer.Given<PlaceKey>>(desk.key(THING, receipt)).value.text)
        assertEquals(listOf<Pair<String, String?>>("https://place-dev.opensensor.space/v1/key" to """{"thing":"$THING","receipt":"$RECEIPT"}"""), engine.sent)
        for ((field, place) in listOf("" to null, ""","for":"fixed"""" to KeyFor.FIXED, ""","for":"trips"""" to KeyFor.TRIPS, ""","for":"Trips"""" to null, ""","for":"boat"""" to null, ""","for":1""" to null, ""","for":null""" to null)) {
            engine.answer = { HttpJsonAnswer(200, """{"secret":"$SECRET"$field}""") }
            val key = assertIs<DeskAnswer.Given<PlaceKey>>(desk.key(THING, receipt)).value
            assertEquals(SECRET to place, key.text to key.of, field)
        }
        for ((status, body, answer) in listOf(
            Triple(403, """{"error":"refused"}""", DeskAnswer.Refused), Triple(400, """{"error":"input"}""", DeskAnswer.Wrong),
            Triple(429, """{"error":"slow"}""", DeskAnswer.Slow), Triple(503, """{"error":"again"}""", DeskAnswer.None),
            // A page of Cloudflare or of a hotel, and answers that no version of the contract has.
            Triple(403, "<html>", DeskAnswer.None), Triple(403, """{"error":"origin"}""", DeskAnswer.None), Triple(429, "error code: 1015", DeskAnswer.None),
            Triple(200, "{}", DeskAnswer.None), Triple(200, """{"secret":""}""", DeskAnswer.None), Triple(200, """{"secret":12345678}""", DeskAnswer.None),
            Triple(200, """{"secret":"with a\nline"}""", DeskAnswer.None), Triple(302, "{}", DeskAnswer.None),
        )) {
            engine.answer = { HttpJsonAnswer(status, body) }
            assertEquals(answer, desk.key(THING, receipt), "$status $body")
        }
        engine.answer = { throw IllegalStateException(RECEIPT) }
        assertEquals(DeskAnswer.None, desk.key(THING, receipt))
    }

    @Test
    fun theDeskSaysFromWhenOnTripsCount() = runTest {
        val date = "Sat, 02 Jan 2027 10:05:31 GMT"
        val engine = Engine { HttpJsonAnswer(200, """{"from":"2027-01-02T10:15:00Z"}""", date) }
        val desk = PlaceDesk(HostedPlace.DEVELOPMENT, engine)
        val yes = assertIs<DeskAnswer.Given<TripsYes>>(desk.moving(THING, receipt)).value
        assertEquals(1_798_884_900L to 1_798_884_331L, yes.from to yes.at)
        assertEquals(listOf<Pair<String, String?>>("https://place-dev.opensensor.space/v1/moving" to """{"thing":"$THING","receipt":"$RECEIPT"}"""), engine.sent)
        for (from in listOf("2027-01-02T10:15:00.000Z", "2027-01-02T10:15:00+00:00", "2027-01-02", "2027-13-02T10:15:00Z", "")) {
            engine.answer = { HttpJsonAnswer(200, """{"from":"$from"}""", date) }
            assertEquals(DeskAnswer.None, desk.moving(THING, receipt), from)
        }
        for (clock in listOf(null, "", "2027-01-02T10:05:31Z")) {
            engine.answer = { HttpJsonAnswer(200, """{"from":"2027-01-02T10:15:00Z"}""", clock) }
            assertEquals(DeskAnswer.None, desk.moving(THING, receipt), "$clock")
        }
        engine.answer = { HttpJsonAnswer(403, """{"error":"refused"}""") }
        assertEquals(DeskAnswer.Refused, desk.moving(THING, receipt))
        engine.answer = { HttpJsonAnswer(200, """{"state":"closed","moving":"open"}""") }
        assertEquals(DeskSays(DeskState.CLOSED, DeskState.OPEN), desk.says())
        engine.answer = { HttpJsonAnswer(200, """{"state":"open"}""") }
        assertEquals(DeskSays(DeskState.OPEN, DeskState.UNKNOWN), desk.says())
    }

    @Test
    fun twoRequestsForAKeyNeverRunAtOnce() = runTest {
        var running = 0
        var most = 0
        val desk = PlaceDesk(
            HostedPlace.PRODUCTION,
            Engine {
                most = maxOf(most, ++running)
                yield()
                running--
                HttpJsonAnswer(403, """{"error":"refused"}""")
            },
        )
        List(3) { async(start = CoroutineStart.UNDISPATCHED) { desk.key(THING, receipt) } }.forEach { it.await() }
        assertEquals(1, most)
    }

    @Test
    fun aReceiptIsMadeOnceAndStaysUntilItsSensorIsForgotten() = runTest {
        val vault = MemoryVault()
        var made = 0
        val receipts = PlaceReceipts(vault) { ByteArray(32) { made.toByte() }.also { made++ } }
        assertNull(receipts.find(THING, HostedPlace.PRODUCTION)?.kept)
        val first = receipts.findOrMake(THING, HostedPlace.PRODUCTION)
        assertEquals(first, receipts.findOrMake(THING, HostedPlace.PRODUCTION))
        assertEquals(1, made)
        assertNotEquals(first, receipts.findOrMake(THING.dropLast(1) + "1", HostedPlace.PRODUCTION), "one for each sensor")
        for (sent in listOf(PlaceTry.Sent(null, null), PlaceTry.Sent(5, null), PlaceTry.Sent(null, 6), PlaceTry.Sent(5, 6))) {
            val kept = checkNotNull(first).copy(sent = sent)
            assertTrue(receipts.keep(THING, HostedPlace.PRODUCTION, kept))
            assertEquals(kept, receipts.find(THING, HostedPlace.PRODUCTION)?.kept)
        }
        for (visits in listOf(PlaceVisits(7), PlaceVisits(7, 3, got = true), PlaceVisits(7, 2, tripsAt = 9), PlaceVisits(null, 1, got = true, tripsAt = 9), PlaceVisits(null, 1))) {
            for (kept in listOf(checkNotNull(first).copy(visits = visits), first.copy(sent = PlaceTry.Sent(5, null), visits = visits), first.copy(sent = PlaceTry.Sent(5, 6), done = true, visits = visits))) {
                assertTrue(receipts.keep(THING, HostedPlace.PRODUCTION, kept))
                assertEquals(kept, receipts.find(THING, HostedPlace.PRODUCTION)?.kept)
            }
        }
        val done = checkNotNull(first).copy(sent = PlaceTry.Sent(5, null), done = true)
        assertTrue(receipts.keep(THING, HostedPlace.PRODUCTION, done))
        assertEquals(done, receipts.find(THING, HostedPlace.PRODUCTION)?.kept)
        assertEquals(first, receipts.findOrMake(THING, HostedPlace.PRODUCTION), "a new try with the same receipt")
        assertTrue(receipts.forget(THING))
        assertNull(receipts.find(THING, HostedPlace.PRODUCTION)?.kept)
    }

    @Test
    fun eachStoreHasATryOfItsOwnAndTheStoreStaysWhenATryIsDone() = runTest {
        val vault = MemoryVault()
        var made = 0
        val receipts = PlaceReceipts(vault) { ByteArray(32) { made.toByte() }.also { made++ } }
        assertNull(receipts.tried(THING))
        assertNull(receipts.used(THING))
        val tests = receipts.findOrMake(THING, HostedPlace.DEVELOPMENT)
        assertEquals(HostedPlace.DEVELOPMENT, receipts.tried(THING))
        assertNull(receipts.find(THING, HostedPlace.PRODUCTION)?.kept)
        assertNotEquals(tests, receipts.findOrMake(THING, HostedPlace.PRODUCTION))
        assertNull(receipts.tried(THING), "two tries say nothing")
        for (place in HostedPlace.entries) {
            assertTrue(receipts.use(THING, place))
            assertEquals(place, receipts.used(THING))
        }
        assertTrue(receipts.keep(THING, HostedPlace.DEVELOPMENT, checkNotNull(tests).copy(sent = PlaceTry.Sent(null, null), done = true)))
        assertEquals(HostedPlace.PRODUCTION, receipts.tried(THING))
        assertEquals(HostedPlace.DEVELOPMENT, receipts.used(THING))
        vault.fails = true
        assertNull(receipts.used(THING))
        assertFalse(receipts.use(THING, HostedPlace.PRODUCTION) || receipts.forget(THING))
        vault.fails = false
        receipts.use("another", HostedPlace.PRODUCTION)
        assertTrue(receipts.forget(THING))
        assertEquals(setOf("another store"), vault.texts.keys, "nothing of a sensor that is forgotten stays")
    }

    /** With no address for people the board writes to source.coop itself, and people read there too. */
    @Test
    fun aTargetStraightAtSourceCoopIsKnownByItsProduct() {
        for (place in HostedPlace.entries) {
            for (endpoint in listOf("https://data.source.coop", "https://data.source.coop:443")) {
                assertEquals(place, HostedPlace.of(place.draft(THING).copy(endpoint = endpoint, publicEndpoint = "")))
            }
            assertNull(HostedPlace.of(place.draft(THING).copy(endpoint = "https://example.org", publicEndpoint = "")))
        }
    }

    @Test
    fun whatWentUpBeforeIsKeptUntilAStoreIsKnown() = runTest {
        val vault = MemoryVault()
        val receipts = PlaceReceipts(vault) { ByteArray(32) }
        assertNull(receipts.marked(THING))
        for (place in HostedPlace.entries) {
            for (seen in listOf(PlaceTry.Sent(null, null), PlaceTry.Sent(5, null), PlaceTry.Sent(7, 6))) {
                assertTrue(receipts.mark(THING, PlaceMark(place, 3, seen)))
                assertEquals(PlaceMark(place, 3, seen), receipts.marked(THING))
                assertNull(receipts.used(THING))
            }
        }
        receipts.unmark(THING)
        assertEquals(emptyMap(), vault.texts)
        vault.fails = true
        val mark = PlaceMark(HostedPlace.PRODUCTION, 3, PlaceTry.Sent(8, 8))
        assertFalse(receipts.mark(THING, mark))
        assertNull(receipts.marked(THING))
        vault.fails = false
        receipts.use(THING, HostedPlace.DEVELOPMENT)
        assertTrue(receipts.mark(THING, mark))
        receipts.unmark(THING)
        assertEquals(HostedPlace.DEVELOPMENT, receipts.used(THING), "a known store stays")
        assertNull(receipts.marked(THING))
        assertTrue(receipts.forget(THING))
        assertEquals(emptyMap(), vault.texts)
    }

    /** A second receipt would get no key for a day, so a store that fails once must not lead to one. */
    @Test
    fun aStoreThatFailsMakesNoNewReceipt() = runTest {
        val vault = MemoryVault()
        val receipts = PlaceReceipts(vault) { ByteArray(32) }
        val first = receipts.findOrMake(THING, HostedPlace.PRODUCTION)
        vault.fails = true
        assertNull(receipts.find(THING, HostedPlace.PRODUCTION))
        assertNull(receipts.findOrMake(THING, HostedPlace.PRODUCTION))
        assertFalse(receipts.keep(THING, HostedPlace.PRODUCTION, checkNotNull(first)))
        vault.fails = false
        // Only the read fails, so a careless second receipt could be written.
        vault.readsFail = true
        assertNull(receipts.findOrMake(THING, HostedPlace.PRODUCTION))
        vault.readsFail = false
        assertEquals(first, receipts.findOrMake(THING, HostedPlace.PRODUCTION))
        vault.texts[THING] = "another app"
        assertNull(receipts.find(THING, HostedPlace.PRODUCTION)?.kept)
    }

    /** A page and the first file can come at the same moment, and both stay written. */
    @Test
    fun twoChangesAtOnceDoNotTakeBackEachOther() = runTest {
        val vault = MemoryVault().apply { takesMs = 100 }
        val receipts = PlaceReceipts(vault) { ByteArray(32) }
        val kept = checkNotNull(receipts.findOrMake(THING, HostedPlace.PRODUCTION)).copy(sent = PlaceTry.Sent(null, null), visits = PlaceVisits(7, 2))
        for (fileFirst in listOf(true, false)) {
            assertTrue(receipts.keep(THING, HostedPlace.PRODUCTION, kept))
            val both = listOf<suspend () -> Unit>({ receipts.sentFile(THING, HostedPlace.PRODUCTION) }, { receipts.change(THING, HostedPlace.PRODUCTION) { it.copy(visits = it.visits.copy(at = 9)) } })
            (if (fileFirst) both else both.reversed()).map { launch { it() } }.joinAll()
            assertEquals(kept.copy(done = true, visits = PlaceVisits(9, 0)), receipts.find(THING, HostedPlace.PRODUCTION)?.kept, "$fileFirst")
        }
        // A page that nobody saw takes back its visit alone, and not the file that went up meanwhile.
        assertTrue(receipts.keep(THING, HostedPlace.PRODUCTION, kept.copy(visits = PlaceVisits(9, 3))))
        receipts.sentFile(THING, HostedPlace.PRODUCTION)
        receipts.noVisit(THING, HostedPlace.PRODUCTION, kept)
        assertEquals(kept.copy(done = true, visits = PlaceVisits(7, 0)), receipts.find(THING, HostedPlace.PRODUCTION)?.kept)
        // Nothing comes back after the sensor was removed.
        listOf(launch { receipts.forget(THING) }, launch { receipts.sentFile(THING, HostedPlace.PRODUCTION) }).joinAll()
        assertEquals(emptyMap(), vault.texts)
        assertNull(receipts.change(THING, HostedPlace.PRODUCTION) { it.copy(done = true) })
    }

    /** What an earlier install left goes once, and a receipt of this install never does. */
    @Test
    fun aNewInstallStartsWithNoReceiptOfTheOldOne() = runTest {
        val left = MemoryVault().apply { texts["old"] = "old" }
        var mark = false
        var cleared = 0
        var clears = true
        var marks = true
        fun start() = VaultOfThisInstall(
            left,
            known = { mark },
            clear = { check(clears).also { cleared++; left.texts.clear() } },
            remember = { check(marks).also { mark = true } },
        )
        // A store that cannot be emptied or marked takes nothing, as the next start would delete it.
        clears = false
        assertFailsWith<IllegalStateException> { start().write("new", "text") }
        clears = true
        marks = false
        assertFailsWith<IllegalStateException> { start().read("old") }
        assertEquals(emptyMap(), left.texts)
        marks = true
        cleared = 0
        val first = start()
        first.settle()
        first.write("new", "text")
        assertEquals("text", first.read("new"))
        val second = start()
        second.settle()
        assertEquals("text", second.read("new"), "the next start of the same install")
        second.remove("new")
        assertEquals(emptyMap(), left.texts)
        assertEquals(1, cleared)
    }
}

/** The encrypted store of a phone. Its errors hold what a careless one could print. */
internal class MemoryVault : PlaceVault {
    val texts = mutableMapOf<String, String>()
    var fails = false
    var readsFail = false

    /** How long each call takes. */
    var takesMs = 0L

    private fun check(thing: String) = check(!fails) { "$thing ${texts[thing]}" }

    override suspend fun read(thing: String): String? {
        check(thing)
        check(!readsFail)
        return texts[thing].also { delay(takesMs) }
    }

    override suspend fun write(thing: String, text: String) {
        check(thing)
        delay(takesMs)
        texts[thing] = text
    }

    override suspend fun remove(thing: String) = check(thing).also { texts.remove(thing) }
}
