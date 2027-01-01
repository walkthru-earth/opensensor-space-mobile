package space.opensensor.device

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import space.opensensor.data.DeviceMessage
import space.opensensor.data.ble.DeviceBusyException
import space.opensensor.data.ble.DeviceErrorException
import space.opensensor.data.ble.InvalidConfigException
import space.opensensor.data.ble.NotAllowedOnLinkException
import space.opensensor.data.ble.SecretNeedsBluetoothException
import space.opensensor.data.protocol.CaChange
import space.opensensor.data.protocol.CollectionState
import space.opensensor.data.protocol.ConfigFields
import space.opensensor.data.protocol.ConfigPatch
import space.opensensor.data.protocol.CreateOnly
import space.opensensor.data.protocol.ParquetVerify
import space.opensensor.data.protocol.S3Style
import space.opensensor.data.protocol.ThingMobility
import space.opensensor.data.protocol.UploadAction
import space.opensensor.data.protocol.UploadDraft
import space.opensensor.data.protocol.UploadField
import space.opensensor.data.protocol.UploadKind
import space.opensensor.data.protocol.UploadPlan
import space.opensensor.data.protocol.UploadRequests
import space.opensensor.data.protocol.UploadRules
import space.opensensor.data.protocol.UploadState
import space.opensensor.data.protocol.UploadStatus
import space.opensensor.data.protocol.UploadTarget
import space.opensensor.data.protocol.UploadTest
import space.opensensor.data.protocol.UploadTestState
import space.opensensor.data.protocol.sha256Hex
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * The Cloud upload card's logic, hosted by [DeviceConfigController]. It reads pages 8 to 12, keeps
 * the open form, sends each request of an [UploadPlan] in order and reads the target back, and runs
 * the test, retry, on and forget actions.
 *
 * The app sends nothing that starts an upload or a test at a place of Walkthru.Earth before the owner said yes to
 * that place. Two rules here hold it for every path. [begin] is the only way to turn upload on, test or retry, and
 * asks for the target it just read. A commit that names such a place waits for a test on the board to end
 * ([testInTheWay]) and turns upload off in the same request ([planOf]). A commit of another phone can still land
 * between the last read and the request, so a turn on is checked once more after it ([run], [settle]).
 *
 * `up.forget=1` reaches this class only after the controller's confirmation. A secret reaches it only on Save, from
 * the card's memory, and is never kept in [state].
 */
