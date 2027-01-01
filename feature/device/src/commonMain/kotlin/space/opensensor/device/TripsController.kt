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
 * sensor has a place already, which is public and keeps its ID. Trips count [from] then on, in Unix seconds. It holds no receipt, link or key.
 */
data class TripsState(val step: PlaceStep? = null, val end: String = "", val stays: Boolean = false, val from: Long? = null) {
    /** Nobody carries the sensor before this, as a Fixed one writes the place where it stood into its file of 15 minutes. */
    val readyAt: Long? get() = from?.plus(WAIT_S)

    private companion object {
        const val WAIT_S = 900L
    }
}

/** What [TripsController] sets on the board. Each gives false when the board did not take it. */
internal class TripsBoard(
    /** Sets the clock of the board to the one of this phone. */
    val setClock: suspend () -> Boolean,
    /** Sets the sensor to Moving while the board holds [UploadDraft], the target that the yes was for. */
    val setMoving: suspend (UploadDraft) -> Boolean,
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
        /** The board has the place at [PLACE] with its key. */
        val onBoard: Boolean,
        val ended: Boolean,
        val moving: Boolean,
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

    /** The count of refused files that the desk was last asked about. */
    private var askedAt = 0L

    /** The desk made a key and its answer never came, so the next yes on the page brings a new one. */
    private var lostKey = false

    /** The desk said no, and the page was opened again after it. */
    private var refused = false
    private var openedAgain = false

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
        this.shown.value = shown
    }

    private fun start(thing: String) {
        reset()
        askedAt = 0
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
        return Want(thing, ours && target.complete == true && !ended, ended, s.location.mobility == ThingMobility.MOVING, s.upload.status?.refused ?: 0, TripsFirmware.waits(s.snapshot.info.fw), s.upload.status?.err == UploadError.SERVER)
    }

    /** The board was read in full and is no [candidate]. A link that is gone says nothing about it. */
    private fun given(s: DeviceConfigUiState): Boolean = s.ready && s.stores.loaded && s.snapshot.info?.thing != null && s.upload.stored != null && !s.upload.working && s.location.page != null && candidate(s) == null

    private fun ended(status: UploadStatus?): Boolean = status?.err == UploadError.AUTH && status.code == HostedPlaceController.KEY_ENDED

    /** Shows where this sensor is. It asks the desk only for one that has not started yet. A step that is under way stays. */
    private suspend fun look(want: Want) {
        if (busy()) return
        val kept = (ports.receipts.find(want.thing, PLACE) ?: return).kept
        val note = (ports.receipts.trips(want.thing) ?: return).note
        // It waits until the maintainer is done, and then the desk is asked again.
        if (want.held && state.value.step == PlaceStep.TRIPS_HELD) return
        val says = if (note != null && kept != null) null else look.of(PLACE).moving
        if (of != want.thing || busy()) return
        state.value = state.value.copy(stays = want.onBoard, from = note?.from)
        step(
            when {
                !want.onBoard && kept?.done == true -> noKey(want)
                note != null && kept != null -> resting(note, want.moving)
                says == DeskState.FULL -> PlaceStep.FULL
                says != DeskState.OPEN -> null
                want.onBoard && kept == null -> PlaceStep.OTHER_PHONE
                !want.waits -> PlaceStep.NEEDS_UPDATE
                else -> PlaceStep.OFFER
            },
        )
        if (state.value.step == PlaceStep.TRIPS_ON && want.refused > askedAt && kept != null) {
            askedAt = want.refused
            stillYes(want.thing, kept.receipt)
        }
    }

    /** A file was sent with this receipt and the board has no place, so the desk has no second key for it. */
    private fun noKey(want: Want): PlaceStep = if (want.ended) PlaceStep.ENDED else PlaceStep.NEEDS_NEW_KEY

    private fun busy(): Boolean = job?.isActive == true || state.value.step !in LOOKS

    /** Where a person is who opened the page before. */
    private fun resting(note: TripsNote, moving: Boolean): PlaceStep = when {
        note.from == null -> if (note.moved) PlaceStep.TRIPS_ENDED else PlaceStep.PAGE
        !note.moved -> PlaceStep.TRIPS_AGREED
        moving -> PlaceStep.TRIPS_ON
        else -> PlaceStep.TRIPS_FIXED
    }

    /** The store refused files. Only a clear no of the desk says that the yes has ended, and not while a maintainer holds the sensor. */
    private suspend fun stillYes(thing: String, receipt: PlaceReceipt) {
        val answer = ports.desk(PLACE).moving(thing, receipt)
        if (answer != DeskAnswer.Refused || of != thing || busy()) return
        if (!onHold(thing)) over(thing)
    }

    /** A sensor that had its time and gets errors of the gateway only waits. Nobody has to say yes again. */
    private suspend fun onHold(thing: String): Boolean {
        if (candidate(drawn.value)?.held != true || ports.receipts.trips(thing)?.note?.from == null) return false
        askedAt = -1
        step(PlaceStep.TRIPS_HELD)
        return true
    }

    private suspend fun over(thing: String) {
        ports.receipts.keepTrips(thing, TripsNote(null, moved = true))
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
            if (want.onBoard && found.kept == null) return@launch step(PlaceStep.OTHER_PHONE)
            if (!want.onBoard && found.kept?.done == true) return@launch step(noKey(want))
            val kept = found.kept ?: ports.receipts.findOrMake(thing, PLACE) ?: return@launch step(PlaceStep.NO_STORE)
            val moved = ports.receipts.trips(thing)?.note?.moved == true
            if (!ports.receipts.keepTrips(thing, TripsNote(null, moved))) return@launch step(PlaceStep.NO_STORE)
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
            if (note != null && note.from == null && !note.moved) ports.receipts.leaveTrips(thing)
            fixed.again()
        }
    }

    /** Gives the board its place when it has none, and asks from when on trips count. Nothing moves and no upload starts. */
    fun goOn() = go(move = false, saidYes = state.value.step == PlaceStep.PAGE || state.value.step == PlaceStep.REFUSED)

    /** The person taps to set the sensor to Moving. Only after [TripsState.readyAt]. */
    fun move() {
        if (state.value.step == PlaceStep.TRIPS_AGREED || state.value.step == PlaceStep.TRIPS_FIXED) go(move = true, saidYes = false)
    }

    /** [saidYes] when the person tapped the button that says so. Coming back from the page alone does not mean it. */
    private fun go(move: Boolean, saidYes: Boolean) {
        val thing = of ?: return
        if (job?.isActive == true && state.value.step !in HostedPlaceController.PAUSES) return
        job?.cancel()
        pageLeft = false
        job = scope.launch { goes(thing, move, saidYes) }
    }

    private suspend fun goes(thing: String, move: Boolean, saidYes: Boolean) {
        step(if (move) PlaceStep.TRIPS_SETTING else PlaceStep.ASKING)
        withTimeoutOrNull(HostedPlaceController.LINK_WAIT_MS) { drawn.first { it.carriesTo(thing) && it.upload.stored != null && it.location.page != null } }
        val link = drawn.value
        if (!link.carriesTo(thing)) return step(if (link.ready && link.overBle && link.snapshot.config != null) PlaceStep.NEEDS_PAIRING else PlaceStep.NEEDS_BLUETOOTH)
        val want = candidate(link) ?: return step(PlaceStep.NOT_FOR_THIS)
        if (!want.waits) return step(PlaceStep.NEEDS_UPDATE)
        if (!ports.allowed.first()) return step(null)
        val found = ports.receipts.find(thing, PLACE) ?: return step(PlaceStep.NO_STORE)
        val kept = found.kept ?: return step(if (want.onBoard) PlaceStep.OTHER_PHONE else PlaceStep.OFFER)
        if (!want.onBoard) {
            if (kept.done) return step(noKey(want))
            val key = held?.takeIf { it.thing == thing } ?: askPatiently(::step) { ports.desk(PLACE).key(thing, kept.receipt) }?.let { Held(thing, it) }
            if (key == null) return if (state.value.step == PlaceStep.REFUSED) keyRefused(thing, kept.receipt, saidYes) else Unit
            held = key
            lostKey = false
            if (!give(key)) return
        }
        step(if (move) PlaceStep.TRIPS_SETTING else PlaceStep.ASKING)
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
        val note = TripsNote(yes.from, before?.moved == true)
        if (!ports.receipts.keepTrips(thing, note)) return step(PlaceStep.NO_STORE)
        state.value = state.value.copy(from = yes.from)
        if (!move || nowEpochS() < checkNotNull(state.value.readyAt)) return step(resting(note, want.moving))
        step(PlaceStep.TRIPS_SETTING)
        if (!board.setMoving(PLACE.draft(thing))) return step(PlaceStep.SENSOR_BUSY)
        ports.receipts.keepTrips(thing, note.copy(moved = true))
        // Only for a place that this way has just set up. An upload that the person turned off stays off.
        if (!note.moved && !kept.done && upload.state.value.stored?.on != true) upload.turnOnTrips(PLACE.draft(thing), ask)
        step(PlaceStep.TRIPS_ON)
    }

    /** No yes. After a second page and the word of the person that they said yes there, this phone gets none for this sensor. */
    private fun refuse(saidYes: Boolean) {
        step(if (saidYes && openedAgain) PlaceStep.TRIPS_NOT_HERE else PlaceStep.REFUSED)
        refused = true
    }

    /**
     * There is no key. With a time all the same the desk made one and its answer never came, so the page brings a new one. When that
     * one is refused too, a file was sent before, and only a maintainer has a key.
     */
    private suspend fun keyRefused(thing: String, receipt: PlaceReceipt, saidYes: Boolean) {
        val yes = askPatiently(::step) { ports.desk(PLACE).moving(thing, receipt) }
        when {
            yes == null -> if (state.value.step == PlaceStep.REFUSED) refuse(saidYes)
            lostKey && openedAgain -> step(PlaceStep.NEEDS_NEW_KEY)
            else -> {
                lostKey = true
                refused = true
                openedAgain = false
                step(PlaceStep.NOT_TAKEN)
            }
        }
    }

    private suspend fun give(key: Held): Boolean {
        step(PlaceStep.SENDING)
        // The key is a part of the draft for this call only.
        val draft = PLACE.draft(key.thing).copy(keyId = key.thing, secret = key.key.text)
        val given = upload.givePlace(draft, before = { status -> fixed.keepSent(key.thing, PLACE, status) }, took = { held = null }, ask = ask, trips = true)
        if (given == PlaceGiven.ON_BOARD) return true
        if (given == PlaceGiven.REFUSED || given == PlaceGiven.NOT_FOR_THIS) held = null
        step(given?.step ?: if (held == null) PlaceStep.PAGE else PlaceStep.NEEDS_BLUETOOTH)
        return false
    }

    companion object {
        /** The only store with a page for trips. */
        val PLACE = HostedPlace.entries.single { it.takesTrips }

        /** A phone whose clock is further off than this sets no board. */
        const val CLOCK_OFF_S = 120L

        /** The steps that say where a sensor is. In all others something is under way. */
        private val LOOKS = setOf(
            null, PlaceStep.OFFER, PlaceStep.FULL, PlaceStep.NEEDS_UPDATE, PlaceStep.OTHER_PHONE, PlaceStep.ENDED, PlaceStep.NEEDS_NEW_KEY,
            PlaceStep.NOT_FOR_THIS, PlaceStep.TRIPS_AGREED, PlaceStep.TRIPS_ON, PlaceStep.TRIPS_FIXED, PlaceStep.TRIPS_ENDED, PlaceStep.TRIPS_HELD,
        )
        private val OPENS = setOf(PlaceStep.OFFER, PlaceStep.PAGE, PlaceStep.REFUSED, PlaceStep.NO_BROWSER, PlaceStep.NO_STORE, PlaceStep.NOT_TAKEN, PlaceStep.TRIPS_ENDED)
        private val LEAVES = setOf(PlaceStep.PAGE, PlaceStep.REFUSED, PlaceStep.NO_BROWSER, PlaceStep.NO_ANSWER, PlaceStep.NOT_TAKEN, PlaceStep.TRIPS_NOT_HERE)
    }
}
