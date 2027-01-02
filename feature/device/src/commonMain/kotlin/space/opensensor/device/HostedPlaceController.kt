package space.opensensor.device

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import space.opensensor.data.protocol.UploadError
import space.opensensor.data.protocol.UploadStatus
import space.opensensor.data.protocol.UploadTarget
import space.opensensor.data.protocol.UploadTestResult

/** What [HostedPlaceController] needs of the phone. Without it the app has no button and asks the desk nothing. */
class HostedPlacePorts(
    /** One for each store. Only the one of the chosen store is asked. */
    desks: List<PlaceDesk>,
    val receipts: PlaceReceipts,
    /** "Show public sensors", which turns off every request of the app to the internet, so these too. */
    val allowed: Flow<Boolean>,
    /** Also offers public trips of a moving sensor ([OFFERS_TRIPS]). */
    val trips: Boolean = false,
) {
    private val desks = desks.associateBy { it.place }

    fun desk(place: HostedPlace): PlaceDesk = desks.getValue(place)
}

/** Where a person is on the way to a place. Each one that waits for the person has one next tap. */
enum class PlaceStep {
    /** The desk is open. The tap opens its page ([HostedPlaceController.openPage]). */
    OFFER,

    /** The places of today are given. */
    FULL,

    /** The store for tests is chosen, and its desk is closed or not set up. At the public network the card says nothing then. */
    TESTS_CLOSED,

    /** The page was opened. The app asks for the key when the person comes back, or by [HostedPlaceController.goOn]. */
    PAGE,

    /** A request for the key runs. */
    ASKING,

    /** No answer. The next request goes by itself after a pause, or at once by [HostedPlaceController.goOn]. */
    WAITING,

    /** Too many requests from this network. As [WAITING], after a minute. */
    SLOW,

    /** No answer, or too many requests, after several tries. */
    NO_ANSWER,

    /** The desk gave no key and does not say why. The same page can be opened again in the hour of its visit ([PlaceVisits]). */
    REFUSED,

    /** That hour is over, or the key ended before the first file. The page comes back a day after the visit began. */
    LATER,

    /** As [LATER], and the page could open again by now, but the desk is closed or gives no answer. */
    PAGE_CLOSED,

    /** The desk does not take what the app sent. */
    FAULT,

    /** The key goes to the board. */
    SENDING,

    /** The link carries no key, or ended. The app keeps the key it has in memory and goes on by [HostedPlaceController.goOn]. */
    NEEDS_BLUETOOTH,

    /** The pairing mode is `none`, so nobody may send a key. */
    NEEDS_PAIRING,

    /** The sensor is busy or did not confirm. As [NEEDS_BLUETOOTH]. */
    SENSOR_BUSY,

    /** A test on the sensor waits or runs. As [NEEDS_BLUETOOTH]. */
    TEST_WAITS,

    /** The sensor refused the settings, so the key is gone. The page can be opened again. */
    NOT_TAKEN,

    /** The sensor is not set to Fixed with a place any more, or has a store of its own by now. */
    NOT_FOR_THIS,

    /** The phone could not keep or read the receipt, so no page was opened. */
    NO_STORE,

    /** The phone could not open the page. */
    NO_BROWSER,

    /** The key has ended after the first file, so only a maintainer has another one. */
    ENDED,

    /** The key has ended before the first file. The tap opens the page for the next one. */
    KEY_ENDED,

    /** The board lost its place after a file was sent there. The desk has no second key for it, only a maintainer has. */
    NEEDS_NEW_KEY,

    /** The sensor has its place and its upload is on. */
    ON,

    // The rest is for trips alone ([TripsController]).

    /** The firmware does not wait for the day that the store names. */
    NEEDS_UPDATE,

    /** The sensor has its place and this phone has no receipt for it, so nobody can ask for its trips here. */
    OTHER_PHONE,

    /** The clock of this phone is off, so it may not set the one of the sensor. */
    CLOCK_WRONG,

    /** There is a yes. After its time and the wait the person sets the sensor to Moving ([TripsState.readyAt]). */
    TRIPS_AGREED,

    /** The sensor is set to Moving. */
    TRIPS_SETTING,

    /** The sensor is on Moving, there is a yes and upload is on. */
    TRIPS_ON,

    /** The same with upload off, so nothing goes up. A tap turns it on. */
    TRIPS_OFF,

