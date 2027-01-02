package space.opensensor.setup

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import space.opensensor.data.protocol.DeviceGatt
import space.opensensor.data.sync.PlanStep
import space.opensensor.data.sync.PlanStepKind
import space.opensensor.data.sync.SetupPlan
import space.opensensor.model.StepId

/** The sensor of this run. [name] is the one of the row tapped on My devices, null when the phone resumes a known sensor. */
data class SetupCandidate(val id: String, val name: String?)

/** Where the link to the picked sensor is, as the platform sees it. */
sealed interface SetupLink {
    data object Idle : SetupLink

    data object Connecting : SetupLink

    /** INFO arrived and the identity check passed, so the platform has written the known row. */
    data class Ready(val protocol: Int?) : SetupLink

    /** The OS pairing was cancelled or the PIN was wrong. Both platforms report the two the same way. */
    data object PairingRefused : SetupLink

    /** Nobody typed the PIN within the 30 seconds of a Bluetooth pairing. Only Android can tell. */
    data object PairingTimedOut : SetupLink

    data object Unreachable : SetupLink

    /** The link owner refused the sensor's INFO for a `proto` below 3, before any known row. */
    data object UpdateFirmware : SetupLink

    /** Bluetooth is off or not allowed. */
    data object NoBluetooth : SetupLink
}

/** One message per failed phase. */
enum class SetupFailure { UPDATE_FIRMWARE, PAIRING, PAIRING_TIME, UNREACHABLE, BLUETOOTH }

/**
 * What the wizard needs from a platform. The nickname stays on the phone (`SettingsRepository`).
 * Nothing here sends a frame, every step page and its ack go through `DeviceConfigController`.
 */
interface SetupPort {
    /**
     * Opens the link to [id]. Pairing shows in the OS dialog. [name] is the one of the tapped row, which the phone may
     * save, and null when no row was tapped.
     */
    fun connect(id: String, name: String?)

    /** Ends the connection that [connect] began for [id], with its pairing. A sensor that is ready by now stays. */
    fun stop(id: String)

    fun link(id: String): Flow<SetupLink>

    /** The name the phone keeps for the sensor [id], again each time it changes. Null while none is saved. */
    fun savedName(id: String): Flow<String?>

    suspend fun nickname(id: String): String?

    suspend fun saveNickname(id: String, nickname: String?)
}

/**
 * The wizard's page. [Connect] pairs the sensor tapped on My devices. [Loading] waits for the
 * paired sensor's page 1, which the [SetupPlan] needs. [Air] shows what the new sensor measures, before any step.
 * [Step] is one step of that plan, [Done] asks for the name and opens the sensor.
 */
sealed interface SetupPage {
    data object Connect : SetupPage

    data object Loading : SetupPage

    data object Air : SetupPage

    data class Step(val id: StepId) : SetupPage

    data object Done : SetupPage
}

