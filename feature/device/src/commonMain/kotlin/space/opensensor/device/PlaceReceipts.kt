package space.opensensor.device

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The encrypted store of the phone, one short text for each sensor. Android encrypts it with a key of the Keystore
 * that never leaves the phone, iOS keeps it in the Keychain of this device only. It is in no backup and goes to no
 * other phone. Each call throws when the store cannot be used, and [read] gives null only when there is no text.
 */
interface PlaceVault {
    suspend fun read(thing: String): String?
    suspend fun write(thing: String, text: String)
    suspend fun remove(thing: String)
}

/**
 * A [vault] whose texts outlive the app, as the Keychain of an iPhone does. What an earlier install left there goes at the
 * first start of a new one. [known] says whether this install was here before, [clear] empties the store and
 * [remember] notes this install. Each of them throws when it fails, and then the store cannot be used, as a text
 * written now would go at the next start.
 */
class VaultOfThisInstall(
    private val vault: PlaceVault,
    private val known: () -> Boolean,
    private val clear: suspend () -> Unit,
    private val remember: () -> Unit,
) : PlaceVault {
    private val once = Mutex()
    private var settled = false

    /** Runs at the start of the app, and before each use in case that one failed. */
    suspend fun settle() = once.withLock {
        if (settled) return@withLock
        if (!known()) {
            clear()
            remember()
        }
        settled = true
    }

    override suspend fun read(thing: String): String? = settle().let { vault.read(thing) }
    override suspend fun write(thing: String, text: String) = settle().let { vault.write(thing, text) }
    override suspend fun remove(thing: String) = settle().let { vault.remove(thing) }
}

/**
 * What this phone keeps of a try to get a place for one sensor. [sent] is set right before the key goes to the
 * board, with what page 11 said then, and tells the first file after it from older ones. [done] once that file went up. The
 * receipt stays all the same, as only it shows later that this phone got the place.
 */
data class PlaceTry(val receipt: PlaceReceipt, val sent: Sent? = null, val done: Boolean = false, val visits: PlaceVisits = PlaceVisits()) {
    /** `last_ok` and the time of the last test. */
    data class Sent(val lastOk: Long?, val testAt: Long?)
}

/**
 * What page 11 said once the sensor was set up for [place] and nothing of the target before was on its way any more. What is later
 * went there, as long as page 8 has the same [gen]. Another phone can set up another store and this one again, and each time `gen` rises.
 */
data class PlaceMark(val place: HostedPlace, val gen: Long, val seen: PlaceTry.Sent)

/**
 * What this phone keeps of a yes to public trips. Trips count [from] then on, in Unix seconds, null while nobody heard it yet and after the
 * yes ended. The answer of the desk always counts more.
 */
data class TripsNote(
    val from: Long? = null,
    /** The page is open and nobody heard yet what the person said there. */
    val page: Boolean = false,
    /** The sensor was on Moving with a yes. */
    val moved: Boolean = false,
    /** The key came by this yes and upload was not on since. So the tap that sets the sensor to Moving turns it on. */
    val turnsOn: Boolean = false,
    /** The person wants a place for a fixed sensor instead, so the card shows that way. The yes still counts until that page brings a key. */
    val fixed: Boolean = false,
    /** There was a time once, also while [from] is empty, as after the page was opened again. That yes can still count at the desk. */
    val known: Boolean = false,
) {
    /** There was a yes with a time, so the card says what the key of a fixed place ends before that page opens. */
    val counted: Boolean get() = from != null || moved || known

    /** The person wants no trips, and there is no time to show. So the card says nothing of them where the other way cannot go. */
    val quiet: Boolean get() = fixed && from == null && !moved
}

/**
 * What this phone keeps of a sensor and the two stores, over the [vault]. One try for each store, and the store that took
 * a file ([used]), which stays when the try is done. Until there is one, the times of the last file and test from
 * before the sensor was set up for a store ([marked]) are in its place.
 */
class PlaceReceipts(private val vault: PlaceVault, private val random: () -> ByteArray) {
    /** One change of a try at a time, so that none takes back another. */
    private val changes = Mutex()

    /** What the store said, [kept] null for no try. */
    class Found(val kept: PlaceTry?)