internal class DeviceUploadController(
    private val scope: CoroutineScope,
    private val source: DeviceConfigSource,
    private val ui: () -> DeviceConfigUiState,
    private val ownerProvider: () -> String?,
    /** The page of the owner from the site, empty for none, null while the site is not read. */
    private val ownerPage: () -> String?,
    private val location: () -> DeviceLocationState,
    /** What the phone knows of the two stores for the sensor of this link. */
    private val stores: () -> StoreChoice,
    /** Notes the store that took a file, from what was just read and the commits sent since page 8 ([StoreKeeper.watch]). */
    private val watch: suspend (DeviceUploadState, Int) -> Unit,
    /** Reads page 1 now, for [begin]. Null when it cannot be read. */
    private val freshLocation: suspend () -> DeviceLocationState?,
    private val nowEpochS: () -> Long,
    private val time: TimeSource,
    private val notify: (DeviceConfigNotice) -> Unit,
) {
    private val _state = MutableStateFlow(DeviceUploadState())
    val state: StateFlow<DeviceUploadState> = _state.asStateFlow()

    private fun thing(): String? = ui().snapshot.info?.thing

    private var testJob: Job? = null
    private val jobs = mutableListOf<Job>()

    /**
     * Counts links. A job started on one link writes its outcome, and cleans up its draft, only
     * while [generation] is still the one it started with, so a late answer never reaches a new link.
     */
    private var generation = 0

    /** The board answered page 8 on this link, so it has the upload pages. */
    private var showedPages = false

    /** A save that still waits for page 11 ([testInTheWay]). Nothing has left, so [close] ends it. */
    private var waitingSave: Job? = null

    /**
     * The plan of the open form left for the board, and it is not known yet whether the board stored it. A refusal or a
     * good read of the target settles it, and a form opened anew was never sent.
     */
    private var sentUnsettled = false

    /**
     * The open form of a link that ended, and its sensor. The change from Wi-Fi to Bluetooth ends one in the middle
     * of typing. The first good read of the same sensor opens it again ([refresh]). A form holds no key, so the keys
     * are typed again. In memory only.
     */
    private class KeptForm(val of: String, val form: UploadForm)

    private var keptForm: KeptForm? = null

    /** The sensor whose form was opened last, as the link no longer says it when it ends. */
    private var formOf: String? = null

    /** A turn on whose read back has not shown yet that the board uploads to [target], on the sensor [of]. */
    private class Unchecked(val of: String?, val target: UploadTarget, val since: TimeMark)

    /**
     * Set right before `up.on=1` leaves, until a target read is the one agreed to, upload is off, or
     * [UNCHECKED_MAX] passed, as a target that differs later is more likely the owner's own change. It outlives a
     * link, so one that drops in between is settled by the first good read of the next ([settle]). In memory only.
     */
    private var unchecked: Unchecked? = null

    /** The sensor of this link, for [Unchecked]. */
    private fun sensor(): String? = ui().snapshot.let { it.info?.thing ?: it.address }

    private val shown = MutableStateFlow(false)

    init {
        scope.launch {
            combine(shown, _state.map { it.moves }) { shown, moves -> shown && moves }.distinctUntilChanged().collectLatest { if (it) follow() }
        }
    }

    /** The card came on the screen or left it. Only while it shows does [follow] read. */
    fun show(shown: Boolean) {
        this.shown.value = shown
    }

    /**
     * Reads page 11 again while the uploader moves on by itself ([DeviceUploadState.moves]), as the board pushes none
     * of it. The pauses grow from [FOLLOW_FIRST_MS] to [FOLLOW_MAX_MS], and reach to the next try of a board that backs
     * off, or to the time that files at rest wait for. A read waits until nothing else uses the link. One that a tap, a new link or another read overtook is
     * dropped, and a failed one changes nothing. A start that page 11 does not show yet ends after [START_READS] answers
     * that still say so, or after [START_TRIES] tries on a board that gives none.
     */
    private suspend fun follow() {
        var pause = FOLLOW_FIRST_MS
        var unstarted = 0
        var startTries = 0
        while (true) {
            delay(pause)
            source.snapshot.first { DeviceConfigUiState(it).canDisrupt }
            val gen = generation
            val before = _state.value.status
            // On the controller's scope, so a card that leaves the screen cuts off no reply of the board.
            val fresh = scope.async { peekQuietly() }.await()
            if (fresh != null) update(gen) { if (it.status === before && it.moves) it.copy(status = fresh) else it }
            // The status that counts now, which is not [fresh] when that one was dropped.
            val now = _state.value.status
            if (now?.state == UploadState.OFF || now?.state == UploadState.STOPPED) {
                if (fresh != null && now == fresh) unstarted++
                if (unstarted >= START_READS || ++startTries >= START_TRIES) return
            }
            pause = (pause * 2).coerceAtMost(FOLLOW_MAX_MS)
            // An old wait is over by now, so only a status from this round makes the next one.
            if (now?.state == UploadState.BACKOFF && (fresh != null || now !== before)) pause = maxOf(pause, ((now.retrySeconds ?: 0) + 1) * 1_000L)
            // This can take days, so a read of something else that brings another status ends it.
            val rest = now?.takeIf { it.state == UploadState.IDLE }?.let { s -> nowEpochS().let { at -> s.waitsUntil(at)?.minus(at) } } ?: 0
            if (rest > 0) withTimeoutOrNull(rest * 1_000) { _state.first { it.status !== now } }
        }
    }

    private suspend fun peekQuietly(): UploadStatus? = try {
        source.peekUploadStatus()
    } catch (_: Exception) {
        // A read that timed out by itself ends here too. Only a cancel of this job goes on.
        currentCoroutineContext().ensureActive()
        null
    }

    /** A new link, or none. Nothing read from the last one is kept, but for [unchecked] and [keptForm]. */
    fun reset() {
        val s = _state.value
        // A plan that left may have stored its target already, so its form does not open again.
        if (sentUnsettled) {
            keptForm = null
        } else if (s.form != null) {
            keptForm = formOf?.let { KeptForm(it, s.form.copy(checked = false)) }
        }
        sentUnsettled = false
        generation++
        showedPages = false
        testJob?.cancel()
        testJob = null
        waitingSave = null
        jobs.forEach { it.cancel() }
        jobs.clear()
        _state.value = DeviceUploadState()
    }

    /** Runs [block] on [scope] for the current link only. Its state writes go through [update]. */
    private fun launchOnLink(block: suspend (gen: Int) -> Unit): Job {
        val gen = generation
        val job = scope.launch { block(gen) }
        jobs += job
        job.invokeOnCompletion { jobs.remove(job) }
        return job
    }

    /**
     * Writes [change] to the state only while [gen] is the current link. The counts of taken and refused files and the time
     * that files wait for belong to the target they were read with, and so does the last error. So a change that brings another one starts without them, and only a new read sets them.
     */
    private fun update(gen: Int, change: (DeviceUploadState) -> DeviceUploadState) {
        if (gen != generation) return
        val before = _state.value
        val after = change(before)
        val sameTarget = after.stored?.gen == before.stored?.gen
        _state.value = (if (sameTarget) after else change(before.copy(status = before.status?.copy(taken = null, refused = null, waitUntil = null, err = null, code = null)))).keepingSourceAsked()
    }

    /**
     * Remembers in the open form that the board asked for the original data link, so the field stays
     * when a later page 11 read fails and drops the answer.
     */
    private fun DeviceUploadState.keepingSourceAsked(): DeviceUploadState {
        val open = form ?: return this
        return if (status?.collection == CollectionState.NO_SOURCE_URL) copy(form = open.copy(sourceAsked = true)) else this
    }

    /**
     * What one read of the upload pages said. [target] is null when the board says it has none. [off] only when it
     * clearly does not upload ([uploadIsOff]), so false as well when page 11 could not be read.
     */
    class Reading(val target: UploadTarget?, val off: Boolean)

    /**
     * The target the board holds now, read for a change to Moving ([TripRule]). Another read or change that runs ends
     * first, as its answer is from before the tap. Null when the target could not be read within [TARGET_WAIT_MS].
     */
    suspend fun readNow(): Reading? {
        val gen = generation
        var reading: Reading? = null
        var mine = false
        withTimeoutOrNull(TARGET_WAIT_MS) {
            while (!mine) {
                _state.first { !it.working && !it.testing }
                if (gen != generation) return@withTimeoutOrNull
                mine = refresh { reading = it }
            }
        }
        return reading
    }

    /**
     * Reads pages 8, 9, 10, 12 and 11. The open form stays, so a refresh never drops typing. [seen] gets the target as
     * soon as it is read, and again with page 11. A board without the pages gets no
     * card, but that is no proof ([DeviceConfigSource.readUploadTarget]), and once a link showed them a board
     * that has none any more is a failed read. False while another read or change runs, and then nothing is read.
     */
    suspend fun refresh(seen: (Reading) -> Unit = {}): Boolean {
        val s = _state.value
        if (s.working || s.testing) return false
        val gen = generation
        _state.value = s.copy(working = true, result = null)
        try {
            var target = source.readWhenFree { source.readUploadTarget() }
            if (target == null) {
                check(!showedPages) { "the upload pages are gone" }
                if (gen == generation) keptForm = null
                update(gen) { DeviceUploadState(supported = false) }
                seen(Reading(null, off = false))
                return true
            }
            if (gen == generation) {
                showedPages = true
                sentUnsettled = false
            }
            val settled = settle(gen, target)
            if (settled == DeviceUploadResult.OFF_AGAIN) target = target.copy(on = false)
            seen(Reading(target, off = false))
            val status = source.readWhenFree { source.readUploadStatus() }
            val kept = keptForm?.takeIf { it.of == sensor() }?.form
            if (gen == generation) keptForm = null
            update(gen) {
                it.copy(
                    form = it.form ?: kept,
                    supported = true,
                    working = false,
                    stale = settled == DeviceUploadResult.MAY_BE_ON,
                    stored = target,
                    status = status,
                    ownerProvider = ownerProvider(),
                    thing = thing(),
                    nowEpochS = nowEpochS(),
                    result = settled,
                )
            }
            seen(Reading(target, uploadIsOff(target, status)))
        } catch (_: Exception) {
            // What an earlier read said may no longer hold, another link can have changed it.
            update(gen) { it.copy(working = false, stale = it.stored != null, result = DeviceUploadResult.READ_FAILED) }
            // A read that timed out by itself ends here too. Only a cancel of this job goes on.
            currentCoroutineContext().ensureActive()
        }
        return true
    }

    /** Opens the target form, on the stored target when the app knows its kind. */
    fun open() {
        val s = _state.value
        if (s.supported != true || s.working || s.form != null) return
        val stored = s.stored?.takeIf { it.hasTarget }
        val thing = thing()
        val preset = UploadPreset.of(stored, thing)
        formOf = sensor()
        sentUnsettled = false
        val draft = when (preset) {
            null -> null
            // Its values are the app's, so a page the owner changed since shows here and goes with Save.
            UploadPreset.HOSTED -> preset.applyTo(null, stored, thing, ownerPage(), stores().chosen(stored))
            else -> stored?.let(UploadDraft::of)
        }
        _state.value = s.copy(form = UploadForm(preset, draft), result = null, rejected = null, ownerProvider = ownerProvider(), thing = thing, nowEpochS = nowEpochS()).keepingSourceAsked()
    }

    fun choosePreset(preset: UploadPreset) {
        val s = _state.value
        val form = s.form ?: return
        if (s.working || preset == form.preset) return
        if (preset == UploadPreset.HOSTED && HostedRefusal.of(s.stored, location()) != null) return
        var draft = preset.applyTo(form.draft, s.stored, s.thing, ownerPage(), stores().chosen(s.stored)) ?: return
        if (preset == UploadPreset.AWS && '.' in draft.bucket) draft = draft.copy(style = S3Style.PATH)
        _state.value = s.copy(form = form.copy(preset = preset, draft = draft), rejected = null)
    }

    /** The form of [UploadPreset.HOSTED] takes the values of the store that is chosen now. Nothing is sent. */
    fun followStore() {
        val s = _state.value
        val form = s.form?.takeIf { it.preset == UploadPreset.HOSTED } ?: return
        val place = stores().chosen(s.stored)
        if (s.working || form.draft?.let(HostedPlace::of) == place) return
        val draft = UploadPreset.HOSTED.applyTo(form.draft, s.stored, s.thing, ownerPage(), place) ?: return
        _state.value = s.copy(form = form.copy(draft = draft, checked = false), rejected = null)
    }

    /**
     * Drafts one value as typed. Nothing is trimmed, a stray space shows as a problem instead. The values of
     * [UploadPreset.HOSTED] are fixed.
     */
    fun edit(field: UploadField, value: String) {
        val s = _state.value
        val form = s.form ?: return
        val draft = form.draft ?: return
        if (s.working || form.preset == UploadPreset.HOSTED) return
        var next = draft.with(field, value)
        // AWS takes the virtual style unless a dot in the bucket name breaks its certificate.
        if (form.preset == UploadPreset.AWS && field == UploadField.BUCKET) next = next.copy(style = if ('.' in value) S3Style.PATH else S3Style.VIRTUAL)
        _state.value = s.copy(form = form.copy(draft = next), rejected = s.rejected?.takeIf { it != field })
    }

    fun editCa(change: CaChange) {
        val s = _state.value
        val form = s.form ?: return
        val draft = form.draft ?: return
        if (s.working || form.preset == UploadPreset.HOSTED) return
        _state.value = s.copy(form = form.copy(draft = draft.copy(ca = change)), rejected = s.rejected?.takeIf { it != UploadField.CA })
    }

    /**
     * Leaves the form. No draft outlives its plan, as a plan discards its own on the link it held,
     * and the board drops one it could not reach with that link or after five minutes. A save that still
     * waits ends with it. One that left goes on, as the board may hold it already.
     */
    fun close() {
        val s = _state.value
        val waiting = waitingSave
        if (s.form == null || (s.working && waiting == null)) return
        waitingSave = null
        waiting?.cancel()
        _state.value = s.copy(form = null, rejected = null, result = null, working = false)
    }

    /**
     * Save. Checks the form with the firmware rules, then sends each request of the plan in order,
     * the commit last, and reads the target back. A refusal before the commit discards the draft, so
     * the stored target stays as it was. A request with no answer that page 8 and one resend do not
     * settle (see [send]), or a failed read after the commit, leaves the outcome unknown,
     * [DeviceUploadResult.NOT_CONFIRMED], and a failed read marks the card [DeviceUploadState.stale].
     * A save at a place of Walkthru.Earth first asks whether a test is in the way ([testInTheWay]).
     * True when the phone found nothing to fix in the form. The card drops the typed keys once the plan leaves
     * ([DeviceUploadState.plansSent]), and keeps them while the phone stops it.
     */
    fun save(secrets: UploadSecrets): Boolean {
        val s = _state.value
        val form = s.form ?: return false
        val base = form.draft ?: return false
        val link = ui()
        if (s.working || s.testing || !link.canEdit || link.snapshot.syncRunning) {
            notify(DeviceConfigNotice.Device(DeviceMessage.Busy))
            return false
        }
        // Also for the values of the gateway typed by hand. The card says why and has no Save then.
        if (UploadPreset.atGateway(base) && HostedRefusal.of(s.stored, location()) != null) return false
        // A sensor ID is never in both stores. The card says why here too.
        val place = HostedPlace.of(base)
        if (notesMissing(place)) {
            notify(DeviceConfigNotice.Device(DeviceMessage.Busy))
            return false
        }
        if (atOtherStore(place)) return false
        val sent = s.draftWith(secrets) ?: return false
        val now = nowEpochS()
        val provider = ownerProvider()
        val plan = planOf(sent, s.storedForForm, provider, now)
        if (plan is UploadPlan.Invalid) {
            _state.value = s.copy(form = form.copy(checked = true), ownerProvider = provider, nowEpochS = now)
            return false
        }
        plan as UploadPlan.Ready
        keysStopped(plan)?.let {
            _state.value = s.copy(result = it)
            return false
        }
        _state.value = s.copy(working = true, result = null, rejected = null, ownerProvider = provider, nowEpochS = now)
        launchOnLink { gen ->
            if (UploadPreset.atWalkthru(sent)) {
                waitingSave = currentCoroutineContext()[Job]
                val status = freshStatus()
                waitingSave = null
                // The pairing can have changed while it waited.
                val stop = testInTheWay(status) ?: keysStopped(plan)
                // The board can have sent its first file since the card was read.
                watch(_state.value.copy(status = status), 0)
                val other = atOtherStore(place)
                update(gen) { it.copy(status = it.status.readBack(status), working = stop == null && !other, result = stop) }
                if (stop != null || other) return@launchOnLink
            }
            sentUnsettled = true
            update(gen) { it.copy(plansSent = it.plansSent + 1) }
            var byGen = false
            val unanswered = try {
                byGen = send(plan, gen)
                false
            } catch (e: CancellationException) {
                throw e
            } catch (_: UnansweredException) {
                true
            } catch (e: Exception) {
                val (result, field) = failure(e, carried = plan.carriedKeys)
                if (gen == generation) sentUnsettled = false
                val reread = readAfter(result)
                update(gen) {
                    it.copy(
                        working = false,
                        result = result,
                        rejected = field,
                        form = it.form?.copy(checked = true),
                        stale = it.stale || (reread != null && reread.first == null),
                        stored = reread?.first ?: it.stored,
                        status = if (reread == null) it.status else it.status.readBack(reread.second),
                    )
                }
                return@launchOnLink
            }
            val target = readTargetQuietly()
            // A commit counted from `gen` alone is this Save's only when the target holds what it sent,
            // as another link may have committed while the board held no draft of this phone.
            val confirmed = !unanswered && target != null && target.complete == true && target.kind == base.kind &&
                (base.kind != UploadKind.S3 || target.flavor == base.flavor) && (!byGen || target.holds(sent))
            // The owner chose this target after the one agreed to before.
            if (confirmed && gen == generation) {
                unchecked = null
                sentUnsettled = false
            }
            val status = readStatusQuietly()
            // This commit turned upload off, so what went up while it was on its way went to the target before. One that is
            // not confirmed may be the commit of another phone alone, so then no commit is expected and a higher `gen` counts nothing.
            if (place != null && target?.on == false && status != null && gen == generation) {
                _state.value.let { watch(it.copy(stored = it.stored?.copy(on = false), status = status), if (confirmed) 1 else 0) }
            }
            update(gen) {
                it.copy(
                    working = false,
                    stale = target == null,
                    stored = target ?: it.stored,
                    status = it.status.readBack(status),
                    form = if (confirmed) null else it.form,
                    // The test belonged to the target it ran on.
                    test = null,
                    result = when {
                        !confirmed -> DeviceUploadResult.NOT_CONFIRMED
                        s.stored?.on == true && target.on == false -> DeviceUploadResult.SAVED_OFF
                        else -> DeviceUploadResult.SAVED
                    },
                )
            }
        }
        return true
    }

    /** A file of this sensor went to one of the two stores, and [place] is the other one. */
    private fun atOtherStore(place: HostedPlace?): Boolean = place != null && stores().used.let { it != null && it != place }

    /** The phone has not read yet where this sensor belongs, which takes a moment. */
    private fun notesMissing(place: HostedPlace?): Boolean = place != null && thing() != null && !stores().loaded

    /**
     * Gives the board the place of [draft], which has its key, and turns upload on there. The key came from the desk
     * only after a yes to all of this on its page, so it counts as the answer to the question of [begin], for exactly
     * this target. When the board reads back as anything else, upload stays off and [ask] gets the normal question.
     *
     * [before] gets page 11 right before the first request and says whether the phone kept it. [took] runs once the
     * board has the key, so the caller forgets it at once. Null when the link ended in between.
     *
     * With [trips] the yes was to the page for a sensor that moves. That one needs a receiver for its position and may be
     * on Moving, and upload stays off until [turnOnTrips].
     */
    suspend fun givePlace(draft: UploadDraft, before: suspend (UploadStatus) -> Boolean, took: () -> Unit, ask: (UploadQuestion) -> Unit, trips: Boolean = false): PlaceGiven? {
        val s = _state.value
        if (s.working || s.testing || s.form != null || !ui().canEdit || ui().snapshot.syncRunning) return PlaceGiven.NOT_NOW
        var given: PlaceGiven? = null
        _state.value = s.copy(working = true, result = null, rejected = null)
        launchOnLink { gen ->
            given = try {
                placed(gen, draft, before, took, ask, trips)
            } finally {
                update(gen) { it.copy(working = false) }
            }
        }.join()
        return given
    }

    private suspend fun placed(gen: Int, draft: UploadDraft, before: suspend (UploadStatus) -> Boolean, took: () -> Unit, ask: (UploadQuestion) -> Unit, trips: Boolean): PlaceGiven {
        val status = freshStatus() ?: return PlaceGiven.NOT_NOW
        when (testInTheWay(status)) {
            null -> Unit
            DeviceUploadResult.TEST_WAITS -> return PlaceGiven.TEST_WAITS
            else -> return PlaceGiven.NOT_NOW
        }
        val here = freshLocation() ?: return PlaceGiven.NOT_NOW
        val stored = freshTarget() ?: return PlaceGiven.NOT_NOW
        val fits = if (trips) here.gnssReceiver else here.fixedInPlace
        if (!fits || stored.publicEndpoint == null || (stored.hasTarget && !UploadPreset.atWalkthru(stored))) return PlaceGiven.NOT_FOR_THIS
        // A sensor ID is never in both stores, and another phone may have set up the other one.
        val other = HostedPlace.of(stored.takeIf { it.hasTarget })?.takeIf { it != HostedPlace.of(draft) }
        if (other != null && (stored.complete == true || status.lastOk != null)) return PlaceGiven.NOT_FOR_THIS
        watch(_state.value.copy(stored = stored, status = status), 0)
        if (atOtherStore(HostedPlace.of(draft))) return PlaceGiven.NOT_FOR_THIS
        // The board keeps a certificate between two generic targets, and would trust only that one here.
        val sent = if (stored.caSet == true) draft.copy(ca = CaChange.Clear) else draft
        val plan = planOf(sent, stored.copy(s3 = stored.s3?.copy(keyIdSet = false, secretSet = false)), ownerProvider(), nowEpochS()) as? UploadPlan.Ready ?: return PlaceGiven.REFUSED
        keysStopped(plan)?.let { return it.asGiven() }
        // The key opens the folder of one sensor, so it goes to no other, also when the ID changes on the way.
        val same = { thing() == draft.keyId }
        // An iPhone has no ID from the moment the link is gone, and the key waits for the next one.
        val gone = { if (thing() == null) PlaceGiven.NEEDS_BLUETOOTH else PlaceGiven.NOT_FOR_THIS }
        if (gen != generation || !before(status)) return PlaceGiven.NOT_NOW
        if (!same()) return gone()
        try {
            source.readWhenFree { writeOne(UploadRequests.on(false)) }
            send(plan, gen, same)
        } catch (e: CancellationException) {
            throw e
        } catch (_: UnansweredException) {
            // The read below tells whether the board has it.
        } catch (e: Exception) {
            return failure(e, carried = plan.carriedKeys).first.asGiven()
        }
        if (!same()) return gone()
        val target = freshTarget() ?: return PlaceGiven.NOT_NOW
        update(gen) { it.copy(stored = target, stale = false, test = null) }
        val newer = target.gen.let { now -> now != null && stored.gen.let { it == null || now > it } }
        if (!newer || target.complete != true || target.s3?.secretSet != true || !target.holds(sent)) return PlaceGiven.NOT_NOW
        took()
        if (gen != generation || !same()) return PlaceGiven.ON_BOARD
        unchecked = null
        if (trips) return PlaceGiven.ON_BOARD
        started(gen, UploadStart.ON, agreed = target, tripsAgreed = false, ask)?.join()
        return if (_state.value.result == DeviceUploadResult.TURNED_ON) PlaceGiven.ON else PlaceGiven.ON_BOARD
    }

    /**
     * Turns upload on for a sensor that was just set to Moving, while the board holds [draft]. The yes on the page for trips was to
     * its own notice and to exactly this target, so it counts as the answer to both questions of [begin]. For any other target
     * [ask] gets the normal question.
     */
    suspend fun turnOnTrips(draft: UploadDraft, ask: (UploadQuestion) -> Unit) {
        val s = _state.value
        if (s.working || s.testing || !ui().canEdit) return
        _state.value = s.copy(working = true, result = null, rejected = null)
        launchOnLink { gen ->
            val target = freshTarget()?.takeIf { it.holds(draft) }
            started(gen, UploadStart.ON, agreed = target, tripsAgreed = target != null, ask)?.join()
        }.join()
    }

    /** What a refusal means for a key the phone still holds. */
    private fun DeviceUploadResult.asGiven(): PlaceGiven = when (this) {
        DeviceUploadResult.NEEDS_BLUETOOTH -> PlaceGiven.NEEDS_BLUETOOTH
        DeviceUploadResult.NEEDS_PAIRING -> PlaceGiven.NEEDS_PAIRING
        DeviceUploadResult.REJECTED, DeviceUploadResult.KEYS_NEEDED -> PlaceGiven.REFUSED
        else -> PlaceGiven.NOT_NOW
    }

    /** Why the typed keys of [plan] may not leave now, null when they may or it has none. */
    private fun keysStopped(plan: UploadPlan.Ready): DeviceUploadResult? {
        val link = ui()
        if (!plan.carriesSecret || link.uploadSecretsAllowed) return null
        return if (link.overBle) DeviceUploadResult.NEEDS_PAIRING else DeviceUploadResult.NEEDS_BLUETOOTH
    }

    /**
     * Why a commit that names a place of Walkthru.Earth has to wait, null when it need not. The board starts a test
     * that waits for a running upload at the target it holds then, so a commit now would move the test there with
     * no yes. A state the app does not know counts as not known. [status] is page 11 read just now.
     */
    private fun testInTheWay(status: UploadStatus?): DeviceUploadResult? {
        if (status == null) return DeviceUploadResult.TEST_UNKNOWN
        val test = status.test ?: return null
        return when (test.state) {
            UploadTestState.IDLE, UploadTestState.DONE -> null
            UploadTestState.RUNNING -> DeviceUploadResult.TEST_WAITS
            null -> DeviceUploadResult.TEST_UNKNOWN
        }
    }

    /**
     * The plan of a commit. A commit alone leaves `up.on` as it was, and files would go to the new target at once.
     * So one that names a place of Walkthru.Earth always turns upload off, whatever the last read said. That needs
     * no read, and no other phone can come in between.
     */
    private fun planOf(draft: UploadDraft, stored: UploadTarget?, provider: String?, now: Long): UploadPlan =
        UploadRequests.plan(draft, stored, provider, now, turnOff = UploadPreset.atWalkthru(draft))

    /**
     * Sends each request of [plan] in order, the commit last, all on the one link held for the plan,
     * Bluetooth alone when it carries a key. The board binds a draft to the link that opened it, so a
     * link that closes, or another that would take the next request, stops the plan there and nothing
     * goes on any other link. Any failure discards the draft on the held link, so the stored target
     * stays as it was, and is thrown again.
     *
     * A request with no answer on a link still held may mean the phone's response notifications were
     * turned off and on again. The board then starts a new connection generation, drops the draft and
     * a request it had not judged, and loses the reply of one it had (firmware `ble-sync-protocol.md`,
     * Upload target rules and Response subscription, #403). The phone cannot tell that from a reply
     * that was lost alone, so it treats both the same. It reads `gen` of page 8 on the held link, as it
     * did before the first request. When the commit left and `gen` moved, a commit landed. Otherwise
     * it discards what may be left of the draft and sends the whole plan again from its first request,
     * once, on the same link, and a plan with a key only while that link may still carry one. Any
     * other end throws [UnansweredException]. True when only `gen` says a commit landed. Another link
     * may have made it, so the caller checks the target it reads back holds what the plan sent.
     */
    private suspend fun send(plan: UploadPlan.Ready, gen: Int, same: () -> Boolean = { true }): Boolean = source.onUploadLink(plan.carriesSecret) { link ->
        val before = genQuietly(link)
        val first = pass(link, plan, gen, same) ?: return@onUploadLink false
        if (gen == generation && before != null && first.cause.cause !is UploadLinkLostException) {
            val after = genQuietly(link)
            if (after != null) {
                if (first.commitSent && after != before) return@onUploadLink true
                if (first.draftOpen) discardQuietly(link)
                if (gen != generation) return@onUploadLink false
                if (plan.carriesSecret && !ui().uploadSecretsAllowed) throw first.cause
                val second = pass(link, plan, gen, same) ?: return@onUploadLink false
                if (second.draftOpen && gen == generation) discardQuietly(link)
                throw second.cause
            }
        }
        // A commit with no answer may have stored the target, and a discard without a draft is no error.
        if (first.draftOpen && gen == generation) discardQuietly(link)
        throw first.cause
    }

    /**
     * How one pass over a plan ended with no answer. [commitSent] when the request with no answer was
     * the commit, [draftOpen] when a draft may be open on the board.
     */
    private class Unanswered(val cause: UnansweredException, val commitSent: Boolean, val draftOpen: Boolean)

    /**
     * Sends each request of [plan] in order on [link]. Null when every request was answered or a new
     * link stopped the plan. A refusal with `ERROR` discards the draft and is thrown, a request with
     * no answer ends the pass with [Unanswered] and leaves its draft to the caller. [same] is asked right before each
     * request, and when it says no the draft goes and nothing more is sent.
     */
    private suspend fun pass(link: UploadLink, plan: UploadPlan.Ready, gen: Int, same: () -> Boolean): Unanswered? {
        // Marked before each draft request, as one with no answer may still have opened the draft. A
        // request the board refused with `ERROR` was not applied, so it opened none.
        var draft = false
        for (request in plan.requests) {
            if (!same()) {
                if (draft) discardQuietly(link)
                return null
            }
            if (gen != generation) return null
            val commit = ConfigFields.UP_COMMIT in request.keys
            val before = draft
            if (!commit) draft = true
            try {
                answered { link.write(request) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnansweredException) {
                return Unanswered(e, commitSent = commit, draftOpen = draft)
            } catch (e: Exception) {
                if (e is DeviceErrorException) draft = before
                if (draft && gen == generation) discardQuietly(link)
                throw e
            }
            if (commit) draft = false
        }
        return null
    }

    /** `gen` of page 8 on the held link, null when it cannot be read. */
    private suspend fun genQuietly(link: UploadLink) = try {
        link.gen()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    /** The `up.` keys the plan's requests carry, `.add` parts folded into their base key. */
    private val UploadPlan.Ready.carriedKeys: Set<String> get() = requests.flatMap { it.keys }.mapTo(HashSet()) { it.removeSuffix(".add") }

    /** One request on a link of its own, as it opens no draft. */
    private suspend fun writeOne(patch: ConfigPatch) = source.onUploadLink(bluetoothOnly = false) { link -> answered { link.write(patch) } }

    /**
     * Commits `up.create_only=off` on the stored target, keys kept, after a test found the store
     * refuses the create only header. Reaches the board over any link, as it holds no secret. Never for the
     * gateway of Walkthru.Earth, which takes no data file without that header. It commits every value again, so
     * it reads the target first and sends nothing when that is not the one on the card, not the one of a turn on that is
     * still [unchecked], or holds a value the app could not read.
     */
    fun turnOffCreateOnly() {
        val stored = _state.value.stored?.takeIf { !UploadPreset.atGateway(it) } ?: return
        val draft = UploadDraft.of(stored)?.copy(createOnly = CreateOnly.OFF) ?: return
        val plan = planOf(draft, stored, ownerProvider(), nowEpochS()) as? UploadPlan.Ready ?: return
        run(DeviceUploadResult.SAVED, clearTest = true) { gen ->
            val target = freshTarget()
            if (target?.sameAs(stored) != true || !target.placeKnown || unagreed(target)) throw TargetUnsureException()
            update(gen) { it.copy(stored = target) }
            // A commit counted from `gen` alone is this one's only when the target holds what it sent.
            if (send(plan, gen) && readTargetQuietly()?.holds(draft) != true) throw UnansweredException(IllegalStateException("gen only"))
        }
    }

    /**
     * The one gate for [start]. It reads the target again, since another phone or the command line may have moved it,
     * and hands [ask] the question when the owner has not said yes to exactly that target ([agreed]). Otherwise it
     * sends. A target it cannot read sends nothing and asks nothing. One that is
     * not the target of a turn on still [unchecked] turns upload off and starts nothing. The question of a turn on also reads page 11, whose gap comes
     * first. A failed read of that one is [CollectionGap.UNKNOWN], never the last answer, which may be old.
     *
     * At a place of Walkthru.Earth, or one that could be, a start that sends files reads page 1 too, as another phone may
     * have set the sensor to Moving. Then [TripRule] holds, and [tripsAgreed] is the tick of the notice for [agreed].
     * With no GNSS receiver nothing starts at the gateway, and the card says why ([DeviceConfigUiState.unplacedAtGateway]).
     * Nothing starts either at the store that this sensor does not belong to ([DeviceConfigUiState.storedAtOtherStore]).
     */
    fun begin(start: UploadStart, agreed: UploadTarget? = null, tripsAgreed: Boolean = false, ask: (UploadQuestion) -> Unit) {
        val s = _state.value
        if (s.working || s.testing || !ui().canEdit) {
            notify(DeviceConfigNotice.Device(DeviceMessage.Busy))
            return
        }
        _state.value = s.copy(working = true, result = null, rejected = null)
        launchOnLink { gen -> started(gen, start, agreed, tripsAgreed, ask) }
    }

    /** The rest of [begin], on the link [gen] with [DeviceUploadState.working] set. The job of a turn on or a retry that went out, else null. */
    private suspend fun started(gen: Int, start: UploadStart, agreed: UploadTarget?, tripsAgreed: Boolean, ask: (UploadQuestion) -> Unit): Job? {
        val target = freshTarget()
        if (target == null) {
            update(gen) { it.copy(working = false, stale = it.stored != null, result = DeviceUploadResult.READ_FAILED) }
            return null
        }
        settle(gen, target)?.let { settled ->
            val on = settled == DeviceUploadResult.MAY_BE_ON
            val status = readStatusQuietly()
            update(gen) { it.copy(working = false, stored = target.copy(on = on), status = it.status.readBack(status), stale = on, result = settled) }
            return null
        }
        if (notesMissing(HostedPlace.of(target))) {
            update(gen) { it.copy(working = false, stored = target) }
            notify(DeviceConfigNotice.Device(DeviceMessage.Busy))
            return null
        }
        // Another phone, which does not know where this sensor belongs, can have set up the other store. A test writes files there too.
        if (atOtherStore(HostedPlace.of(target))) {
            update(gen) { it.copy(working = false, stored = target) }
            return null
        }
        val place = if (start != UploadStart.TEST && target.mayBeWalkthru) {
            freshLocation() ?: run {
                update(gen) { it.copy(working = false, stored = target, result = DeviceUploadResult.READ_FAILED) }
                return null
            }
        } else {
            null
        }
        val same = agreed?.sameAs(target) == true
        val rule = place?.takeIf { it.mobility == ThingMobility.MOVING }?.let { TripRule.of(target, it.gnssReceiver, ticked = tripsAgreed && same) }
        if (rule == TripRule.NO_RECEIVER) {
            update(gen) { it.copy(working = false, stored = target) }
            return null
        }
        val asks = (asksFirst(start, target) && !same) || rule == TripRule.NEEDS_NOTICE
        val readsStatus = asks && start == UploadStart.ON
        val status = if (readsStatus) freshStatus() else null
        update(gen) { it.copy(working = false, stored = target, status = if (readsStatus) it.status.readBack(status) else it.status, stale = it.stale && status == null) }
        // The card now shows a target that is not complete, or a new link shows its own.
        if (gen != generation || !target.hasTarget || target.complete != true) return null
        if (asks) {
            ask(UploadQuestion(start, target, if (readsStatus) CollectionGap.of(status?.collection) else null, trips = rule == TripRule.NEEDS_NOTICE))
            return null
        }
        return when (start) {
            UploadStart.ON -> run(DeviceUploadResult.TURNED_ON, ownRead = true, agreed = target) {
                writeAt(target, UploadRequests.on(true)) { unchecked = Unchecked(sensor(), target, time.markNow()) }
            }
            UploadStart.RETRY -> run(DeviceUploadResult.RETRYING, ownRead = true) { writeAt(target, UploadRequests.action(UploadAction.RETRY)) }
            UploadStart.TEST -> {
                test(target)
                null
            }
        }
    }

    /**
     * Sends [patch] only while the board still counts the commit [target] was read with, on the link that carries
     * it. A commit since then, or one that landed between two pages of that read, moves `gen`. A place of
     * Walkthru.Earth gets nothing either while the board does not say its count. A lost answer is asked for once more.
     * [leaving] runs right before the request goes.
     */
    private suspend fun writeAt(target: UploadTarget, patch: ConfigPatch, leaving: () -> Unit = {}) = source.onUploadLink(bluetoothOnly = false) { link ->
        val count = genQuietly(link) ?: genQuietly(link)
        if (count != target.gen || (count == null && UploadPreset.atWalkthru(target))) throw TargetUnsureException()
        leaving()
        answered { link.write(patch) }
    }

    /** The board may hold another target than the one the app read, so nothing was sent. */
    private class TargetUnsureException : Exception()

    /** Whether a request may go now. Right after a read of its own ([ownRead]) the snapshot may still say busy. */
    private fun mayEdit(ownRead: Boolean): Boolean = ui().let { if (ownRead) it.copy(snapshot = it.snapshot.copy(busy = false)) else it }.canEdit

    /**
     * Reads page 11 again after a site save, which can change `collection`. A failed read drops the
     * old `collection`, as the save may have changed it.
     */
    fun rereadStatus() {
        if (_state.value.supported != true) return
        launchOnLink { gen ->
            val status = freshStatus()
            update(gen) { it.copy(status = it.status.readBack(status)) }
        }
    }

    /** `up.on=0`. It needs no question and no read, goes out while a test runs too, and a failed one is sent again. */
    fun turnOff() = run(DeviceUploadResult.TURNED_OFF, duringTest = true) {
        source.readWhenFree { writeOne(UploadRequests.on(false)) }
        unchecked = null
    }

    /** [turnOff], and whether the board took it. */
    suspend fun turnOffAndWait(): Boolean {
        val sent = turnOff() ?: return false
        sent.join()
        return _state.value.result == DeviceUploadResult.TURNED_OFF
    }

    /**
     * Whether upload may be on at [target], as read just now, while the owner turned it on for another one
     * ([unchecked]). The same target, or upload that is off, ends the check.
     */
    private fun unagreed(target: UploadTarget): Boolean {
        val open = unchecked?.takeIf { it.of == sensor() && it.since.elapsedNow() < UNCHECKED_MAX } ?: return false
        if (target.on != false && !target.sameAs(open.target)) return true
        unchecked = null
        return false
    }

    /** Settles [unchecked] with [target] as read just now. Null when that left nothing to do, else as [offAgain]. */
    private suspend fun settle(gen: Int, target: UploadTarget): DeviceUploadResult? = if (gen == generation && unagreed(target)) offAgain(gen) else null

    /**
     * `up.on=0`, sent again as [readWhenFree] does. [DeviceUploadResult.MAY_BE_ON] when the board took none, and
     * then [unchecked] stays.
     */
    private suspend fun offAgain(gen: Int): DeviceUploadResult = try {
        source.readWhenFree {
            check(gen == generation) { "a new link" }
            writeOne(UploadRequests.on(false))
        }
        unchecked = null
        DeviceUploadResult.OFF_AGAIN
    } catch (_: Exception) {
        // A request that timed out by itself ends here too. Only a cancel of this job goes on.
        currentCoroutineContext().ensureActive()
        DeviceUploadResult.MAY_BE_ON
    }

    /** `up.forget=1`, after its dialog. No draft of this phone is open then, as each plan ends its own. [forgotten] once the board took it. */
    fun forget(forgotten: () -> Unit) = run(DeviceUploadResult.FORGOTTEN, closeForm = true, clearTest = true) {
        writeOne(UploadRequests.action(UploadAction.FORGET))
        unchecked = null
        forgotten()
    }

    /**
     * `up.test`, then page 11 every [TEST_POLL_MS] until the test reports done or [TEST_WAIT_MS]
     * passes. Each read shows the steps as they come. Only [begin] calls it, with the [target] it read.
     */
    private fun test(target: UploadTarget) {
        val s = _state.value
        if (s.working || s.testing || !mayEdit(ownRead = true)) {
            notify(DeviceConfigNotice.Device(DeviceMessage.Busy))
            return
        }
        val before = s.status?.test?.at
        _state.value = s.copy(testing = true, test = null, result = null, rejected = null)
        testJob = launchOnLink { gen ->
            try {
                writeAt(target, UploadRequests.action(UploadAction.TEST))
                var sawRunning = false
                val done = withTimeoutOrNull(TEST_WAIT_MS) {
                    var finished: UploadTest? = null
                    while (finished == null) {
                        delay(TEST_POLL_MS)
                        val status = readStatusQuietly() ?: continue
                        val test = status.test
                        if (test?.state == UploadTestState.RUNNING) sawRunning = true
                        update(gen) { it.copy(status = status, test = test) }
                        if (test?.state == UploadTestState.DONE && (sawRunning || test.at != before)) finished = test
                    }
                    finished
                }
                update(gen) { it.copy(testing = false, result = if (done == null) DeviceUploadResult.TEST_TIMEOUT else null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val (result, field) = failure(e)
                update(gen) { it.copy(testing = false, result = result, rejected = field, stale = it.stale || e is TargetUnsureException) }
            }
        }
    }

    /**
     * One action, then the target and status read back. The write's success stands, and a failed
     * read back marks the card [DeviceUploadState.stale], so it never shows the old target as the
     * board's state. A request with no answer ends [DeviceUploadResult.NOT_CONFIRMED] with the same
     * read back. [clearTest] drops a test that belonged to the target before the action.
     *
     * [agreed] is the target of a turn on. Another commit can land between its last read and the request, and the
     * board cannot refuse that. So when the target read back is another one, upload is turned off again
     * ([DeviceUploadResult.OFF_AGAIN]). When that fails too the card says so ([DeviceUploadResult.MAY_BE_ON]), keeps
     * its switch usable, and the next good read tries again ([settle]). A target that cannot be read turns upload off
     * only at a place that is, or could be, of Walkthru.Earth. The owner's own storage stays on, as another target is
     * unlikely there, and the next good read checks it ([DeviceUploadResult.ON_NOT_CONFIRMED]).
     *
     * Null when the link is busy, so nothing was sent.
     */
    private fun run(
        done: DeviceUploadResult,
        closeForm: Boolean = false,
        clearTest: Boolean = false,
        ownRead: Boolean = false,
        duringTest: Boolean = false,
        agreed: UploadTarget? = null,
        block: suspend (gen: Int) -> Unit,
    ): Job? {
        val s = _state.value
        if (s.working || (s.testing && !duringTest) || !mayEdit(ownRead)) {
            notify(DeviceConfigNotice.Device(DeviceMessage.Busy))
            return null
        }
        _state.value = s.copy(working = true, result = null, rejected = null)
        val uncheckedBefore = unchecked
        return launchOnLink { gen ->
            val result = try {
                block(gen)
                done
            } catch (e: CancellationException) {
                throw e
            } catch (_: UnansweredException) {
                DeviceUploadResult.NOT_CONFIRMED
            } catch (e: Exception) {
                // The board refused it, so it turned nothing on.
                if (agreed != null && gen == generation) unchecked = uncheckedBefore
                val (result, field) = failure(e)
                val reread = readAfter(result)
                update(gen) { it.copy(working = false, result = result, rejected = field, stale = it.stale || e is TargetUnsureException || (reread != null && reread.first == null), stored = reread?.first ?: it.stored, status = if (reread == null) it.status else it.status.readBack(reread.second)) }
                return@launchOnLink
            }
            // The next link settles what this one left open.
            if (gen != generation) return@launchOnLink
            var target = if (agreed == null) readTargetQuietly() else freshTarget()
            var ended = result
            if (agreed != null) {
                if (target?.sameAs(agreed) == true) {
                    unchecked = null
                } else if (target == null && agreed.placeKnown && !UploadPreset.atWalkthru(agreed)) {
                    ended = DeviceUploadResult.ON_NOT_CONFIRMED
                } else {
                    ended = offAgain(gen)
                    target = target?.copy(on = ended == DeviceUploadResult.MAY_BE_ON)
                }
            }
            val status = readStatusQuietly()
            // What the board last took, for a card that could not read it back.
            val on = when (ended) {
                DeviceUploadResult.OFF_AGAIN, DeviceUploadResult.TURNED_OFF -> false
                DeviceUploadResult.MAY_BE_ON, DeviceUploadResult.ON_NOT_CONFIRMED -> true
                else -> null
            }
            update(gen) {
                val turnedOff = ended == DeviceUploadResult.SAVED && it.stored?.on == true && target?.on == false
                it.copy(
                    supported = it.supported ?: true.takeIf { target != null },
                    ownerProvider = it.ownerProvider ?: ownerProvider(),
                    thing = it.thing ?: thing(),
                    nowEpochS = it.nowEpochS ?: nowEpochS(),
                    working = false,
                    stale = target == null || ended == DeviceUploadResult.MAY_BE_ON,
                    stored = target ?: it.stored?.copy(on = on ?: it.stored.on),
                    status = it.status.readBack(status)?.let { read -> if (status == null && on == false) read.copy(state = null) else read },
                    form = if (closeForm && result == done) null else it.form,
                    test = if (clearTest) null else it.test,
                    result = if (turnedOff) DeviceUploadResult.SAVED_OFF else ended,
                )
            }
        }
    }

    private suspend fun readTargetQuietly() = try {
        source.readUploadTarget()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    /**
     * The status after page 11 was read again as [fresh]. A failed read keeps the old counters and
     * drops `collection`, as that answer belongs to the settings and owner details it was read with.
     */
    private fun UploadStatus?.readBack(fresh: UploadStatus?): UploadStatus? = fresh ?: this?.copy(collection = null)

    private suspend fun readStatusQuietly() = try {
        source.readUploadStatus()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    /** Pages 8, 9, 10 and 12 once the link is free, tried again as [readWhenFree] does. Null when they cannot be read. */
    private suspend fun freshTarget() = try {
        source.readWhenFree { source.readUploadTarget() }
    } catch (_: Exception) {
        // A read that timed out by itself ends here too. Only a cancel of this job goes on.
        currentCoroutineContext().ensureActive()
        null
    }

    /** Page 11 once the link is free, tried again as [readWhenFree] does. Null when it cannot be read. */
    private suspend fun freshStatus() = try {
        source.readWhenFree { source.readUploadStatus() }
    } catch (_: Exception) {
        // A read that timed out by itself ends here too. Only a cancel of this job goes on.
        currentCoroutineContext().ensureActive()
        null
    }

    /** Discards the plan's draft on the link that holds it, as best effort. */
    private suspend fun discardQuietly(link: UploadLink) {
        try {
            link.discard()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The board drops the draft with its link, or by itself after five minutes.
        }
    }

    /**
     * Runs [write]. A failure that is neither the board's `ERROR` nor the phone's own refusal leaves
     * it unknown whether the board took the request, and throws [UnansweredException].
     */
    private suspend inline fun answered(write: () -> Unit) {
        try {
            write()
        } catch (e: CancellationException) {
            throw e
        } catch (e: DeviceErrorException) {
            throw e
        } catch (e: SecretNeedsBluetoothException) {
            throw e
        } catch (e: Exception) {
            throw UnansweredException(e)
        }
    }

    /** No answer came to a request, so the board may have taken it. */
    private class UnansweredException(cause: Exception) : Exception(cause)

    /**
     * Pages 8 and 11 again after [DeviceUploadResult.KEYS_NEEDED], so the card shows the target without
     * its keys and the form asks for them. Null for any other result, whose refusal changed nothing.
     */
    private suspend fun readAfter(result: DeviceUploadResult) =
        if (result == DeviceUploadResult.KEYS_NEEDED) readTargetQuietly() to readStatusQuietly() else null

    /**
     * The result line of a refused request, and the field the board named when the app knows it. A
     * secret the board names that is not among the [carried] keys was refused because the board holds
     * none, as after it dropped them, so it is [DeviceUploadResult.KEYS_NEEDED].
     */
    private fun failure(e: Exception, carried: Set<String> = emptySet()): Pair<DeviceUploadResult, UploadField?> = when (e) {
        is SecretNeedsBluetoothException -> {
            notify(DeviceConfigNotice.Device(DeviceMessage.SecretNeedsBluetooth))
            DeviceUploadResult.NEEDS_BLUETOOTH to null
        }
        is InvalidConfigException -> UploadField.ofDetail(e.key).let { field ->
            (if (field?.secret == true && field.wire !in carried) DeviceUploadResult.KEYS_NEEDED else DeviceUploadResult.REJECTED) to field
        }
        is TargetUnsureException -> DeviceUploadResult.READ_FAILED to null
        is DeviceBusyException -> if (e.frame.detail == DETAIL_DRAFT_HELD) {
            DeviceUploadResult.DRAFT_HELD to null
        } else {
            notify(DeviceConfigNotice.Device(DeviceMessage.Busy))
            DeviceUploadResult.FAILED to null
        }
        is NotAllowedOnLinkException -> (if (e.frame.detail == DETAIL_BLE_AUTH) DeviceUploadResult.NEEDS_PAIRING else DeviceUploadResult.NEEDS_BLUETOOTH) to null
        else -> DeviceUploadResult.FAILED to null
    }

    companion object {
        const val TEST_POLL_MS = 2_000L

        /** The first and the longest pause between two reads of [follow]. */
        const val FOLLOW_FIRST_MS = 5_000L
        const val FOLLOW_MAX_MS = 30_000L

        /** How many answers without the start, and how many tries at all, [follow] gives a start that page 11 does not show yet. */
        const val START_READS = 3
        const val START_TRIES = 10

        /** The longest a tap on Moving waits for what runs and then for pages 8 and 11. */
        const val TARGET_WAIT_MS = 15_000L
        const val TEST_WAIT_MS = 150_000L

        /** How long a turn on stays [unchecked]. */
        private val UNCHECKED_MAX = 5.minutes
        const val DETAIL_DRAFT_HELD = "up-draft"
        const val DETAIL_BLE_AUTH = "ble-auth"
    }
}

/** The non secret value of [field] in [this], null for a secret and the CA. */
internal fun UploadDraft.valueOf(field: UploadField): Any? = when (field) {
    UploadField.KIND -> kind
    UploadField.FLAVOR -> flavor
    UploadField.ENDPOINT -> endpoint
    UploadField.PUBLIC_ENDPOINT -> publicEndpoint
    UploadField.HTTP_LAN -> httpLan
    UploadField.REGION -> region
    UploadField.BUCKET -> bucket
    UploadField.STYLE -> style
    UploadField.PREFIX -> prefix
    UploadField.CREATE_ONLY -> createOnly
    UploadField.SOURCE_URL -> sourceUrl
    UploadField.HOST_NAME -> hostName
    UploadField.HOST_URL -> hostUrl
    UploadField.SC_ACCOUNT -> scAccount
    UploadField.SC_PRODUCT -> scProduct
    UploadField.SC_SERVICE_ACCOUNT -> scServiceAccount
    UploadField.AZ_ACCOUNT -> azAccount
    UploadField.AZ_CONTAINER -> azContainer
    UploadField.KEY_ID, UploadField.SECRET, UploadField.SC_KEY, UploadField.AZ_SAS, UploadField.CA -> null
}

/**
 * Whether [this] committed target holds every value [draft] sends that page 8 to 12 show, as
 * [UploadRequests.plan] writes them, and the CA by `ca_sha256`, the first 16 hex digits of the
 * SHA-256 of the PEM. The keys are never read back, so no read tells whose keys the board holds.
 */
internal fun UploadTarget.holds(draft: UploadDraft): Boolean {
    val read = UploadDraft.of(this) ?: return false
    val sent = draft.copy(httpLan = draft.httpLan && UploadRules.isPrivateHttp(draft.endpoint))
    if (!draft.fields.all { read.valueOf(it) == sent.valueOf(it) }) return false
    if (UploadField.CA !in draft.fields) return true
    return when (val ca = draft.ca) {
        is CaChange.Replace -> caSet == true && caSha256 == ParquetVerify.sha256Hex(ca.pem.encodeToByteArray()).take(CA_SHA_HEX)
        CaChange.Clear -> caSet == false
        CaChange.Keep -> true
    }
}

/** Hex digits of the SHA-256 that page 8 `ca_sha256` shows. */
private const val CA_SHA_HEX = 16

/** [this] with one non secret value as typed. Kind, flavour, secrets and the CA have their own paths. */
internal fun UploadDraft.with(field: UploadField, value: String): UploadDraft = when (field) {
    UploadField.ENDPOINT -> copy(endpoint = value)
    UploadField.PUBLIC_ENDPOINT -> copy(publicEndpoint = value)
    UploadField.HTTP_LAN -> copy(httpLan = value == "1")
    UploadField.REGION -> copy(region = value)
    UploadField.BUCKET -> copy(bucket = value)
    UploadField.STYLE -> S3Style.of(value)?.let { copy(style = it) } ?: this
    UploadField.PREFIX -> copy(prefix = value)
    UploadField.CREATE_ONLY -> CreateOnly.of(value)?.let { copy(createOnly = it) } ?: this
    UploadField.SOURCE_URL -> copy(sourceUrl = value)
    UploadField.HOST_NAME -> copy(hostName = value)
    UploadField.HOST_URL -> copy(hostUrl = value)
    UploadField.SC_ACCOUNT -> copy(scAccount = value)
    UploadField.SC_PRODUCT -> copy(scProduct = value)
    UploadField.SC_SERVICE_ACCOUNT -> copy(scServiceAccount = value)
    UploadField.AZ_ACCOUNT -> copy(azAccount = value)
    UploadField.AZ_CONTAINER -> copy(azContainer = value)
    UploadField.KIND, UploadField.FLAVOR, UploadField.KEY_ID, UploadField.SECRET, UploadField.SC_KEY, UploadField.AZ_SAS, UploadField.CA -> this
}