data class SetupUiState(
    val page: SetupPage = SetupPage.Connect,
    val selected: SetupCandidate? = null,
    /** The name the phone keeps for [selected], as it is now. */
    val savedName: String? = null,
    val pairing: Boolean = false,
    val paired: Boolean = false,
    val failure: SetupFailure? = null,
    val nickname: String = "",
    /** The person typed in the name field. Without it Done saves no name, so a saved one stays. */
    val named: Boolean = false,
    /** This run opened with [SetupPage.Air], so Back on the first step returns to it. */
    val startsWithAir: Boolean = false,
    /** The paired Thing's setup steps, null until its page 1 was read. */
    val plan: SetupPlan? = null,
    /**
     * The step pages in walk order. It keeps a step that left the plan, a Location dropped once the
     * Thing moves, so Next and Back still pass it.
     */
    val order: List<StepId> = emptyList(),
    /** Planned steps without a page, each of them a card of the settings. Their bits ride along with every ack. */
    val hidden: List<StepId> = emptyList(),
    /** Next is saving the page or writing its ack. Skip waits for it, Back leaves it and the page stays. */
    val saving: Boolean = false,
    /** The sensor did not confirm this page's step bit, the page says so and offers Retry. */
    val ackFailed: Boolean = false,
    /** The phone could not save the name, the page says so and stays. */
    val notSaved: Boolean = false,
    val askClose: Boolean = false,
    /** The board said that it is set up before any step showed, so the wizard gives way to the sensor's page. */
    val alreadySetUp: Boolean = false,
    /** The wizard ended at the sensor's page, after Later on [SetupPage.Air] or after [SetupPage.Done]. */
    val toSensor: Boolean = false,
    val closed: Boolean = false,
) {
    val nicknameValid: Boolean get() = nickname.trim().length <= SetupController.NICKNAME_MAX

    /** The plan step of this page, null off a step or once the step left the plan. */
    val step: PlanStep? get() = (page as? SetupPage.Step)?.let { plan?.step(it.id) }

    /**
     * Next is on unless the page is saving, the step is required and its fact is not on the Thing yet, or the
     * step needs a newer app. A step that left the plan passes. Done waits for a name that is not too long.
     * [mayAdvance] adds what the page's forms hold.
     */
    val canAdvance: Boolean get() = when (val p = page) {
        is SetupPage.Step -> !saving && step.let { it == null || (it.kind != PlanStepKind.UNSUPPORTED && (!it.required || it.satisfied)) }
        SetupPage.Done -> !saving && nicknameValid
        SetupPage.Connect, SetupPage.Loading, SetupPage.Air -> false
    }

    /** A board step's template label in [language], null on a page that keeps its own title. */
    fun title(language: String): String? = step?.label?.get(language)

    /** Skip shows on an optional step, and is off while Next saves. */
    val canSkip: Boolean get() = step?.skippable == true && !saving

    /** Done is reached only once every required step holds its fact. */
    val doneAllowed: Boolean get() = plan?.requiredMet != false

    /** Back shows on every step that has a page before it. Done opens the sensor instead. */
    val canGoBack: Boolean get() = (page as? SetupPage.Step)?.let { startsWithAir || order.indexOf(it.id) > 0 } == true

    /** The place of this step among the pages, from 1, and how many there are. Null off a step. */
    val place: Pair<Int, Int>? get() = (page as? SetupPage.Step)?.let { order.indexOf(it.id) + 1 to order.size }?.takeIf { it.first > 0 }

    /** The steps still to do, in walk order. */
    val left: List<StepId> get() = order.filter { plan?.step(it)?.done == false }

    /** The sensor's own name, the saved one, or the one of the tapped row while none is saved. */
    val sensorName: String? get() = savedName ?: selected?.name
}

/** Every required step holds its fact, and the app can draw each of them. */
private val SetupPlan.requiredMet: Boolean get() = steps.none { it.required && (!it.satisfied || it.kind == PlanStepKind.UNSUPPORTED) }

/**
 * Walks the [SetupPlan] of one sensor, the board template's steps merged with its page 1 record and the
 * app floors. It first pairs the sensor tapped on My devices ([pick]), then the wizard waits on Loading for the plan
 * ([onPlan]) and shows what the sensor measures (Air). [goOn] opens the first step not done, and [later] the page
 * of the sensor. A sensor that says itself that it is set up, with another phone or an older app for example, shows
 * none of it ([SetupUiState.alreadySetUp]), and its own page opens. Back goes one page but stops at the first, since
 * unpairing belongs to settings. Closing after pairing asks first, and the sensor stays added.
 *
 * Next saves the page when it has something to save, then sets the step's bit in `thing.setup_ack`
 * through `ack`, and moves on only once both are confirmed. Skip on an optional step sets the bit too.
 * Only the place, Wi-Fi and what the board requires have a page. Every other step is a card of the settings, and the
 * bits of those hidden steps are sent with every ack, so the board never asks for setup again because of one. Done
 * is reached only once every required step holds its fact. It saves the name that was typed there, sets the hidden
 * bits still clear and opens the page of the sensor.
 *
 * A resumed run ([resumeId]) reconnects silently and opens at the first step not done, without Air. It offers
 * the connection none, as one read earlier could replace a name that a scan saved since. With [goesOn] the run
 * before it already showed a step when the system ended the app, so this one goes on with the steps left, or
 * with Done, also when the board has what it needs by now. [typed] is the name the person had typed there and not saved.
 * Without a sensor, as in a page saved by an older
 * app, it closes at once.
 */