    /** Null when the store cannot be read. That is not the same as no try, as a second receipt gets no key for a day. */
    suspend fun find(thing: String, place: HostedPlace): Found? = quietly { Found(vault.read(nameOf(thing, place))?.let(::parse)) }

    /**
     * The open try of [thing] at [place], made now when there is none. One that is done opens again with its receipt, never with
     * a new one. It is in the store before this returns. Null when the store fails.
     */
    suspend fun findOrMake(thing: String, place: HostedPlace): PlaceTry? = changes.withLock {
        val found = find(thing, place) ?: return null
        found.kept?.takeIf { !it.done }?.let { return it }
        quietly { PlaceTry(found.kept?.receipt ?: PlaceReceipt.of(random()), visits = found.kept?.visits ?: PlaceVisits()).also { vault.write(nameOf(thing, place), write(it)) } }
    }

    /** False when the store did not take it. */
    suspend fun keep(thing: String, place: HostedPlace, kept: PlaceTry): Boolean = changes.withLock { quietly { vault.write(nameOf(thing, place), write(kept)) } } != null

    /**
     * Changes the try of [thing] at [place] from what the store has right now, as a page and a first file can come at the same moment.
     * What it is then, and null when there is none or the store fails.
     */
    suspend fun change(thing: String, place: HostedPlace, with: (PlaceTry) -> PlaceTry): PlaceTry? = changes.withLock {
        val kept = find(thing, place)?.kept ?: return null
        val next = with(kept)
        if (next == kept) kept else quietly { next.also { vault.write(nameOf(thing, place), write(it)) } }
    }

    /** The first file went up, so the try is done and the visits count anew. */
    suspend fun sentFile(thing: String, place: HostedPlace) = change(thing, place) { it.copy(done = true, visits = it.visits.copy(count = 0)) }

    /** Takes back the visit that [kept] had not yet, as nobody saw its page. */
    suspend fun noVisit(thing: String, place: HostedPlace, kept: PlaceTry) = change(thing, place) { it.copy(visits = if (it.done == kept.done) kept.visits else kept.visits.copy(count = 0)) }

    /** The board has the key of the last visit ([PlaceVisits.got]). */
    suspend fun arrived(thing: String, place: HostedPlace) = change(thing, place) { it.copy(visits = it.visits.copy(got = true)) }

    /** The one store where a try of [thing] is not done yet. Null for none, for both and when the store fails. */
    suspend fun tried(thing: String): HostedPlace? = HostedPlace.entries.filter { find(thing, it)?.kept?.done == false }.singleOrNull()

    /** The store that [thing] belongs to. Null when none is known and when the store fails. */
    suspend fun used(thing: String): HostedPlace? = storeIn(quietly { vault.read(usedName(thing)).orEmpty() })

    private fun storeIn(text: String?): HostedPlace? = HostedPlace.entries.firstOrNull { text == "$FORM ${it.product}" }

    /** False when the store did not take it. */
    suspend fun use(thing: String, place: HostedPlace): Boolean = quietly { vault.write(usedName(thing), "$FORM ${place.product}") } != null

    /**
     * Keeps [mark] until a store is known. That one stays, so this writes nothing over it. False when the vault did not take it.
     */
    suspend fun mark(thing: String, mark: PlaceMark): Boolean = quietly {
        if (storeIn(vault.read(usedName(thing))) == null) vault.write(usedName(thing), "$FORM ${mark.place.product} ${textOf(mark.seen)} ${mark.gen}")
    } != null

    /** The last [mark] of [thing]. Null for none, once a store is known, and when the vault fails. */
    suspend fun marked(thing: String): PlaceMark? = quietly { vault.read(usedName(thing)).orEmpty() }?.split(' ')?.takeIf { it.size == 5 && it[0] == FORM }?.let { parts ->
        val gen = parts[4].toLongOrNull() ?: return@let null
        HostedPlace.entries.firstOrNull { it.product == parts[1] }?.let { PlaceMark(it, gen, sentOf(parts[2], parts[3])) }
    }

    /** The target is another one now, so the [mark] of [thing] says nothing more. A known store stays. */
    suspend fun unmark(thing: String) {
        if (marked(thing) != null) quietly { vault.remove(usedName(thing)) }
    }

    /**
     * What the vault said. [note] is null for a sensor whose page for trips was never opened here. With [left] the person opened it and wants
     * no trips. Nobody heard a time, and there can be a yes all the same, so it stays until a key of a fixed place ends that.
     */
    class Trips(val note: TripsNote?, val left: Boolean)