    /** The sensor is on Fixed again. Trips that wait on its card still go up. */
    TRIPS_FIXED,

    /** The desk says that there is no yes any more. */
    TRIPS_ENDED,

    /** The gateway gives errors of its own, as it does while a maintainer holds the sensor. It goes on by itself. */
    TRIPS_HELD,

    ;

    /** A key may be on its way, or is here and not on the board yet. The store stays the same until that is known. */
    val holdsStore: Boolean get() = this in setOf(ASKING, WAITING, SLOW, NO_ANSWER, SENDING, NEEDS_BLUETOOTH, NEEDS_PAIRING, SENSOR_BUSY, TEST_WAITS, TRIPS_SETTING)

    /** Only [TripsController] has this one. */
    val tripsAlone: Boolean get() = this >= NEEDS_UPDATE

    /** A person is on this way, so the other one is not offered beside it. */
    val underWay: Boolean get() = holdsStore || this in setOf(PAGE, REFUSED, NOT_TAKEN, NO_BROWSER, NO_STORE, CLOCK_WRONG)
}

/**
 * What the card shows of [step]. [end] are the characters that the page shows too. [open] says that this sensor could have a
 * place, also while there is no step. [visitAt] is when the page was last opened, in Unix seconds, and [often] says that it was opened
 * often with no file yet. [endsTrips] says that there is or can be a yes to public trips, which ends with the key of this way, and
 * [leadsBack] that the person came from there by a tap and can go back. [shut] is why the desk offers nothing now, no answer or closed,
 * and null before it was asked. [allowed] is the switch for the internet. It holds no receipt, link or key.
 */
data class HostedPlaceState(val step: PlaceStep? = null, val end: String = "", val open: Boolean = false, val visitAt: Long? = null, val often: Boolean = false, val endsTrips: Boolean = false, val leadsBack: Boolean = false, val shut: DeskState? = null, val allowed: Boolean = true) {
    /** [step] as it is at [nowS]. The same page is offered for an hour only. */
    fun stepAt(nowS: Long): PlaceStep? = step?.shownAt(nowS, visitAt)

    /** From when on the page is offered again. */
    val laterAt: Long? get() = visitAt?.plus(PlaceVisits.DAY_S)
}

/** The steps that offer the page of the visit that runs. */
private val SAME_VISIT = setOf(PlaceStep.PAGE, PlaceStep.REFUSED, PlaceStep.NOT_TAKEN, PlaceStep.NO_ANSWER)

/** As [at], for the card. With no answer after the next visit is due it stays at that, as the time that it would name is over. */
internal fun PlaceStep.shownAt(nowS: Long, visitAt: Long?): PlaceStep = if (this == PlaceStep.NO_ANSWER && visitAt != null && nowS - visitAt >= PlaceVisits.DAY_S) this else at(nowS, visitAt)

internal fun PlaceStep.at(nowS: Long, visitAt: Long?): PlaceStep = if (this in SAME_VISIT && visitAt != null && nowS - visitAt >= PlaceVisits.HOUR_S) PlaceStep.LATER else this

/** How [DeviceUploadController.givePlace] ended. */
internal enum class PlaceGiven {
    /** Nothing was sent, or nobody knows what the board has. The same key can go again. */
    NOT_NOW,
    TEST_WAITS,
    NEEDS_BLUETOOTH,
    NEEDS_PAIRING,
    NOT_FOR_THIS,
    REFUSED,

    /** The board has the place, and the card asks its normal question or says why upload is off. */
    ON_BOARD,
    ON,
}

/** Where the person is after that. Null when the board has the place. */
internal val PlaceGiven.step: PlaceStep? get() = when (this) {
    PlaceGiven.NOT_NOW -> PlaceStep.SENSOR_BUSY
    PlaceGiven.TEST_WAITS -> PlaceStep.TEST_WAITS
    PlaceGiven.NEEDS_BLUETOOTH -> PlaceStep.NEEDS_BLUETOOTH
    PlaceGiven.NEEDS_PAIRING -> PlaceStep.NEEDS_PAIRING
    PlaceGiven.NOT_FOR_THIS -> PlaceStep.NOT_FOR_THIS
    PlaceGiven.REFUSED -> PlaceStep.NOT_TAKEN
    PlaceGiven.ON_BOARD, PlaceGiven.ON -> null
}