class SetupController(
    private val scope: CoroutineScope,
    private val port: SetupPort,
    private val resumeId: String? = null,
    pick: SetupCandidate? = null,
    private val goesOn: Boolean = false,
    typed: String? = null,
) {
    private val _state = MutableStateFlow(SetupUiState(nickname = typed.orEmpty(), named = typed != null))
    val state: StateFlow<SetupUiState> = _state.asStateFlow()
    private var linkJob: Job? = null
    private var nameJob: Job? = null

    init {
        when {
            resumeId != null -> {
                val candidate = SetupCandidate(resumeId, name = null)
                _state.update { it.copy(page = SetupPage.Loading, selected = candidate, paired = true) }
                pair(candidate, silent = true)
                scope.launch { port.nickname(resumeId)?.let { nickname -> _state.update { if (it.named) it else it.copy(nickname = nickname) } } }
            }
            pick != null -> pair(pick, silent = false)
            else -> finish()
        }
    }

    private fun pair(candidate: SetupCandidate, silent: Boolean) {
        _state.update { it.copy(selected = candidate, savedName = null, pairing = !silent, failure = null) }
        nameJob?.cancel()
        nameJob = scope.launch { port.savedName(candidate.id).collect { name -> _state.update { it.copy(savedName = name) } } }
        linkJob?.cancel()
        port.connect(candidate.id, candidate.name)
        linkJob = scope.launch {
            port.link(candidate.id).collect { link -> onLink(candidate, link, silent) }
        }
    }

    private suspend fun onLink(candidate: SetupCandidate, link: SetupLink, silent: Boolean) {
        val failure = when (link) {
            SetupLink.Idle, SetupLink.Connecting -> return
            is SetupLink.Ready -> if ((link.protocol ?: 0) < DeviceGatt.PROTOCOL_VERSION) SetupFailure.UPDATE_FIRMWARE else null
            SetupLink.PairingRefused -> SetupFailure.PAIRING
            SetupLink.PairingTimedOut -> SetupFailure.PAIRING_TIME
            SetupLink.Unreachable -> SetupFailure.UNREACHABLE
            SetupLink.UpdateFirmware -> SetupFailure.UPDATE_FIRMWARE
            SetupLink.NoBluetooth -> SetupFailure.BLUETOOTH
        }
        // A resumed run already waits for the plan and the forms wait for the link, so a silent failure stays quiet.
        if (silent) return
        if (failure != null) {
            _state.update { it.copy(pairing = false, failure = failure) }
            linkJob?.cancel()
            return
        }
        if (_state.value.paired) return
        val nickname = port.nickname(candidate.id).orEmpty()
        _state.update { it.copy(pairing = false, paired = true, page = SetupPage.Loading, nickname = nickname) }
    }

    /**
     * The paired Thing's plan, each time page 1 or the template changes. A null plan before the first one
     * keeps Loading, a null one later keeps the last. The first plan of a sensor tapped on My devices opens Air, and
     * the one of a resumed run the first step not done. None opens when the board says it is set up. Once a page shows,
     * the walk goes on to its end, also in the run that takes over from one the system ended ([goesOn]).
     */
    fun onPlan(plan: SetupPlan?) {
        _state.update { s ->
            if (plan == null || !s.paired || s.closed) return@update s
            if (s.page == SetupPage.Loading && plan.boardSetUp && !goesOn) return@update s.copy(alreadySetUp = true)
            val hasLocation = plan.steps.any { it.id == StepId.LOCATION } || s.page == SetupPage.Step(StepId.LOCATION)
            val (visible, hidden) = plan.steps.partition { shows(it, hasLocation) }.let { (shown, rest) -> shown.map { it.id } to rest.map { it.id } }
            val order = merge(s.order, visible, hidden, (s.page as? SetupPage.Step)?.id)
            val next = s.copy(plan = plan, order = order, hidden = hidden)
            when {
                s.page != SetupPage.Loading -> next
                resumeId == null && order.isNotEmpty() -> next.copy(page = SetupPage.Air, startsWithAir = true)
                else -> next.copy(page = firstStep(next))
            }
        }
        if (_state.value.alreadySetUp) finish(toSensor = true)
    }

    /** The first step not done, else the first one, or Done without any and in a run that [goesOn] and has all it needs. */
    private fun firstStep(s: SetupUiState): SetupPage =
        (s.left.firstOrNull() ?: s.order.firstOrNull()?.takeUnless { goesOn && s.doneAllowed })?.let(SetupPage::Step) ?: SetupPage.Done

    /** "Go on" on [SetupPage.Air]. */
    fun goOn() {
        _state.update { if (it.page == SetupPage.Air) it.copy(page = firstStep(it)) else it }
    }

    /** "Later" on [SetupPage.Air]. The page of the sensor opens, which says what is still missing. Nothing is sent. */
    fun later() {
        if (_state.value.page == SetupPage.Air) finish(toSensor = true)
    }

    fun setNickname(value: String) {
        _state.update { it.copy(nickname = value.replace('\n', ' ').take(NICKNAME_MAX + 1), named = true) }
    }

    /**
     * Next. On a step it runs [save] when the page has something to save, then sets the step's bit with
     * [ack], and moves on once both are confirmed. A refused save or an unconfirmed ack stays on the page and
     * sets [SetupUiState.ackFailed], as does a save that ends after Back left it. On Done it saves the name, sets the
     * hidden bits still clear and opens the sensor. [forms] reads the page's
     * forms live. [mayAdvance] and [waitsForWifi] are asked before the work starts and [mayMoveOn] before the page moves on.
     */
    fun next(
        save: (suspend () -> Boolean)? = null,
        ack: suspend (Collection<StepId>) -> Boolean = { true },
        forms: () -> SetupForms,
    ) {
        val s = _state.value
        val held = forms()
        if (!mayAdvance(s, held) || waitsForWifi(s, held)) return
        when (val page = s.page) {
            is SetupPage.Step -> busy(page, forms) { (save == null || save()) && acked(page, ack) }
            SetupPage.Done -> {
                if (!s.named && acks(s, page).isEmpty()) return finish(toSensor = true)
                busy(page, forms) { nameSaved(s) && (acks(s, page).isEmpty() || acked(page, ack)) }
            }
            SetupPage.Connect, SetupPage.Loading, SetupPage.Air -> Unit
        }
    }

    /** Saves the name typed on Done on the phone, and sets [SetupUiState.notSaved] when the phone could not. */
    private suspend fun nameSaved(s: SetupUiState): Boolean {
        val id = s.selected?.id ?: return false
        if (!s.named) return true
        return try {
            port.saveNickname(id, s.nickname.trim().ifEmpty { null })
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(notSaved = true) }
            false
        }
    }

    /**
     * Skips an optional step, setting its bit too. Ignored while Next saves or a form under the page
     * sends. An unsaved area does not hold it, since Skip leaves the page without its values.
     */
    fun skip(ack: suspend (Collection<StepId>) -> Boolean = { true }, forms: () -> SetupForms) {
        val s = _state.value
        val page = s.page as? SetupPage.Step ?: return
        if (!s.canSkip || forms().working) return
        busy(page, moveOn = null) { acked(page, ack) }
    }

    /**
     * Sends only the step bits again after [SetupUiState.ackFailed], the page's values are already
     * saved. It asks [mayAdvance] like Next, so an area drafted after the failed bit holds the page.
     */
    fun retryAck(ack: suspend (Collection<StepId>) -> Boolean, forms: () -> SetupForms) {
        val s = _state.value
        // The name of the last page can have changed since.
        if (s.ackFailed && s.page == SetupPage.Done) return next(ack = ack, forms = forms)
        if (!s.ackFailed || !mayAdvance(s, forms())) return
        busy(s.page, forms) { acked(s.page, ack) }
    }

    /** The bits a page sets, its own and the hidden steps' on a step, the hidden ones still clear on Done. */
    private fun acks(s: SetupUiState, page: SetupPage): List<StepId> = when (page) {
        is SetupPage.Step -> listOf(page.id) + s.hidden
        SetupPage.Done -> s.hidden.filter { s.plan?.step(it)?.acked == false }
        SetupPage.Connect, SetupPage.Loading, SetupPage.Air -> emptyList()
    }

    /** Sets the bits of [from], and marks [SetupUiState.ackFailed] when the sensor did not confirm them while still on [from]. */
    private suspend fun acked(from: SetupPage, ack: suspend (Collection<StepId>) -> Boolean): Boolean {
        val ok = ack(acks(_state.value, from))
        if (!ok) _state.update { if (it.page == from) it.copy(ackFailed = true) else it }
        return ok
    }

    /**
     * Runs [work] with Next and Skip off, and moves on when it succeeds while the wizard is still on
     * [from] and [mayMoveOn] passes for the forms [moveOn] reads. An area drafted while the bit was sent
     * keeps the page. Skip passes no forms, as nothing on the page holds it.
     */
    private fun busy(from: SetupPage, moveOn: (() -> SetupForms)?, work: suspend () -> Boolean) {
        _state.update { it.copy(saving = true, ackFailed = false, notSaved = false) }
        scope.launch {
            val ok = try {
                work()
            } finally {
                _state.update { it.copy(saving = false) }
            }
            if (ok && _state.value.page == from && (moveOn == null || mayMoveOn(_state.value, moveOn()))) {
                if (from == SetupPage.Done) finish(toSensor = true) else advance()
            }
        }
    }

    private fun advance() {
        val s = _state.value
        val at = (s.page as? SetupPage.Step)?.id ?: return
        val next = s.order.getOrNull(s.order.indexOf(at) + 1)
        when {
            next != null -> _state.update { it.copy(page = SetupPage.Step(next)) }
            s.doneAllowed -> _state.update { it.copy(page = SetupPage.Done) }
        }
    }

    /** One page back. On the first page it asks to close instead. */
    fun back() {
        val s = _state.value
        val before = (s.page as? SetupPage.Step)?.let { s.order.getOrNull(s.order.indexOf(it.id) - 1) }
        when {
            before != null -> _state.update { it.copy(page = SetupPage.Step(before), ackFailed = false, notSaved = false) }
            s.canGoBack -> _state.update { it.copy(page = SetupPage.Air, ackFailed = false, notSaved = false) }
            else -> requestClose()
        }
    }

    /**
     * The arrow of the bar and the system back. On Done it does what the button does, so a typed name is never lost,
     * and it leaves without that once the page said that something failed. Elsewhere it is [requestClose].
     */
    fun leave(ack: suspend (Collection<StepId>) -> Boolean = { true }, forms: () -> SetupForms) {
        val s = _state.value
        when {
            s.page != SetupPage.Done || s.notSaved || s.ackFailed || !s.nicknameValid -> requestClose()
            else -> next(ack = ack, forms = forms)
        }
    }

    /** Closes at once before pairing. After pairing it asks first, and on Done, where nothing is left to do, the sensor opens. */
    fun requestClose() {
        val s = _state.value
        when {
            s.page == SetupPage.Done -> finish(toSensor = true)
            s.paired -> _state.update { it.copy(askClose = true) }
            else -> finish()
        }
    }

    fun dismissClose() {
        _state.update { it.copy(askClose = false) }
    }

    /**
     * Leaves the wizard, [toSensor] for the page of the sensor. A paired sensor stays added, and one that still pairs
     * is let go, as it can be the wrong one.
     */
    fun finish(toSensor: Boolean = false) {
        linkJob?.cancel()
        _state.value.let { s -> if (s.pairing && !s.paired) s.selected?.let { port.stop(it.id) } }
        nameJob?.cancel()
        _state.update { it.copy(pairing = false, askClose = false, toSensor = toSensor, closed = true) }
    }

    /** Connects the same sensor again after a failure. */
    fun retry() {
        val s = _state.value
        if (s.page != SetupPage.Connect || s.failure == null) return
        s.selected?.let { pair(it, silent = false) }
    }

    companion object {
        const val NICKNAME_MAX = space.opensensor.settings.NICKNAME_MAX

        /**
         * The steps with a page. The place, Wi-Fi and what a board requires. Mobility folds into Location when both are
         * planned. The name has its field on Done, and every other step is a card of the settings (`DeviceSection.of`).
         */
        internal fun shows(step: PlanStep, hasLocation: Boolean = false): Boolean = when (step.id) {
            StepId.LOCATION, StepId.WIFI -> true
            StepId.MOBILITY -> !hasLocation
            else -> step.required
        }

        /**
         * The walk order after a new plan. The [old] order keeps its places, less steps that are now
         * hidden (but never [current]), and a newly [visible] step goes right after the step before it in
         * the plan, or first.
         */
        internal fun merge(old: List<StepId>, visible: List<StepId>, hidden: List<StepId>, current: StepId?): List<StepId> {
            val order = old.filterTo(ArrayList()) { it !in hidden || it == current }
            visible.forEachIndexed { index, id ->
                if (id in order) return@forEachIndexed
                val before = visible.subList(0, index).lastOrNull { it in order }
                order.add(before?.let { order.indexOf(it) + 1 } ?: 0, id)
            }
            return order
        }
    }
}
