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
 * It holds no receipt, link or key.
 */
data class TripsState(val step: PlaceStep? = null, val end: String = "", val stays: Boolean = false, val from: Long? = null, val on: Boolean = false) {
    /** There is a yes, so nobody has to ask for one. */
    val agreed: Boolean get() = step != null && from != null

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

    /** What the desk said about trips, asked once for each time the card opens. */
    private var said: DeskState? = null

    /** The desk made a key and its answer never came, so the next yes on the page brings a new one. */
    private var lostKey = false

    /** The desk said no, and the page was opened again after it. */
    private var refused = false
    private var openedAgain = false

    /** The link ended while the board may have turned upload on. The next look at the board says it, with no tap. */
    private var unknown = false

    init {
        scope.launch {
            drawn.map { it.snapshot.info?.thing }.distinctUntilChanged().collect { thing -> if (thing != null && thing != of) start(thing) }
        }
        scope.launch {
            combine(shown, drawn.map(::candidate).distinctUntilChanged(), ports.allowed) { shown, want, allowed -> want.takeIf { shown && allowed } }
                .distinctUntilChanged().collectLatest { want -> if (want != null) look(want) }
        }
        scope.launch { drawn.map(::given).distinctUntilChanged().collect { if (it && job?.isActive != true) step(null) } }
        scope.launch { ports.allowed.distinctUntilChanged().collect { if (!it && held == null) reset() } }
    }

    fun show(shown: Boolean) {
        if (!shown) said = null
        this.shown.value = shown
    }

    private fun start(thing: String) {
        reset()
        askedAt = 0
        askedOnHold = false
        said = null
        lostKey = false
        refused = false
        openedAgain = false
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
        val says = if (note != null && kept != null) null else said ?: look.of(PLACE).moving.also { said = it }
        if (of != want.thing || busy() || (unknown && blind())) return
        unknown = false
        state.value = state.value.copy(stays = want.onBoard, from = note?.from, on = want.on)
        step(
            when {
                !want.onBoard && kept?.done == true -> noKey(want)
                note != null && kept != null -> if (want.ended && !note.page) PlaceStep.ENDED else resting(note, want.moving, want.on)
                says == DeskState.FULL -> PlaceStep.FULL
                says != DeskState.OPEN -> null
                want.ours && kept == null -> PlaceStep.OTHER_PHONE
                !want.waits -> PlaceStep.NEEDS_UPDATE
                else -> PlaceStep.OFFER
            },
        )
        // The count starts again with the board and when its files are offered once more.
        if (want.refused < askedAt) askedAt = want.refused
        if (!want.held) askedOnHold = false
        if (state.value.step in ASKS && (want.refused > askedAt || (want.held && !askedOnHold)) && kept != null) stillYes(want, kept.receipt)
    }

    /** What the board shows changes the note. Somebody can set the sensor to Moving or turn upload on without this way. */
    private suspend fun seen(want: Want, note: TripsNote): TripsNote {
        val now = note.copy(moved = note.moved || (note.from != null && want.moving), turnsOn = note.turnsOn && !want.on)
        if (now != note) ports.receipts.keepTrips(want.thing, now)
        return now
    }

    /** A file was sent with this receipt and the board has no place, so the desk has no second key for it. */
    private fun noKey(want: Want): PlaceStep = if (want.ended) PlaceStep.ENDED else PlaceStep.NEEDS_NEW_KEY

    private fun busy(): Boolean = job?.isActive == true || (state.value.step !in LOOKS && !unknown)

    /** Where a person is who opened the page before. */
    private fun resting(note: TripsNote, moving: Boolean, on: Boolean): PlaceStep = when {
        note.page -> PlaceStep.PAGE
        note.from == null -> if (note.moved) PlaceStep.TRIPS_ENDED else PlaceStep.PAGE
        moving -> if (on) PlaceStep.TRIPS_ON else PlaceStep.TRIPS_OFF
        note.moved -> PlaceStep.TRIPS_FIXED
        else -> PlaceStep.TRIPS_AGREED
    }

