package space.opensensor.device

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import space.opensensor.data.protocol.ThingMobility
import space.opensensor.data.protocol.UploadDraft
import space.opensensor.data.protocol.UploadError
import space.opensensor.data.protocol.UploadStatus
import kotlin.math.abs

/**
 * What the card shows of the way to public trips. [end] are the characters that the page shows too. [stays] says that the
 * sensor has a place already, which is public and keeps its ID. Trips count [from] then on, in Unix seconds. [on] says that upload is on.
 * [visitAt] and [often] are as in [HostedPlaceState], and [leaves] says that the person can still leave this way. [asks] says that the page was
 * opened and no time is known, so there can be one at the desk, and [over] that the last yes ended and nobody opened the page since. [known] says
 * that there was a time before. It holds no receipt, link or key.
 */
data class TripsState(
    val step: PlaceStep? = null,
    val end: String = "",
    val stays: Boolean = false,
    val from: Long? = null,
    val on: Boolean = false,
    val visitAt: Long? = null,
    val often: Boolean = false,
    val leaves: Boolean = false,
    val asks: Boolean = false,
    val over: Boolean = false,
    val known: Boolean = false,
) {
    /** [step] as it is at [nowS]. With a time there already nobody needs the page after no answer. */
    fun stepAt(nowS: Long): PlaceStep? = if (step == PlaceStep.NO_ANSWER && from != null) step else step?.shownAt(nowS, visitAt)

    /** From when on the page is offered again. */
    val laterAt: Long? get() = visitAt?.plus(PlaceVisits.DAY_S)

    /** Trips count [from] then on, so nothing of a page that was opened is left. */
    internal fun counts(from: Long?) = copy(from = from, leaves = false, asks = false, over = false, known = false)

    /** There is a yes, so nobody has to ask for one. */
    val agreed: Boolean get() = step != null && from != null

    /** There was a yes with a time ([TripsNote.counted]). */
    val counted: Boolean get() = from != null || known

    /** Nobody carries the sensor before this, as a Fixed one writes the place where it stood into its file of 15 minutes. */
    val readyAt: Long? get() = from?.plus(WAIT_S)

    private companion object {
        const val WAIT_S = 900L
    }
}

/** What [TripsController] sets on the board. */
internal class TripsBoard(
    /** Sets the clock of the board to the one of this phone. False when the board did not take it. */
    val setClock: suspend () -> Boolean,
    /** Sets the sensor to Moving while the board holds [UploadDraft], the target that the yes was for. With `only` true it just looks. What the board says after it, null when that is not known. */
    val setMoving: suspend (UploadDraft, only: Boolean) -> ThingMobility?,
)

/**
 * The way to public trips of a sensor that moves, at the store for tests only. It follows "A sensor that moves" in
 * docs/desk.md of walkthru-earth/opensensor-registry. The page gives a yes to a notice of its own, and the desk then says from
 * when on trips count. A sensor with no place yet gets its key by the same yes.
 *
 * It is apart from [HostedPlaceController], as that one turns upload on at once. Here upload stays off and the sensor stays
 * Fixed until the person taps after that time, since a file made as Moving before it is refused for good. One way runs at a time.
 */