/** The gateway says that the key of the board has ended. */
internal val UploadStatus.keyEnded: Boolean get() = err == UploadError.AUTH && code == HostedPlaceController.KEY_ENDED

internal fun DeviceConfigUiState.carriesTo(thing: String): Boolean = ready && uploadSecretsAllowed && snapshot.info?.thing == thing

/** Asks the desk until it says something. Null when that is not what was asked for, and then [step] got what it is, [refused] for a no. */
internal suspend fun <T : Any> askPatiently(step: (PlaceStep?) -> Unit, refused: suspend () -> PlaceStep? = { PlaceStep.REFUSED }, ask: suspend () -> DeskAnswer<T>): T? {
    for (pause in HostedPlaceController.PAUSES_S + null) {
        step(PlaceStep.ASKING)
        val (next, wait) = when (val answer = ask()) {
            is DeskAnswer.Given -> return answer.value
            DeskAnswer.Refused -> refused() to null
            DeskAnswer.Wrong -> PlaceStep.FAULT to null
            DeskAnswer.Slow -> if (pause == null) PlaceStep.NO_ANSWER to null else PlaceStep.SLOW to maxOf(pause, HostedPlaceController.SLOW_S)
            DeskAnswer.None -> if (pause == null) PlaceStep.NO_ANSWER to null else PlaceStep.WAITING to pause
        }
        step(next)
        delay((wait ?: return null) * 1_000)
    }
    return null
}

/**
 * The way from a new sensor to a place at the store of Walkthru.Earth, with nothing typed. It follows "What the app
 * does" in docs/desk.md of walkthru-earth/opensensor-registry, which also says what each answer means.
 *
 * The receipt is in [HostedPlacePorts.receipts] before the page opens, so the app can be killed at any moment and the
 * person goes on with the same one. The key is in [held] alone, from the answer until the board has it. None of them,
 * no link and no text of an answer is in [state], in a message or in an exception.
 */