    private fun rest(note: TripsNote, moving: Boolean) {
        val on = uploadOn()
        state.value = state.value.copy(step = resting(note, moving, on), from = note.from, on = on)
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
            if (note.from != answer.value.from && ports.receipts.keepTrips(thing, note.copy(from = answer.value.from))) state.value = state.value.copy(from = answer.value.from)
        } else if (answer == DeskAnswer.Refused && !onHold(thing)) {
            over(thing)
        }
    }

    /** A sensor that had its time and gets errors of the gateway only waits. Nobody has to say yes again. */
    private suspend fun onHold(thing: String): Boolean {
        if (candidate(drawn.value)?.held != true || ports.receipts.trips(thing)?.note?.from == null) return false
        askedAt = -1
        step(PlaceStep.TRIPS_HELD)
        return true
    }

    private suspend fun over(thing: String) {
        ports.receipts.keepTrips(thing, TripsNote(moved = true))
        state.value = state.value.copy(step = PlaceStep.TRIPS_ENDED, from = null)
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
            val note = (ports.receipts.trips(thing) ?: return@launch step(PlaceStep.NO_STORE)).note ?: TripsNote()
            if (!ports.receipts.keepTrips(thing, note.copy(from = null, page = true))) return@launch step(PlaceStep.NO_STORE)
            fixed.storeChanges()
            openedAgain = refused
            state.value = state.value.copy(step = PlaceStep.PAGE, stays = want.onBoard, from = null)
            val opened = try {
                open(PLACE.page(thing, kept.receipt, language, trips = true))
            } catch (_: Exception) {
                // The message of the phone can hold the link.
                false
            }
            if (!opened) step(PlaceStep.NO_BROWSER)
        }
    }

    /** The app is in front again. After the page it asks by itself. */
    fun cameBack() {
        if (state.value.step == PlaceStep.PAGE && pageLeft) go(move = false, saidYes = false)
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
                candidate(drawn.value)?.let { rest(now, it.moving) }
                return@launch
            }
            if (note != null) ports.receipts.leaveTrips(thing)
            fixed.again()
        }
    }

    /** Gives the board its place when it has none, and asks from when on trips count. Nothing moves and no upload starts. */
    fun goOn() = go(move = false, saidYes = state.value.step in CLAIMS)

    /** The person taps to set the sensor to Moving, or to turn upload on for one that is. Only after [TripsState.readyAt]. */
    fun move() {
        if (state.value.step in MOVES) go(move = true, saidYes = false, turnOn = state.value.step == PlaceStep.TRIPS_OFF)
    }

    /** [saidYes] when the person tapped the button that says so. Coming back from the page alone does not mean it. */
    private fun go(move: Boolean, saidYes: Boolean, turnOn: Boolean = false) {
        val thing = of ?: return
        if (job?.isActive == true && state.value.step !in HostedPlaceController.PAUSES) return
        job?.cancel()
        pageLeft = false
        unknown = false
        job = scope.launch { goes(thing, move, saidYes, turnOn) }
    }

    private suspend fun goes(thing: String, move: Boolean, saidYes: Boolean, turnOn: Boolean) {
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
            if (key == null) return if (state.value.step == PlaceStep.REFUSED) keyRefused(thing, kept.receipt, saidYes) else Unit
            held = key
            lostKey = false
            if (!give(key)) return
        }
        step(if (move) sets else PlaceStep.ASKING)
        val before = (ports.receipts.trips(thing) ?: return step(PlaceStep.NO_STORE)).note
        val yes = askPatiently(::step) { ports.desk(PLACE).moving(thing, kept.receipt) }
        if (yes == null) {
            when {
                state.value.step != PlaceStep.REFUSED || onHold(thing) -> Unit
                before?.moved == true && before.from != null -> over(thing)
                else -> refuse(saidYes)
            }
            return
        }
        refused = false
        // A file is named by the clock of the board, which gets the one of this phone, and the wait of each file counts from its name.
        if (abs(nowEpochS() - yes.at) > CLOCK_OFF_S) return step(PlaceStep.CLOCK_WRONG)
        if (!board.setClock()) return step(PlaceStep.SENSOR_BUSY)
        val note = TripsNote(yes.from, moved = before?.moved == true || want.moving, turnsOn = before?.turnsOn == true)
        if (!ports.receipts.keepTrips(thing, note)) return step(PlaceStep.NO_STORE)
        state.value = state.value.copy(from = yes.from)
        if (!move || nowEpochS() < checkNotNull(state.value.readyAt)) return rest(note, want.moving)
        step(sets)
        val mobility = board.setMoving(PLACE.draft(thing), turnOn)
        // Somebody set it to Fixed meanwhile, and this tap was for the upload alone.
        if (turnOn && mobility == ThingMobility.FIXED) return rest(note, moving = false)
        // The key can have ended since, and then the board holds no place that this way could go on with.
        if (ended(upload.state.value.status)) return step(PlaceStep.ENDED)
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

    /** No yes. After a second page and the word of the person that they said yes there, this phone gets none for this sensor. */
    private fun refuse(saidYes: Boolean) {
        step(if (saidYes && openedAgain) PlaceStep.TRIPS_NOT_HERE else PlaceStep.REFUSED)
        refused = true
    }

    /**
     * There is no key. With a time all the same the desk made one and its answer never came, so the page brings a new one. When that
     * one is refused too, a file was sent before, and only a maintainer has a key. That counts only after the person says that there was
     * a yes, as somebody can close the page without one.
     */
    private suspend fun keyRefused(thing: String, receipt: PlaceReceipt, saidYes: Boolean) {
        val yes = askPatiently(::step) { ports.desk(PLACE).moving(thing, receipt) }
        when {
            yes == null -> if (state.value.step == PlaceStep.REFUSED) refuse(saidYes)
            lostKey && openedAgain && saidYes -> step(PlaceStep.NEEDS_NEW_KEY)
            else -> {
                // A page that was opened before says nothing about this one.
                if (!lostKey) openedAgain = false
                lostKey = true
                refused = true
                step(PlaceStep.KEY_LOST)
            }
        }
    }

    private suspend fun give(key: Held): Boolean {
        step(PlaceStep.SENDING)
        // The key is a part of the draft for this call only.
        val draft = PLACE.draft(key.thing).copy(keyId = key.thing, secret = key.key.text)
        val given = upload.givePlace(draft, before = { status -> fixed.keepSent(key.thing, PLACE, status) && turnsOnLater(key.thing) }, took = { held = null }, ask = ask, trips = true)
        if (given == PlaceGiven.ON_BOARD) return true
        if (given == PlaceGiven.REFUSED || given == PlaceGiven.NOT_FOR_THIS) held = null
        step(given?.step ?: if (held == null) PlaceStep.PAGE else PlaceStep.NEEDS_BLUETOOTH)
        return false
    }

    /** Written before the key goes out, so that it holds also when the app ends right after. */
    private suspend fun turnsOnLater(thing: String): Boolean = ports.receipts.trips(thing)?.let { ports.receipts.keepTrips(thing, (it.note ?: TripsNote(page = true)).copy(turnsOn = true)) } == true

    companion object {
        /** The only store with a page for trips. */
        val PLACE = HostedPlace.entries.single { it.takesTrips }

        /** A phone whose clock is further off than this sets no board. */
        const val CLOCK_OFF_S = 120L

        /** The steps that say where a sensor is. In all others something is under way. */
        private val LOOKS = setOf(
            null, PlaceStep.OFFER, PlaceStep.FULL, PlaceStep.NEEDS_UPDATE, PlaceStep.OTHER_PHONE, PlaceStep.ENDED, PlaceStep.NEEDS_NEW_KEY,
            PlaceStep.NOT_FOR_THIS, PlaceStep.TRIPS_AGREED, PlaceStep.TRIPS_ON, PlaceStep.TRIPS_OFF, PlaceStep.TRIPS_FIXED, PlaceStep.TRIPS_ENDED,
            PlaceStep.TRIPS_HELD,
        )

        /** The steps with a yes, in which the desk is asked when the store refuses files. */
        private val ASKS = setOf(PlaceStep.TRIPS_ON, PlaceStep.TRIPS_OFF, PlaceStep.TRIPS_FIXED)
        private val MOVES = setOf(PlaceStep.TRIPS_AGREED, PlaceStep.TRIPS_FIXED, PlaceStep.TRIPS_OFF)

        /** The steps whose button says that there was a yes. */
        private val CLAIMS = setOf(PlaceStep.PAGE, PlaceStep.REFUSED, PlaceStep.KEY_LOST)
        private val OPENS = setOf(PlaceStep.OFFER, PlaceStep.PAGE, PlaceStep.REFUSED, PlaceStep.NO_BROWSER, PlaceStep.NO_STORE, PlaceStep.NOT_TAKEN, PlaceStep.KEY_LOST, PlaceStep.TRIPS_ENDED)
        private val LEAVES = setOf(PlaceStep.PAGE, PlaceStep.REFUSED, PlaceStep.NO_BROWSER, PlaceStep.NO_ANSWER, PlaceStep.NOT_TAKEN, PlaceStep.KEY_LOST, PlaceStep.TRIPS_NOT_HERE)
    }
}