    /** Null when the vault cannot be read. */
    suspend fun trips(thing: String): Trips? = quietly {
        val parts = vault.read(tripsName(thing)).orEmpty().split(' ')
        val known = parts.size == 3 && parts[0] == FORM
        val left = known && parts[2] == LEFT
        Trips(if (known && !left) TripsNote(parts[1].toLongOrNull(), PAGE in parts[2], MOVED in parts[2], TURNS_ON in parts[2], FIXED in parts[2], KNOWN in parts[2]) else null, left)
    }

    /** False when the vault did not take it. */
    suspend fun keepTrips(thing: String, note: TripsNote): Boolean = quietly {
        val marks = listOfNotNull(PAGE.takeIf { note.page }, MOVED.takeIf { note.moved }, TURNS_ON.takeIf { note.turnsOn }, FIXED.takeIf { note.fixed }, KNOWN.takeIf { note.known }).joinToString("").ifEmpty { NONE }
        vault.write(tripsName(thing), "$FORM ${note.from ?: NONE} $marks")
    } != null

    suspend fun leaveTrips(thing: String): Boolean = quietly { vault.write(tripsName(thing), "$FORM $NONE $LEFT") } != null

    suspend fun dropTrips(thing: String): Boolean = quietly { vault.remove(tripsName(thing)) } != null

    /** The person removed the sensor from the app, or the board has a new ID, so nothing of it stays. False when something may be left. */
    suspend fun forget(thing: String): Boolean = changes.withLock { (HostedPlace.entries.map { nameOf(thing, it) } + usedName(thing) + tripsName(thing)).map { quietly { vault.remove(it) } != null }.all { it } }

    private fun nameOf(thing: String, place: HostedPlace) = if (place == HostedPlace.PRODUCTION) thing else "$thing ${place.product}"

    private fun usedName(thing: String) = "$thing store"

    private fun tripsName(thing: String) = "$thing trips"

    /** An error of a store can hold what it was given, so none goes on. */
    private suspend fun <T : Any> quietly(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun write(kept: PlaceTry): String = listOfNotNull(FORM, kept.receipt.text, kept.visits.takeIf { it != PlaceVisits() }?.let(::textOf), kept.sent?.let(::textOf), DONE.takeIf { kept.done }).joinToString(" ")

    private fun textOf(visits: PlaceVisits): String = "$VISITS${visits.count},${if (visits.got) 1 else 0},${visits.at ?: NONE},${visits.tripsAt ?: NONE}"

    private fun visitsOf(text: String): PlaceVisits = text.removePrefix(VISITS).split(',').let { PlaceVisits(it.getOrNull(2)?.toLongOrNull(), it[0].toIntOrNull() ?: 0, it.getOrNull(1) == "1", it.getOrNull(3)?.toLongOrNull()) }

    private fun textOf(sent: PlaceTry.Sent): String = "${sent.lastOk ?: NONE} ${sent.testAt ?: NONE}"

    private fun sentOf(lastOk: String, testAt: String) = PlaceTry.Sent(lastOk.toLongOrNull(), testAt.toLongOrNull())

    /** Null for a text that no version of the app wrote. */
    private fun parse(text: String): PlaceTry? {
        val (visits, parts) = text.split(' ').partition { it.startsWith(VISITS) }
        if (parts.size !in setOf(2, 4, 5) || parts[0] != FORM || (parts.size == 5 && parts[4] != DONE)) return null
        val receipt = PlaceReceipt.parse(parts[1]) ?: return null
        return PlaceTry(receipt, if (parts.size == 2) null else sentOf(parts[2], parts[3]), done = parts.size == 5, visits = visits.firstOrNull()?.let(::visitsOf) ?: PlaceVisits())
    }

    private companion object {
        const val FORM = "1"
        const val NONE = "-"
        const val DONE = "done"

        /** The marks of a [TripsNote], written one after the other. None of them is in [LEFT]. */
        const val PAGE = "p"
        const val MOVED = "m"
        const val TURNS_ON = "u"
        const val FIXED = "s"
        const val KNOWN = "k"
        const val LEFT = "left"

        /** The start of the part with the visits. No receipt has this character. */
        const val VISITS = "~"
    }
}