internal class HostedPlaceController(
    private val scope: CoroutineScope,
    private val ports: HostedPlacePorts,
    private val look: DeskLook,
    /** The state of the card as it is drawn, and the one that holds right now. */
    private val drawn: Flow<DeviceConfigUiState>,
    private val now: () -> DeviceConfigUiState,
    private val upload: DeviceUploadController,
    private val stores: StoreKeeper,
    private val nowEpochS: () -> Long,
    /** Opens the normal question of the upload card. */
    private val ask: (UploadQuestion) -> Unit,
    /** Where the steps go. Only this class writes it. */
    private val state: MutableStateFlow<HostedPlaceState>,
) {

    /** [checked] says that this key is for a fixed sensor ([cameByFixedYes]). Until then no board gets it. */
    private class Held(val thing: String, val key: PlaceKey, val checked: Boolean)

    /** A sensor that could have a place, and the store it is for. */
    private data class Want(val thing: String, val place: HostedPlace)

    private var held: Held? = null

    /** The sensor that [state] and [held] are about. It stays while the link is gone. */
    private var of: String? = null

    /** The store of the way that is under way. It changes only between two ways. */
    private var at = HostedPlace.PRODUCTION

    /** The one request or write that runs, or the pause before the next. */
    private var job: Job? = null

    private val shown = MutableStateFlow(false)

    /** The last answer of a desk about itself, asked for once each time the card opens and once for each visit that comes due. */
    private var said: DeskSaid? = null

    /** The sensor and store whose first file need no watch, as this phone has no try there that reached the board. */
    private var unwatched: Want? = null

    /** The app left the front while the page was open. */
    private var pageLeft = false

    init {
        scope.launch {
            drawn.map { it.snapshot.info?.thing }.distinctUntilChanged().collect { thing -> if (thing != null && thing != of) start(thing) }
        }
        scope.launch {
            combine(shown, drawn.map(::candidate).distinctUntilChanged(), ports.allowed) { shown, want, allowed -> want.takeIf { shown && allowed } }
                .distinctUntilChanged().collectLatest { want ->
                    state.value = state.value.copy(open = want != null)
                    if (want == null) return@collectLatest
                    look(want)
                    // While the card stays open the page comes back by itself when it is due, also for a visit that began since.
                    state.map { it.visitAt }.atEachTurn(nowEpochS) {
                        job?.join()
                        look(want)
                    }
                }
        }
        scope.launch { drawn.map(::given).distinctUntilChanged().collect { if (it) leave() } }
        scope.launch {
            ports.allowed.distinctUntilChanged().collect {
                state.value = state.value.copy(allowed = it)
                if (!it) stop()
            }
        }
        scope.launch {
            drawn.map { it.snapshot.info?.thing to it.upload }.distinctUntilChanged().collect { (thing, upload) -> if (thing != null) settle(thing, upload) }
        }
    }

    /** The upload card came on the screen or left it. */
    fun show(shown: Boolean) {
        // Also at the start, as a question that was under way can end after the card closed.
        if (shown != this.shown.value) {
            said = null
            state.value = state.value.copy(shut = null)
        }
        this.shown.value = shown
        if (!shown && state.value.step in ENDS) step(null)
    }

    /** Another sensor. Nothing of the last one goes to it. */
    private fun start(thing: String) {
        job?.cancel()
        job = null
        held = null
        pageLeft = false
        said = null
        of = thing
        state.value = HostedPlaceState(end = HostedPlace.endOf(thing), open = state.value.open, allowed = state.value.allowed)
    }

    /** The person chose the other store. What was under way at the last one is over, and the card asks the desk of the new one. */
    fun storeChanges() {
        job?.cancel()
        job = null
        held = null
        pageLeft = false
        state.value = state.value.copy(step = null, endsTrips = false, leadsBack = false, shut = null)
    }

    /** The person turned the requests to the internet off. A key that is here and [Held.checked] needs none. */
    private fun stop() {
        if (held?.checked == true) return
        job?.cancel()
        job = null
        step(null)
    }

    /** The board was read and takes no place now, so the card shows what it holds. What runs says by itself how it ends. */
    private fun leave() {
        if (job?.isActive == true || state.value.step in ENDS) return
        held = null
        step(null)
    }

    private fun step(step: PlaceStep?) {
        state.value = state.value.copy(step = step)
    }

    private fun step(step: PlaceStep?, visits: PlaceVisits) {
        state.value = state.value.copy(step = step, visitAt = visits.at, often = visits.often)
    }

    private fun waits(): Boolean = job?.isActive == true || state.value.let { it.step?.at(nowEpochS(), it.visitAt) } !in LOOKS

    /** The sensor that could have a place now, or null. An own store that lost its keys is still an own store. */
    private fun candidate(s: DeviceConfigUiState): Want? {
        val target = s.upload.stored ?: return null
        if (s.upload.supported != true || !s.location.fixedInPlace || target.publicEndpoint == null) return null
        val free = !target.hasTarget || (ours(s) && (target.complete != true || ended(s.upload.status)))
        return s.snapshot.info?.thing?.takeIf { free && UUID.matches(it) && s.stores.loaded && s.stores.thing == it }?.let { Want(it, s.store) }
    }

    /** The board was read in full and is no [candidate]. A link that is gone says nothing about it. */
    private fun given(s: DeviceConfigUiState): Boolean = s.ready && s.stores.loaded && s.snapshot.info?.thing != null && s.upload.stored != null && !s.upload.working && s.location.page != null && candidate(s) == null

    /** The board holds the settings of a place. */
    private fun ours(s: DeviceConfigUiState): Boolean = s.snapshot.info?.thing?.let { placeOf(it, s.upload.stored) } != null

    /** The store whose settings for [thing] the board holds. */
    private fun placeOf(thing: String, stored: UploadTarget?): HostedPlace? = HostedPlace.of(stored)?.takeIf { stored?.holds(it.draft(thing)) == true }

    private fun ended(status: UploadStatus?): Boolean = status?.keyEnded == true

    /** Asks once whether the desk is open. A step that is under way stays. */
    private suspend fun look(want: Want) {
        if (waits()) return
        val (thing, place) = want
        at = place
        // Without its receipt a try cannot go on, and a new receipt gets no key for a day.
        val kept = (ports.receipts.find(thing, place) ?: return shut(DeskState.UNKNOWN)).kept
        // The same receipt is for the way to trips there, and that one goes on by itself, but for a person who wants this one instead.
        val trips = if (tripsAt(place)) ports.receipts.trips(thing) ?: return shut(DeskState.UNKNOWN) else null
        val note = trips?.note
        // After Not now there can be a yes whose time nobody heard.
        val ends = (note?.fixed == true || trips?.left == true) && kept?.done != true
        state.value = state.value.copy(endsTrips = ends, leadsBack = ends && note != null)
        if (note != null && !note.fixed) return step(null)
        // After the first file the desk has no other key for the receipt, and a phone with none got no place.
        if (kept?.done == true || (kept == null && ended())) return step(if (ended()) PlaceStep.ENDED else PlaceStep.NEEDS_NEW_KEY)
        val step = page(place, kept?.visits ?: PlaceVisits(), refused = false)
        if (of == thing && !waits()) step(step, kept?.visits ?: PlaceVisits())
    }

    private fun ended(): Boolean = ended(upload.state.value.status)

    /** What the page says while the desk offers nothing, as it has no step then. */
    private fun shut(why: DeskState?) {
        state.value = state.value.copy(shut = why)
    }

    /** The desk of [place] has a yes to trips too, and its key for a fixed sensor ends that one. */
    private fun tripsAt(place: HostedPlace): Boolean = ports.trips && place.takesTrips

    private suspend fun stateOf(place: HostedPlace, visits: PlaceVisits): DeskState =
        (said?.takeIf { it.holds(place, visits.at, nowEpochS()) } ?: DeskSaid(place, look.of(place).state, nowEpochS()).also { said = it }).state.also { says -> shut(says.takeIf { it == DeskState.CLOSED || it == DeskState.UNKNOWN }) }

    /**
     * What the card says while the board needs a key. Somebody who said yes already gets it whatever the desk says about itself, so the desk is
     * asked only when a visit is due. [refused] says that it gave none just now.
     */
    private suspend fun page(place: HostedPlace, visits: PlaceVisits, refused: Boolean): PlaceStep? = when (visits.now(nowEpochS(), ended())) {
        PageTime.OPEN -> if (refused) PlaceStep.REFUSED else PlaceStep.PAGE
        PageTime.WAITS -> PlaceStep.LATER
        PageTime.DUE -> when (stateOf(place, visits)) {
            DeskState.OPEN -> if (ended()) PlaceStep.KEY_ENDED else PlaceStep.OFFER
            DeskState.FULL -> PlaceStep.FULL
            DeskState.CLOSED, DeskState.UNKNOWN -> if (ended() || visits.at != null) PlaceStep.PAGE_CLOSED else PlaceStep.TESTS_CLOSED.takeIf { place == HostedPlace.DEVELOPMENT }
        }
    }

    /** The board says that it is on Moving or has no place. */
    private suspend fun notFixed(): Boolean = drawn.first().location.let { it.page != null && !it.fixedInPlace }

    /** Nothing runs, so the person can leave this way. */
    val rests: Boolean get() = job?.isActive != true

    /** The way to trips is not wanted any more, so this one may be offered again. */
    suspend fun again() {
        if (shown.value && ports.allowed.first()) drawn.first().let(::candidate)?.let { look(it) }
    }

    /**
     * Opens the page where the person says yes, in the browser of the phone. [open] gets the link and gives false when no app
     * took it. It must not keep, show or log the link. The receipt is in the store before.
     */
    fun openPage(language: PlaceLanguage, open: (link: String) -> Boolean) {
        val thing = of ?: return
        val place = at
        if (job?.isActive == true && state.value.step !in PAUSES) return
        job?.cancel()
        // A key that the board did not take ends with the next yes.
        held = null
        job = scope.launch {
            if (notFixed()) return@launch step(PlaceStep.NOT_FOR_THIS)
            val found = ports.receipts.find(thing, place) ?: return@launch step(PlaceStep.NO_STORE)
            if (found.kept?.done == true) return@launch step(if (ended()) PlaceStep.ENDED else PlaceStep.NEEDS_NEW_KEY)
            val note = if (tripsAt(place)) (ports.receipts.trips(thing) ?: return@launch step(PlaceStep.NO_STORE)).note else null
            // This page can end that yes, so it opens only after the tap that says so.
            if (note?.counted == true && !note.fixed) return@launch step(null)
            val kept = found.kept ?: ports.receipts.findOrMake(thing, place) ?: return@launch step(PlaceStep.NO_STORE)
            if (kept.visits.now(nowEpochS(), ended()) == PageTime.WAITS) return@launch step(PlaceStep.LATER, kept.visits)
            val next = ports.receipts.change(thing, place) { if (it.done) it else it.copy(visits = it.visits.opened(nowEpochS())) } ?: return@launch step(PlaceStep.NO_STORE)
            if (next.done) return@launch step(if (ended()) PlaceStep.ENDED else PlaceStep.NEEDS_NEW_KEY)
            if (note != null && !note.fixed) ports.receipts.leaveTrips(thing)
            step(PlaceStep.PAGE, next.visits)
            val opened = try {
                open(place.page(thing, kept.receipt, language))
            } catch (_: Exception) {
                // The message of the phone can hold the link.
                false
            }
            if (opened) return@launch
            // Nobody saw the page, so this was no visit.
            ports.receipts.noVisit(thing, place, kept)
            step(PlaceStep.NO_BROWSER, kept.visits)
        }
    }

    /** The app is in front again. After the page it asks for the key by itself. */
    fun cameBack() {
        if (state.value.step == PlaceStep.PAGE && pageLeft) goOn()
    }

    /** The app left the front, as the browser does when the page opens. */
    fun wentAway() {
        pageLeft = state.value.step == PlaceStep.PAGE
    }

    /** Asks for the key, or gives the board the one that is here. Never two at a time. */
    fun goOn() {
        val thing = of ?: return
        val place = at
        if (job?.isActive == true && state.value.step !in PAUSES) return
        job?.cancel()
        pageLeft = false
        job = scope.launch {
            step(PlaceStep.ASKING)
            // First, as the desk gives the key once and the board takes it over paired Bluetooth only. A phone that was in
            // the browser may need a moment for its link.
            withTimeoutOrNull(LINK_WAIT_MS) { drawn.first { it.carriesTo(thing) && it.upload.stored != null && it.location.page != null } }
            val link = now()
            if (!link.carriesTo(thing)) return@launch step(if (link.ready && link.overBle && link.snapshot.config != null) PlaceStep.NEEDS_PAIRING else PlaceStep.NEEDS_BLUETOOTH)
            // The board would not take the key, and the key would end a yes to trips all the same.
            if (held?.checked != true && notFixed()) return@launch step(PlaceStep.NOT_FOR_THIS)
            // Another phone can have set up the other store meanwhile, and a key would make a place in this one.
            val other = stores.of(thing).used ?: HostedPlace.of(upload.state.value.stored?.takeIf { it.complete == true })
            if (other != null && other != place) return@launch step(PlaceStep.NOT_FOR_THIS)
            val key = held?.takeIf { it.thing == thing } ?: keyOf(thing, place) ?: return@launch
            if (key.checked || cameByFixedYes(key, place)) give(key, place)
        }
    }

    /** Asks the desk until it says something. Null when that is no key, and then [state] says what. */
    private suspend fun keyOf(thing: String, place: HostedPlace): Held? {
        if (!ports.allowed.first()) {
            step(null)
            return null
        }
        val found = ports.receipts.find(thing, place)
        val kept = found?.kept
        if (found == null) {
            step(PlaceStep.NO_STORE)
            return null
        }
        if (kept == null) {
            step(PlaceStep.OFFER)
            return null
        }
        return askPatiently(::step, refused = { page(place, kept.visits, refused = true) }) { ports.desk(place).key(thing, kept.receipt) }?.let { key ->
            val sure = key.of == KeyFor.FIXED || (key.of == null && !tripsAt(place))
            Held(thing, key, checked = sure).also { held = it }.also { if (key.of == KeyFor.FIXED) tripsEnded(thing, place) }
        }
    }

    /** The desk ended a yes to trips with the key of this way. */
    private suspend fun tripsEnded(thing: String, place: HostedPlace) {
        if (tripsAt(place)) ports.receipts.dropTrips(thing)
        state.value = state.value.copy(endsTrips = false, leadsBack = false)
    }

    /**
     * The desk gives a key for the last yes, on whichever page that was. By the page for trips no board gets it, as upload would come on and trips
     * that wait on the card would become public, and the person still has to say yes on the page of this way. [PlaceKey.of] says which it was. A desk
     * that does not say it is asked for the time of the yes to trips, as it has none after a yes for a fixed sensor. With no answer the key waits in [held].
     */
    private suspend fun cameByFixedYes(key: Held, place: HostedPlace): Boolean {
        val thing = key.thing
        val said = key.key.of == KeyFor.TRIPS
        if (said) held = null
        if (!said && !ports.allowed.first()) {
            step(null)
            return false
        }
        val kept = ports.receipts.find(thing, place)?.kept
        val trips = ports.receipts.trips(thing)
        if (kept == null || trips == null) {
            step(PlaceStep.NO_STORE)
            return false
        }
        var ended = false
        val refused = suspend {
            ended = true
            PlaceStep.SENDING
        }
        val yes = if (said) null else askPatiently(::step, refused) { ports.desk(place).moving(thing, kept.receipt) }
        if (ended) {
            tripsEnded(thing, place)
            held = Held(thing, key.key, checked = true)
            return true
        }
        if (!said && yes == null) return false
        held = null
        if (tripsAt(place)) {
            val note = trips.note ?: TripsNote()
            ports.receipts.keepTrips(thing, note.copy(from = yes?.from ?: note.from, page = false, fixed = true, known = true))
            state.value = state.value.copy(endsTrips = true, leadsBack = true)
        }
        step(page(place, kept.visits, refused = true))
        return false
    }

    private suspend fun give(key: Held, place: HostedPlace) {
        step(PlaceStep.SENDING)
        // The key is a part of the draft for this call only.
        val draft = place.draft(key.thing).copy(keyId = key.thing, secret = key.key.text)
        val given = upload.givePlace(draft, before = { status -> keepSent(key.thing, place, status) }, took = { held = null }, ask = ask)
        if (held == null) ports.receipts.arrived(key.thing, place)
        step(
            when (given) {
                PlaceGiven.ON -> PlaceStep.ON
                // The link ended. What the board has shows with the next one.
                null -> if (held == null) null else PlaceStep.NEEDS_BLUETOOTH
                else -> given.step
            },
        )
        if (given == PlaceGiven.REFUSED || given == PlaceGiven.NOT_FOR_THIS) held = null
    }

    /** Keeps what page 11 says right before the key goes to the board. False when the phone could not. */
    suspend fun keepSent(thing: String, place: HostedPlace, status: UploadStatus): Boolean {
        unwatched = null
        return ports.receipts.change(thing, place) { it.copy(sent = PlaceTry.Sent(status.lastOk, status.test?.at)) } != null
    }

    /** The try is done once page 11 shows the first file at this place after the key went there. Its receipt stays. */
    private suspend fun settle(thing: String, upload: DeviceUploadState) {
        val status = upload.status ?: return
        if (status.lastOk == null && status.test?.result != UploadTestResult.OK) return
        val place = placeOf(thing, upload.stored) ?: return
        if (unwatched == Want(thing, place)) return
        val found = ports.receipts.find(thing, place) ?: return
        val kept = found.kept
        val sent = kept?.sent
        if (sent == null || kept.done) {
            unwatched = Want(thing, place)
            return
        }
        val now = PlaceTry.Sent(status.lastOk, status.test?.takeIf { it.result == UploadTestResult.OK }?.at)
        if (now.isAfter(sent)) ports.receipts.sentFile(thing, place)
    }

    companion object {
        /** The word of the gateway for a key that has ended. */
        const val KEY_ENDED = "InvalidAccessKeyId"

        /** The pauses between the requests after no answer. Together they stay well within the hour of a yes. */
        val PAUSES_S = listOf(5L, 15L, 45L, 120L, 300L)
        const val SLOW_S = 60L
        const val LINK_WAIT_MS = 10_000L

        /** The steps in which the next request waits and a tap sends it at once. */
        val PAUSES = setOf(PlaceStep.WAITING, PlaceStep.SLOW)

        /** The last words of a way, which stay until the card leaves the screen. */
        private val ENDS = setOf(PlaceStep.ON, PlaceStep.NOT_FOR_THIS)

        /** The steps in which a card that opens asks the desk again. In all others something is under way. */
        private val LOOKS = setOf(null, PlaceStep.OFFER, PlaceStep.FULL, PlaceStep.TESTS_CLOSED, PlaceStep.LATER, PlaceStep.PAGE_CLOSED, PlaceStep.ENDED, PlaceStep.KEY_ENDED, PlaceStep.NEEDS_NEW_KEY)
        val UUID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    }
}
