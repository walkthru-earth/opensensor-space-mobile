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
import space.opensensor.data.protocol.UploadTestResult

/** What [HostedPlaceController] needs of the phone. Without it the app has no button and asks the desk nothing. */
class HostedPlacePorts(
    val desk: PlaceDesk,
    val receipts: PlaceReceipts,
    /** "Show public sensors", which turns off every request of the app to the internet, so these too. */
    val allowed: Flow<Boolean>,
)

/** Where a person is on the way to a place. Each one that waits for the person has one next tap. */
enum class PlaceStep {
    /** The desk is open. The tap opens its page ([HostedPlaceController.openPage]). */
    OFFER,

    /** The places of today are given. */
    FULL,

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

    /** The desk gave no key and does not say why. The page can be opened again, with the same receipt. */
    REFUSED,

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

    /** The place of this sensor gave out its key before, and it has ended. */
    ENDED,

    /** The sensor has its place and its upload is on. */
    ON,
}

/** What the card shows of [step]. [end] are the characters that the page shows too. It holds no receipt, link or key. */
data class HostedPlaceState(val step: PlaceStep? = null, val end: String = "")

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
    /** The state of the card as it is drawn, and the one that holds right now. */
    private val drawn: Flow<DeviceConfigUiState>,
    private val now: () -> DeviceConfigUiState,
    private val upload: DeviceUploadController,
    /** Opens the normal question of the upload card. */
    private val ask: (UploadQuestion) -> Unit,
    /** Where the steps go. Only this class writes it. */
    private val state: MutableStateFlow<HostedPlaceState>,
) {

    private class Held(val thing: String, val key: PlaceKey)

    private var held: Held? = null

    /** The sensor that [state] and [held] are about. It stays while the link is gone. */
    private var of: String? = null

    /** The one request or write that runs, or the pause before the next. */
    private var job: Job? = null

    private val shown = MutableStateFlow(false)

    /** The sensor whose first file needs no watch, as this phone has no try of it that reached the board. */
    private var unwatched: String? = null

    /** The app left the front while the page was open. */
    private var pageLeft = false

    init {
        scope.launch {
            drawn.map { it.snapshot.info?.thing }.distinctUntilChanged().collect { thing -> if (thing != null && thing != of) start(thing) }
        }
        scope.launch {
            combine(shown, drawn.map(::candidate).distinctUntilChanged(), ports.allowed) { shown, thing, allowed -> thing.takeIf { shown && allowed } }
                .distinctUntilChanged().collectLatest { thing -> if (thing != null) look(thing) }
        }
        scope.launch { drawn.map(::given).distinctUntilChanged().collect { if (it) leave() } }
        scope.launch { ports.allowed.distinctUntilChanged().collect { if (!it) stop() } }
        scope.launch {
            drawn.map { it.snapshot.info?.thing to it.upload }.distinctUntilChanged().collect { (thing, upload) -> if (thing != null) settle(thing, upload) }
        }
    }

    /** The upload card came on the screen or left it. */
    fun show(shown: Boolean) {
        this.shown.value = shown
        if (!shown && state.value.step in ENDS) step(null)
    }

    /** Another sensor. Nothing of the last one goes to it. */
    private fun start(thing: String) {
        job?.cancel()
        job = null
        held = null
        pageLeft = false
        of = thing
        state.value = HostedPlaceState(end = HostedPlace.endOf(thing))
    }

    /** The person turned the requests to the internet off. A key that is here already needs none. */
    private fun stop() {
        if (held != null) return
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

    /** The sensor that could have a place now, or null. An own store that lost its keys is still an own store. */
    private fun candidate(s: DeviceConfigUiState): String? {
        val target = s.upload.stored ?: return null
        if (s.upload.supported != true || !s.location.fixedInPlace || target.publicEndpoint == null) return null
        val free = !target.hasTarget || (ours(s) && (target.complete != true || ended(s.upload.status)))
        return s.snapshot.info?.thing?.takeIf { free && UUID.matches(it) }
    }

    /** The board was read in full and is no [candidate]. A link that is gone says nothing about it. */
    private fun given(s: DeviceConfigUiState): Boolean = s.ready && s.snapshot.info?.thing != null && s.upload.stored != null && !s.upload.working && s.location.page != null && candidate(s) == null

    /** The board holds the settings of this place. */
    private fun ours(s: DeviceConfigUiState): Boolean {
        val thing = s.snapshot.info?.thing ?: return false
        return s.upload.stored?.holds(ports.desk.place.draft(thing)) == true
    }

    private fun ended(status: UploadStatus?): Boolean = status?.err == UploadError.AUTH && status.code == KEY_ENDED

    /** Asks once whether the desk is open. A step that is under way stays. */
    private suspend fun look(thing: String) {
        if (job?.isActive == true || state.value.step !in LOOKS) return
        // Without its receipt a try cannot go on, and a new receipt gets no key for a day.
        val started = (ports.receipts.find(thing) ?: return).kept != null
        // The key ended after the first file, so the receipt is gone too and the desk has no new key.
        if (ended(upload.state.value.status) && !started) return step(PlaceStep.ENDED)
        // Somebody who said yes already gets the key whatever the desk says about itself, and the yes ends after an hour.
        if (started) return step(PlaceStep.PAGE)
        val desk = ports.desk.state()
        if (of != thing || job?.isActive == true || state.value.step !in LOOKS) return
        step(
            when (desk) {
                DeskState.OPEN -> PlaceStep.OFFER
                DeskState.FULL -> PlaceStep.FULL
                DeskState.CLOSED, DeskState.UNKNOWN -> null
            },
        )
    }

    /**
     * Opens the page where the person says yes, in the browser of the phone. [open] gets the link and gives false when no app
     * took it. It must not keep, show or log the link. The receipt is in the store before.
     */
    fun openPage(language: PlaceLanguage, open: (link: String) -> Boolean) {
        val thing = of ?: return
        if (job?.isActive == true && state.value.step !in PAUSES) return
        job?.cancel()
        // A key that the board did not take ends with the next yes.
        held = null
        job = scope.launch {
            val kept = ports.receipts.findOrMake(thing) ?: return@launch step(PlaceStep.NO_STORE)
            step(PlaceStep.PAGE)
            val opened = try {
                open(ports.desk.place.page(thing, kept.receipt, language))
            } catch (_: Exception) {
                // The message of the phone can hold the link.
                false
            }
            if (!opened) step(PlaceStep.NO_BROWSER)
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
        if (job?.isActive == true && state.value.step !in PAUSES) return
        job?.cancel()
        pageLeft = false
        job = scope.launch {
            step(PlaceStep.ASKING)
            // First, as the desk gives the key once and the board takes it over paired Bluetooth only. A phone that was in
            // the browser may need a moment for its link.
            withTimeoutOrNull(LINK_WAIT_MS) { drawn.first { it.carriesTo(thing) } }
            val link = now()
            if (!link.carriesTo(thing)) return@launch step(if (link.ready && link.overBle && link.snapshot.config != null) PlaceStep.NEEDS_PAIRING else PlaceStep.NEEDS_BLUETOOTH)
            val key = held?.takeIf { it.thing == thing } ?: keyOf(thing) ?: return@launch
            give(key)
        }
    }

    private fun DeviceConfigUiState.carriesTo(thing: String): Boolean = ready && uploadSecretsAllowed && snapshot.info?.thing == thing

    /** Asks the desk until it says something. Null when that is no key, and then [state] says what. */
    private suspend fun keyOf(thing: String): Held? {
        if (!ports.allowed.first()) {
            step(null)
            return null
        }
        val found = ports.receipts.find(thing)
        val kept = found?.kept
        if (found == null) {
            step(PlaceStep.NO_STORE)
            return null
        }
        if (kept == null) {
            step(PlaceStep.OFFER)
            return null
        }
        for (pause in PAUSES_S + null) {
            step(PlaceStep.ASKING)
            val (next, wait) = when (val answer = ports.desk.key(thing, kept.receipt)) {
                is KeyAnswer.Given -> return Held(thing, answer.key).also { held = it }
                KeyAnswer.Refused -> PlaceStep.REFUSED to null
                KeyAnswer.Wrong -> PlaceStep.FAULT to null
                KeyAnswer.Slow -> if (pause == null) PlaceStep.NO_ANSWER to null else PlaceStep.SLOW to maxOf(pause, SLOW_S)
                KeyAnswer.Nothing -> if (pause == null) PlaceStep.NO_ANSWER to null else PlaceStep.WAITING to pause
            }
            step(next)
            delay((wait ?: return null) * 1_000)
        }
        return null
    }

    private suspend fun give(key: Held) {
        step(PlaceStep.SENDING)
        // The key is a part of the draft for this call only.
        val draft = ports.desk.place.draft(key.thing).copy(keyId = key.thing, secret = key.key.text)
        val given = upload.givePlace(draft, before = { status -> keepSent(key.thing, status) }, took = { held = null }, ask = ask)
        step(
            when (given) {
                PlaceGiven.NOT_NOW -> PlaceStep.SENSOR_BUSY
                PlaceGiven.TEST_WAITS -> PlaceStep.TEST_WAITS
                PlaceGiven.NEEDS_BLUETOOTH -> PlaceStep.NEEDS_BLUETOOTH
                PlaceGiven.NEEDS_PAIRING -> PlaceStep.NEEDS_PAIRING
                PlaceGiven.NOT_FOR_THIS -> PlaceStep.NOT_FOR_THIS
                PlaceGiven.REFUSED -> PlaceStep.NOT_TAKEN
                PlaceGiven.ON_BOARD -> null
                PlaceGiven.ON -> PlaceStep.ON
                // The link ended. What the board has shows with the next one.
                null -> if (held == null) null else PlaceStep.NEEDS_BLUETOOTH
            },
        )
        if (given == PlaceGiven.REFUSED || given == PlaceGiven.NOT_FOR_THIS) held = null
    }

    private suspend fun keepSent(thing: String, status: UploadStatus): Boolean {
        val kept = ports.receipts.find(thing)?.kept ?: return false
        unwatched = null
        return ports.receipts.keep(thing, kept.copy(sent = PlaceTry.Sent(status.lastOk, status.test?.at)))
    }

    /** Deletes the receipt once page 11 shows the first file at this place after the key went there. */
    private suspend fun settle(thing: String, upload: DeviceUploadState) {
        val status = upload.status ?: return
        if (unwatched == thing) return
        if (status.lastOk == null && status.test?.result != UploadTestResult.OK) return
        if (upload.stored?.holds(ports.desk.place.draft(thing)) != true) return
        val found = ports.receipts.find(thing) ?: return
        val sent = found.kept?.sent
        if (sent == null) {
            unwatched = thing
            return
        }
        val file = later(status.lastOk, sent.lastOk)
        val test = status.test?.takeIf { it.result == UploadTestResult.OK }?.at
        if (file || later(test, sent.testAt)) ports.receipts.remove(thing)
    }

    private fun later(now: Long?, then: Long?): Boolean = now != null && (then == null || now > then)

    companion object {
        /** The word of the gateway for a key that has ended. */
        const val KEY_ENDED = "InvalidAccessKeyId"

        /** The pauses between the requests after no answer. Together they stay well within the hour of a yes. */
        val PAUSES_S = listOf(5L, 15L, 45L, 120L, 300L)
        const val SLOW_S = 60L
        const val LINK_WAIT_MS = 10_000L

        /** The steps in which the next request waits and a tap sends it at once. */
        private val PAUSES = setOf(PlaceStep.WAITING, PlaceStep.SLOW)

        /** The last words of a way, which stay until the card leaves the screen. */
        private val ENDS = setOf(PlaceStep.ON, PlaceStep.NOT_FOR_THIS)

        /** The steps in which a card that opens asks the desk again. In all others something is under way. */
        private val LOOKS = setOf(null, PlaceStep.OFFER, PlaceStep.FULL, PlaceStep.ENDED)
        private val UUID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    }
}