internal class TripsController(
    private val scope: CoroutineScope,
    private val ports: HostedPlacePorts,
    private val look: DeskLook,
    private val drawn: StateFlow<DeviceConfigUiState>,
    /** The link as it is now, as [drawn] can come a moment later. */
    private val now: () -> DeviceConfigUiState,
    private val upload: DeviceUploadController,
    private val fixed: HostedPlaceController,
    private val board: TripsBoard,
    private val nowEpochS: () -> Long,
    /** Opens the normal question of the upload card. */
    private val ask: (UploadQuestion) -> Unit,
    /** Where the steps go. Only this class writes it. */
    private val state: MutableStateFlow<TripsState>,
) {
    private class Held(val thing: String, val key: PlaceKey)

    /** A sensor whose trips could be public. */
    private data class Want(
        val thing: String,
        /** The board holds the settings of the place at [PLACE], also when the key is missing or has ended. */
        val ours: Boolean,
        /** The board has the place at [PLACE] with its key. */
        val onBoard: Boolean,
        val ended: Boolean,
        val moving: Boolean,
        /** It is set to Fixed with a place, so the other button is for it. */
        val fixed: Boolean,
        /** Upload is on. */
        val on: Boolean,
        /** Files that the store refused. A yes that ended shows there first. */
        val refused: Long,
        /** The firmware waits for the day that the store names. */
        val waits: Boolean,
        /** The gateway answers with an error of its own, as it does for a sensor that a maintainer holds. */
        val held: Boolean,
    )

    private var held: Held? = null
    private var of: String? = null
    private var job: Job? = null
    private val shown = MutableStateFlow(false)
    private var pageLeft = false

    /** The count of refused files that the desk was last asked about, and whether it was asked about the error of the gateway that is there now. */
    private var askedAt = 0L
    private var askedOnHold = false

    /** What the desk said about trips, as in [HostedPlaceController]. */
    private var said: DeskSaid? = null

    /** The link ended while the board may have turned upload on, or before the person came back to this way. The next look at the board says it, with no tap. */
    private var unknown = false

    init {
        scope.launch {
            drawn.map { it.snapshot.info?.thing }.distinctUntilChanged().collect { thing -> if (thing != null && thing != of) start(thing) }
        }
        scope.launch {
            combine(shown, drawn.map(::candidate).distinctUntilChanged(), ports.allowed) { shown, want, allowed -> want.takeIf { shown && allowed } }
                .distinctUntilChanged().collectLatest { want ->
                    if (want == null) return@collectLatest
                    look(want)
                    // While the card stays open the page comes back by itself when it is due, also for a visit that began since.
                    state.map { it.visitAt }.atEachTurn(nowEpochS) {
                        job?.join()
                        look(want)
                    }
                }
        }
        scope.launch { drawn.map(::given).distinctUntilChanged().collect { if (it && job?.isActive != true) step(null) } }
        scope.launch { ports.allowed.distinctUntilChanged().collect { if (!it && held == null) reset() } }
    }

    fun show(shown: Boolean) {
        if (shown != this.shown.value) said = null
        this.shown.value = shown
    }

    private fun start(thing: String) {
        reset()
        askedAt = 0
        askedOnHold = false
        said = null
        of = thing
        state.value = TripsState(end = HostedPlace.endOf(thing))
    }

    /** What is under way ends, as another store was chosen or the other way begins. */
    fun reset() {
        job?.cancel()
        job = null
        held = null
        pageLeft = false
        unknown = false
        step(null)
    }

    private fun step(step: PlaceStep?) {
        state.value = state.value.copy(step = step)
    }

    private fun step(step: PlaceStep?, kept: PlaceTry?, all: TripsNote?) {
        val note = all?.takeIf { !it.quiet }
        val visits = kept?.visits ?: PlaceVisits()
        val asks = note != null && note.from == null
        state.value = state.value.copy(
            step = step,
            from = note?.from,
            visitAt = visits.tripsAt,
            often = visits.often,
            leaves = asks && note?.moved == false,
            asks = asks,
            over = asks && note?.moved == true && !note.page,
            known = asks && note?.counted == true,
        )
    }

    private fun candidate(s: DeviceConfigUiState): Want? {
        val target = s.upload.stored ?: return null
        if (s.upload.supported != true || target.publicEndpoint == null || !s.location.gnssReceiver || s.location.mobility == null || s.store != PLACE) return null
        val thing = s.snapshot.info?.thing?.takeIf { HostedPlaceController.UUID.matches(it) && s.stores.loaded && s.stores.thing == it } ?: return null
        val ours = target.holds(PLACE.draft(thing))
        if (target.hasTarget && !ours) return null
        val ended = ours && ended(s.upload.status)
        return Want(
            thing,
            ours,
            onBoard = ours && target.complete == true && !ended,
            ended = ended,
            moving = s.location.mobility == ThingMobility.MOVING,
            fixed = s.location.fixedInPlace,
            on = target.on == true,
            refused = s.upload.status?.refused ?: 0,
            waits = TripsFirmware.waits(s.snapshot.info.fw),
            held = s.upload.status?.err == UploadError.SERVER,
        )
    }

    /** The board was read in full and is no [candidate]. A link that is gone says nothing about it. */
    private fun given(s: DeviceConfigUiState): Boolean = s.ready && s.stores.loaded && s.snapshot.info?.thing != null && s.upload.stored != null && !s.upload.working && s.location.page != null && candidate(s) == null

    private fun ended(status: UploadStatus?): Boolean = status?.keyEnded == true

    /** Shows where this sensor is. It asks the desk only for one that has not started yet. A step that is under way stays. */
    private suspend fun look(want: Want) {
        if (busy() || (unknown && blind())) return
        val kept = (ports.receipts.find(want.thing, PLACE) ?: return).kept
        val note = (ports.receipts.trips(want.thing) ?: return).note?.let { seen(want, it) }
        // It waits until the maintainer is done, and then the desk is asked again.
        if (want.held && state.value.step == PlaceStep.TRIPS_HELD) return
        val step = where(want, kept, note, refused = false)
        if (of != want.thing || busy() || (unknown && blind())) return
        unknown = false
        state.value = state.value.copy(stays = want.onBoard, on = want.on)
        step(step, kept, note)
        // The count starts again with the board and when its files are offered once more.
        if (want.refused < askedAt) askedAt = want.refused
        if (!want.held) askedOnHold = false
        if (state.value.step in ASKS && (want.refused > askedAt || (want.held && !askedOnHold)) && kept != null) stillYes(want, kept.receipt)
    }

    /**
     * What the card says. The page is there only while the board needs a key or nobody heard a time yet, and then by [PlaceVisits].
     * [refused] says that the desk said no just now.
     */
    private suspend fun where(want: Want, kept: PlaceTry?, all: TripsNote?, refused: Boolean): PlaceStep? {
        if (!want.onBoard && kept?.done == true) return noKey(want)
        // The person wants the other way, which shows now and leads back here.
        if (all?.fixed == true && want.fixed && !want.onBoard) return null
        val note = all?.takeIf { !it.quiet }
        if (kept != null && note?.from != null && want.onBoard) return resting(note, want.moving, want.on)
        // The page for a fixed sensor brings its next key.
        if (note == null && want.ended && want.fixed) return null
        // The key is still good, and a yes may be too.
        if (note != null && want.held) return PlaceStep.TRIPS_HELD
        val visits = kept?.visits ?: PlaceVisits()
        return when (visits.now(nowEpochS(), want.ended, trips = true)) {
            // Nothing for a person who wants no trips now.
            PageTime.WAITS -> PlaceStep.LATER.takeIf { note != null }
            PageTime.OPEN -> when {
                // The person wanted no trips, and the same page may open again.
                note == null -> offer(want, kept, note)
                note.moved && !note.page -> PlaceStep.TRIPS_ENDED
                refused -> PlaceStep.REFUSED
                else -> PlaceStep.PAGE
            }
            PageTime.DUE -> offer(want, kept, note)
        }
    }

    private suspend fun stateOf(kept: PlaceTry?): DeskState =
        (said?.takeIf { it.holds(PLACE, kept?.visits?.tripsAt, nowEpochS()) } ?: DeskSaid(PLACE, look.of(PLACE).moving, nowEpochS()).also { said = it }).state

    /** A visit can begin, if the desk is open for trips. */
    private suspend fun offer(want: Want, kept: PlaceTry?, note: TripsNote?): PlaceStep? = when (stateOf(kept)) {
        DeskState.FULL -> PlaceStep.FULL
        DeskState.OPEN -> when {
            want.ours && kept == null -> PlaceStep.OTHER_PHONE
            want.held -> PlaceStep.TRIPS_HELD
            !want.waits -> PlaceStep.NEEDS_UPDATE
            want.ended -> PlaceStep.KEY_ENDED
            note?.moved == true -> PlaceStep.TRIPS_ENDED
            else -> PlaceStep.OFFER
        }
        DeskState.CLOSED, DeskState.UNKNOWN -> PlaceStep.PAGE_CLOSED.takeIf { note != null }
    }

    /** What the board shows changes the note. Somebody can set the sensor to Moving or turn upload on without this way. */
    private suspend fun seen(want: Want, note: TripsNote): TripsNote {
        val now = note.copy(moved = note.moved || (note.from != null && want.moving), turnsOn = note.turnsOn && !want.on, fixed = note.fixed && (note.quiet || (want.fixed && !want.onBoard)))
        if (now != note) ports.receipts.keepTrips(want.thing, now)
        return now
    }

    /** A file was sent with this receipt and the board has no place, so the desk has no second key for it. */
    private fun noKey(want: Want): PlaceStep = if (want.ended) PlaceStep.ENDED else PlaceStep.NEEDS_NEW_KEY

    private fun busy(): Boolean = job?.isActive == true || (state.value.let { if (it.step == PlaceStep.NO_ANSWER && it.from != null) it.step else it.step?.at(nowEpochS(), it.visitAt) } !in LOOKS && !unknown)

    /** Where a sensor is that has a time. */
    private fun resting(note: TripsNote, moving: Boolean, on: Boolean): PlaceStep = when {
        moving -> if (on) PlaceStep.TRIPS_ON else PlaceStep.TRIPS_OFF
        note.moved -> PlaceStep.TRIPS_FIXED
        else -> PlaceStep.TRIPS_AGREED
    }

    private fun rest(note: TripsNote, moving: Boolean) {
        val on = uploadOn()
        state.value = state.value.counts(note.from).copy(step = resting(note, moving, on), on = on)
    }

    private fun uploadOn(): Boolean = upload.state.value.stored?.on == true

    /** The link ended, or a new one has not read the target yet. */
    private fun blind(): Boolean = upload.state.value.stored == null || !now().ready

    /** The store refused files. Only a clear no of the desk says that the yes has ended, and not while a maintainer holds the sensor. */
    private suspend fun stillYes(want: Want, receipt: PlaceReceipt) {
        val thing = want.thing
        val answer = ports.desk(PLACE).moving(thing, receipt)
        // Only now, as a change on the board ends a question that still waits, and the next look asks it again.
        askedAt = want.refused
        askedOnHold = want.held
        if (of != thing || busy()) return
        if (answer is DeskAnswer.Given) {
            val note = ports.receipts.trips(thing)?.note ?: return
            if (note.from != answer.value.from && ports.receipts.keepTrips(thing, note.copy(from = answer.value.from))) state.value = state.value.counts(answer.value.from)
        } else if (answer == DeskAnswer.Refused) {
            noYes(thing)
        }
    }

    /** The desk said no. It never says why, so what it may mean follows from the board and from the last visit. [time] is the one that this phone had. */
    private suspend fun noYes(thing: String, time: Long? = null) {
        val want = candidate(drawn.value) ?: return step(PlaceStep.NOT_FOR_THIS)
        val note = ports.receipts.trips(thing)?.note ?: TripsNote()
        if (want.held && note.from != null) {
            askedAt = -1
            return step(PlaceStep.TRIPS_HELD)
        }
        val now = note.copy(from = time, known = note.counted)
        if (now != note) ports.receipts.keepTrips(thing, now)
        val kept = ports.receipts.find(thing, PLACE)?.kept
        step(where(want, kept, now, refused = true), kept, now)
    }

    /** The desk said so with a key, and the board has its place now. Its page is offered again, as after a no to the time. */
    private suspend fun tripsEnded(thing: String) {
        ports.receipts.trips(thing)?.note?.let { ports.receipts.keepTrips(thing, it.copy(from = null, known = false)) }
        noYes(thing)
    }

    /** Opens the page for trips in the browser of the phone, under the rules of [HostedPlaceController.openPage]. */
    fun openPage(language: PlaceLanguage, open: (link: String) -> Boolean) {
        val thing = of ?: return
        if (state.value.step !in OPENS || job?.isActive == true) return
        held = null
        job = scope.launch {
            val want = candidate(drawn.value) ?: return@launch step(PlaceStep.NOT_FOR_THIS)
            if (!want.waits) return@launch step(PlaceStep.NEEDS_UPDATE)
            val found = ports.receipts.find(thing, PLACE) ?: return@launch step(PlaceStep.NO_STORE)
            // For a sensor that has its place only the receipt of then counts, and a new one is always refused.
            if (want.ours && found.kept == null) return@launch step(PlaceStep.OTHER_PHONE)
            if (!want.onBoard && found.kept?.done == true) return@launch step(noKey(want))
            val kept = found.kept ?: ports.receipts.findOrMake(thing, PLACE) ?: return@launch step(PlaceStep.NO_STORE)
            val trips = ports.receipts.trips(thing) ?: return@launch step(PlaceStep.NO_STORE)
            val before = trips.note
            if (before?.from != null && want.onBoard) return@launch rest(before, want.moving)
            if (want.held) return@launch step(PlaceStep.TRIPS_HELD)
            if (kept.visits.now(nowEpochS(), want.ended, trips = true) == PageTime.WAITS) return@launch step(PlaceStep.LATER, kept, before)
            val next = ports.receipts.change(thing, PLACE) { it.copy(visits = it.visits.opened(nowEpochS(), trips = true)) } ?: return@launch step(PlaceStep.NO_STORE)
            val note = (before ?: TripsNote()).copy(from = null, page = true, fixed = false, known = before?.counted == true)
            if (!ports.receipts.keepTrips(thing, note)) return@launch step(PlaceStep.NO_STORE)
            fixed.storeChanges()
            state.value = state.value.copy(stays = want.onBoard)
            step(PlaceStep.PAGE, next, note)
            val opened = try {
                open(PLACE.page(thing, kept.receipt, language, trips = true))
            } catch (_: Exception) {
                // The message of the phone can hold the link.
                false
            }
            if (opened) return@launch
            // Nobody saw the page, so this was no visit.
            ports.receipts.noVisit(thing, PLACE, kept)
            when {
                before != null -> ports.receipts.keepTrips(thing, before)
                trips.left -> ports.receipts.leaveTrips(thing)
                else -> ports.receipts.dropTrips(thing)
            }
            step(PlaceStep.NO_BROWSER, kept, before)
        }
    }

    /** The app is in front again. After the page it asks by itself. */
    fun cameBack() {
        if (state.value.step == PlaceStep.PAGE && pageLeft) go(move = false)
    }

    fun wentAway() {
        pageLeft = state.value.step == PlaceStep.PAGE
    }

    /** The person wants no trips now. A yes that counts already stays, as the app cannot end it. */
    fun leave() {
        val thing = of ?: return
        if (state.value.step !in LEAVES) return
        reset()
        job = scope.launch {
            val note = ports.receipts.trips(thing)?.note
            if (note != null && (note.moved || note.from != null)) {
                val now = note.copy(page = false)
                ports.receipts.keepTrips(thing, now)
                val want = candidate(drawn.value) ?: return@launch
                val kept = ports.receipts.find(thing, PLACE)?.kept
                return@launch step(where(want, kept, now, refused = false), kept, now)
            }
            // That yes can still count, so the other way says what its key ends, as after [stayFixed].
            if (note?.known == true) {
                ports.receipts.keepTrips(thing, note.copy(page = false, fixed = true))
            } else if (note != null) {
                ports.receipts.leaveTrips(thing)
            }
            fixed.again()
        }
    }

    /**
     * The person wants the sensor Fixed from now on, with a place for that and no trips. Only while the board needs a key and no file went up, as
     * the desk gives a next one until then. That key ends the yes, so nothing changes here but the way that the card shows, and [wantTrips] leads back.
     */
    fun stayFixed() {
        val thing = of ?: return
        if (state.value.step !in FIXES || job?.isActive == true) return
        job = scope.launch {
            val want = candidate(drawn.value) ?: return@launch
            val kept = (ports.receipts.find(thing, PLACE) ?: return@launch step(PlaceStep.NO_STORE)).kept
            val note = (ports.receipts.trips(thing) ?: return@launch step(PlaceStep.NO_STORE)).note
            if (!want.fixed || want.onBoard || want.held || kept == null || kept.done || note?.counted != true) return@launch
            if (!ports.receipts.keepTrips(thing, note.copy(fixed = true))) return@launch step(PlaceStep.NO_STORE)
            held = null
            pageLeft = false
            step(null)
            fixed.again()
        }
    }

    /** Back from the place for a fixed sensor, as long as no key of that way came. */
    fun wantTrips() {
        val thing = of ?: return
        if (!fixed.rests || job?.isActive == true) return
        job = scope.launch {
            val note = ports.receipts.trips(thing)?.note?.takeIf { it.fixed } ?: return@launch
            val now = note.copy(fixed = false)
            if (!ports.receipts.keepTrips(thing, now)) return@launch
            fixed.storeChanges()
            val kept = ports.receipts.find(thing, PLACE)?.kept
            val want = candidate(drawn.value)
            if (want == null) {
                // The link is gone. The next look at the board says where the sensor is.
                unknown = true
                return@launch step(PlaceStep.NEEDS_BLUETOOTH, kept, now)
            }
            step(where(want, kept, now, refused = false), kept, now)
        }
    }

    /** Gives the board its place when it has none, and asks from when on trips count. Nothing moves and no upload starts. */
    fun goOn() = go(move = false)

    /** The person taps to set the sensor to Moving, or to turn upload on for one that is. Only after [TripsState.readyAt]. */
    fun move() {
        if (state.value.step in MOVES) go(move = true, turnOn = state.value.step == PlaceStep.TRIPS_OFF)
    }

    private fun go(move: Boolean, turnOn: Boolean = false) {
        val thing = of ?: return
        if (job?.isActive == true && state.value.step !in HostedPlaceController.PAUSES) return
        job?.cancel()
        pageLeft = false
        unknown = false
        job = scope.launch { goes(thing, move, turnOn) }
    }

    private suspend fun goes(thing: String, move: Boolean, turnOn: Boolean) {
        val sets = if (turnOn) PlaceStep.SENDING else PlaceStep.TRIPS_SETTING
        step(if (move) sets else PlaceStep.ASKING)
        withTimeoutOrNull(HostedPlaceController.LINK_WAIT_MS) { drawn.first { it.carriesTo(thing) && it.upload.stored != null && it.location.page != null } }
        val link = drawn.value
        if (!link.carriesTo(thing)) return step(if (link.ready && link.overBle && link.snapshot.config != null) PlaceStep.NEEDS_PAIRING else PlaceStep.NEEDS_BLUETOOTH)
        val want = candidate(link) ?: return step(PlaceStep.NOT_FOR_THIS)
        if (!want.waits) return step(PlaceStep.NEEDS_UPDATE)
        if (!ports.allowed.first()) return step(null)
        val found = ports.receipts.find(thing, PLACE) ?: return step(PlaceStep.NO_STORE)
        val kept = found.kept ?: return step(if (want.ours) PlaceStep.OTHER_PHONE else PlaceStep.OFFER)
        if (!want.onBoard) {
            if (kept.done) return step(noKey(want))
            val key = held?.takeIf { it.thing == thing } ?: askPatiently(::step) { ports.desk(PLACE).key(thing, kept.receipt) }?.let { Held(thing, it) }
            // The board was just read and has no place with a good key, so a time alone would not help. A yes that runs keeps it.
            if (key == null) return if (state.value.step == PlaceStep.REFUSED) noYes(thing, ports.receipts.trips(thing)?.note?.from) else Unit
            held = key
            if (!give(key)) return
            // It came by a yes for a fixed sensor, so none to trips runs. The next one brings the time and needs no other key.
            if (key.key.of == KeyFor.FIXED) return tripsEnded(thing)
        }
        step(if (move) sets else PlaceStep.ASKING)
        val before = (ports.receipts.trips(thing) ?: return step(PlaceStep.NO_STORE)).note
        val yes = askPatiently(::step) { ports.desk(PLACE).moving(thing, kept.receipt) }
        if (yes == null) return if (state.value.step == PlaceStep.REFUSED) noYes(thing) else Unit
        // A file is named by the clock of the board, which gets the one of this phone, and the wait of each file counts from its name.
        if (abs(nowEpochS() - yes.at) > CLOCK_OFF_S) return step(PlaceStep.CLOCK_WRONG)
        if (!board.setClock()) return step(PlaceStep.SENSOR_BUSY)
        val note = TripsNote(yes.from, moved = before?.moved == true || want.moving, turnsOn = before?.turnsOn == true)
        if (!ports.receipts.keepTrips(thing, note)) return step(PlaceStep.NO_STORE)
        state.value = state.value.counts(yes.from)
        if (!move || nowEpochS() < checkNotNull(state.value.readyAt)) return rest(note, want.moving)
        step(sets)
        val mobility = board.setMoving(PLACE.draft(thing), turnOn)
        // Somebody set it to Fixed meanwhile, and this tap was for the upload alone.
        if (turnOn && mobility == ThingMobility.FIXED) return rest(note, moving = false)
        // The key can have ended since, and then the board holds no place that this way could go on with.
        if (ended(upload.state.value.status)) {
            val last = ports.receipts.find(thing, PLACE)?.kept
            return step(where(want.copy(onBoard = false, ended = true), last, note, refused = false), last, note)
        }
        if (mobility != ThingMobility.MOVING) return step(PlaceStep.SENSOR_BUSY)
        // Only for a place that this way has just set up, or by the tap that says so. An upload that the person turned off stays off.
        if ((note.turnsOn || turnOn) && !uploadOn()) upload.turnOnTrips(PLACE.draft(thing), ask)
        // It may not have come on, as when the link ends here. Then the card says so and the next tap does it.
        val done = note.copy(moved = true, turnsOn = note.turnsOn && !uploadOn())
        ports.receipts.keepTrips(thing, done)
        if (blind()) {
            // The board can have taken it, so nothing is said of the upload until it is read again.
            unknown = true
            return step(PlaceStep.NEEDS_BLUETOOTH)
        }
        rest(done, moving = true)
    }

    private suspend fun give(key: Held): Boolean {
        step(PlaceStep.SENDING)
        // The key is a part of the draft for this call only.
        val draft = PLACE.draft(key.thing).copy(keyId = key.thing, secret = key.key.text)
        val given = upload.givePlace(draft, before = { status -> fixed.keepSent(key.thing, PLACE, status) && turnsOnLater(key.thing) }, took = { held = null }, ask = ask, trips = true)
        if (held == null) ports.receipts.arrived(key.thing, PLACE)
        if (given == PlaceGiven.ON_BOARD) return true
        if (given == PlaceGiven.REFUSED || given == PlaceGiven.NOT_FOR_THIS) held = null
        step(given?.step ?: if (held == null) PlaceStep.PAGE else PlaceStep.NEEDS_BLUETOOTH)
        return false
    }

    /** Written before the key goes out, so that it holds also when the app ends right after. */
    private suspend fun turnsOnLater(thing: String): Boolean = ports.receipts.trips(thing)?.let { ports.receipts.keepTrips(thing, (it.note ?: TripsNote(page = true)).copy(turnsOn = true, fixed = false)) } == true

    companion object {
        /** The only store with a page for trips. */
        val PLACE = HostedPlace.entries.single { it.takesTrips }

        /** A phone whose clock is further off than this sets no board. */
        const val CLOCK_OFF_S = 120L

        /** The steps that say where a sensor is. In all others something is under way. */
        private val LOOKS = setOf(
            null, PlaceStep.OFFER, PlaceStep.FULL, PlaceStep.NEEDS_UPDATE, PlaceStep.OTHER_PHONE, PlaceStep.LATER, PlaceStep.PAGE_CLOSED, PlaceStep.ENDED, PlaceStep.KEY_ENDED, PlaceStep.NEEDS_NEW_KEY,
            PlaceStep.NOT_FOR_THIS, PlaceStep.TRIPS_AGREED, PlaceStep.TRIPS_ON, PlaceStep.TRIPS_OFF, PlaceStep.TRIPS_FIXED, PlaceStep.TRIPS_ENDED,
            PlaceStep.TRIPS_HELD,
        )

        /** The steps with a yes, in which the desk is asked when the store refuses files. */
        private val ASKS = setOf(PlaceStep.TRIPS_ON, PlaceStep.TRIPS_OFF, PlaceStep.TRIPS_FIXED)
        private val MOVES = setOf(PlaceStep.TRIPS_AGREED, PlaceStep.TRIPS_FIXED, PlaceStep.TRIPS_OFF)

        private val OPENS = setOf(PlaceStep.OFFER, PlaceStep.PAGE, PlaceStep.REFUSED, PlaceStep.NO_BROWSER, PlaceStep.NO_STORE, PlaceStep.NO_ANSWER, PlaceStep.NOT_TAKEN, PlaceStep.KEY_ENDED, PlaceStep.TRIPS_ENDED)

        /** The steps of a sensor that needs a key, in which nothing is on its way. */
        internal val FIXES = setOf(
            PlaceStep.OFFER, PlaceStep.PAGE, PlaceStep.REFUSED, PlaceStep.NO_BROWSER, PlaceStep.NO_ANSWER, PlaceStep.NOT_TAKEN, PlaceStep.LATER, PlaceStep.FULL, PlaceStep.PAGE_CLOSED, PlaceStep.KEY_ENDED,
            PlaceStep.TRIPS_ENDED, PlaceStep.NEEDS_UPDATE,
        )

        private val LEAVES = setOf(PlaceStep.PAGE, PlaceStep.REFUSED, PlaceStep.NO_BROWSER, PlaceStep.NO_ANSWER, PlaceStep.NOT_TAKEN, PlaceStep.LATER, PlaceStep.FULL, PlaceStep.PAGE_CLOSED)
    }
}
