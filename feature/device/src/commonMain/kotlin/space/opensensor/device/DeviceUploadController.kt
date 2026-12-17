package space.opensensor.device

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import space.opensensor.data.ble.DeviceBusyException
import space.opensensor.data.ble.InvalidConfigException
import space.opensensor.data.ble.NotAllowedOnLinkException
import space.opensensor.data.ble.SecretNeedsBluetoothException
import space.opensensor.data.protocol.CaChange
import space.opensensor.data.protocol.ConfigFields
import space.opensensor.data.protocol.CreateOnly
import space.opensensor.data.protocol.S3Style
import space.opensensor.data.protocol.UploadAction
import space.opensensor.data.protocol.UploadDraft
import space.opensensor.data.protocol.UploadField
import space.opensensor.data.protocol.UploadKind
import space.opensensor.data.protocol.UploadPlan
import space.opensensor.data.protocol.UploadRequests
import space.opensensor.data.protocol.UploadTest
import space.opensensor.data.protocol.UploadTestState

/**
 * The Cloud upload card's logic, hosted by [DeviceConfigController]. It reads pages 8 to 12, keeps
 * the open form, sends each request of an [UploadPlan] in order and reads the target back, and runs
 * the test, retry, on and forget actions. `up.on=1` and `up.forget=1` reach it only after the
 * controller's confirmation. A secret reaches it only on Save, from the card's memory, and is never
 * kept in [state].
 */
internal class DeviceUploadController(
    private val scope: CoroutineScope,
    private val source: DeviceConfigSource,
    private val ui: () -> DeviceConfigUiState,
    private val ownerProvider: () -> String?,
    private val nowEpochS: () -> Long,
    private val notify: (DeviceConfigNotice) -> Unit,
) {
    private val _state = MutableStateFlow(DeviceUploadState())
    val state: StateFlow<DeviceUploadState> = _state.asStateFlow()

    /** The board holds a draft this phone opened and did not commit or discard. */
    private var draftOpen = false

    /** The open draft was opened on the Bluetooth link alone, as its plan carries a key. */
    private var draftOnBluetooth = false
    private var testJob: Job? = null
    private val jobs = mutableListOf<Job>()

    /**
     * Counts links. A job started on one link writes its outcome, and cleans up its draft, only
     * while [generation] is still the one it started with, so a late answer never reaches a new link.
     */
    private var generation = 0

    /** A new link, or none. Nothing read from the last one is kept. */
    fun reset() {
        generation++
        testJob?.cancel()
        testJob = null
        jobs.forEach { it.cancel() }
        jobs.clear()
        draftOpen = false
        draftOnBluetooth = false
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

    /** Writes [change] to the state only while [gen] is the current link. */
    private inline fun update(gen: Int, change: (DeviceUploadState) -> DeviceUploadState) {
        if (gen == generation) _state.value = change(_state.value)
    }

    /** Reads pages 8, 9, 10, 12 and 11. The open form stays, so a refresh never drops typing. */
    suspend fun refresh() {
        val s = _state.value
        if (s.working || s.testing) return
        val gen = generation
        _state.value = s.copy(working = true, result = null)
        try {
            val target = source.readWhenFree { source.readUploadTarget() }
            if (target == null) {
                update(gen) { DeviceUploadState(supported = false) }
                return
            }
            val status = source.readWhenFree { source.readUploadStatus() }
            update(gen) { it.copy(supported = true, working = false, stale = false, stored = target, status = status, ownerProvider = ownerProvider(), nowEpochS = nowEpochS()) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            update(gen) { it.copy(working = false, result = DeviceUploadResult.READ_FAILED) }
        }
    }

    /** Opens the target form, on the stored target when the app knows its kind. */
    fun open() {
        val s = _state.value
        if (s.supported != true || s.working || s.form != null) return
        val stored = s.stored?.takeIf { it.hasTarget }
        val preset = UploadPreset.of(stored)
        val draft = if (preset == null) null else stored?.let(UploadDraft::of)
        _state.value = s.copy(form = UploadForm(preset, draft), result = null, rejected = null, ownerProvider = ownerProvider(), nowEpochS = nowEpochS())
    }

    fun choosePreset(preset: UploadPreset) {
        val s = _state.value
        val form = s.form ?: return
        if (s.working || preset == form.preset) return
        var draft = preset.applyTo(form.draft, s.stored)
        if (preset == UploadPreset.AWS && '.' in draft.bucket) draft = draft.copy(style = S3Style.PATH)
        _state.value = s.copy(form = form.copy(preset = preset, draft = draft), rejected = null)
    }

    /** Drafts one value as typed. Nothing is trimmed, a stray space shows as a problem instead. */
    fun edit(field: UploadField, value: String) {
        val s = _state.value
        val form = s.form ?: return
        val draft = form.draft ?: return
        if (s.working) return
        var next = draft.with(field, value)
        // AWS takes the virtual style unless a dot in the bucket name breaks its certificate.
        if (form.preset == UploadPreset.AWS && field == UploadField.BUCKET) next = next.copy(style = if ('.' in value) S3Style.PATH else S3Style.VIRTUAL)
        _state.value = s.copy(form = form.copy(draft = next), rejected = s.rejected?.takeIf { it != field })
    }

    fun editCa(change: CaChange) {
        val s = _state.value
        val form = s.form ?: return
        val draft = form.draft ?: return
        if (s.working) return
        _state.value = s.copy(form = form.copy(draft = draft.copy(ca = change)), rejected = s.rejected?.takeIf { it != UploadField.CA })
    }

    /** Leaves the form. A draft this phone left open on the board is discarded. */
    fun close() {
        val s = _state.value
        if (s.form == null || s.working) return
        _state.value = s.copy(form = null, rejected = null, result = null)
        if (draftOpen) launchOnLink { gen -> discardQuietly(gen) }
    }

    /**
     * Save. Checks the form with the firmware rules, then sends each request of the plan in order,
     * the commit last, and reads the target back. A failure before the commit discards the draft, so
     * the stored target stays as it was. A failed read after the commit leaves the outcome unknown,
     * [DeviceUploadResult.NOT_CONFIRMED], and marks the card [DeviceUploadState.stale].
     */
    fun save(secrets: UploadSecrets) {
        val s = _state.value
        val form = s.form ?: return
        val base = form.draft ?: return
        val link = ui()
        if (s.working || s.testing || !link.canEdit || link.snapshot.syncRunning) {
            notify(DeviceConfigNotice.Busy)
            return
        }
        val now = nowEpochS()
        val provider = ownerProvider()
        val plan = UploadRequests.plan(secrets.applyTo(base), s.stored, provider, now)
        if (plan is UploadPlan.Invalid) {
            _state.value = s.copy(form = form.copy(checked = true), ownerProvider = provider, nowEpochS = now)
            return
        }
        plan as UploadPlan.Ready
        if (plan.carriesSecret && !link.uploadSecretsAllowed) {
            _state.value = s.copy(result = if (link.overBle) DeviceUploadResult.NEEDS_PAIRING else DeviceUploadResult.NEEDS_BLUETOOTH)
            return
        }
        _state.value = s.copy(working = true, result = null, rejected = null, ownerProvider = provider, nowEpochS = now)
        launchOnLink { gen ->
            try {
                send(plan, gen)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val (result, field) = failure(e)
                update(gen) { it.copy(working = false, result = result, rejected = field, form = it.form?.copy(checked = true)) }
                return@launchOnLink
            }
            val target = readTargetQuietly()
            val confirmed = target != null && target.complete == true && target.kind == base.kind &&
                (base.kind != UploadKind.S3 || target.flavor == base.flavor)
            val status = readStatusQuietly()
            update(gen) {
                it.copy(
                    working = false,
                    stale = target == null,
                    stored = target ?: it.stored,
                    status = status ?: it.status,
                    form = if (confirmed) null else it.form,
                    // The test belonged to the target it ran on.
                    test = null,
                    result = if (confirmed) DeviceUploadResult.SAVED else DeviceUploadResult.NOT_CONFIRMED,
                )
            }
        }
    }

    /**
     * Sends each request of [plan] in order, the commit last. The board binds a draft to the link
     * that opened it, so a plan that carries a key sends every request, and its discard, over the
     * Bluetooth link alone. A failure after a request the board took discards the draft it opened,
     * so the stored target stays as it was, and is thrown again.
     */
    private suspend fun send(plan: UploadPlan.Ready, gen: Int) {
        val bluetoothOnly = plan.carriesSecret
        try {
            for (request in plan.requests) {
                source.writeUpload(request, bluetoothOnly)
                if (gen != generation) return
                draftOpen = ConfigFields.UP_COMMIT !in request.keys
                draftOnBluetooth = draftOpen && bluetoothOnly
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (draftOpen) discardQuietly(gen)
            throw e
        }
    }

    /**
     * Commits `up.create_only=off` on the stored target, keys kept, after a test found the store
     * refuses the create only header. Reaches the board over any link, as it holds no secret.
     */
    fun turnOffCreateOnly() {
        val stored = _state.value.stored ?: return
        val draft = UploadDraft.of(stored)?.copy(createOnly = CreateOnly.OFF) ?: return
        val plan = UploadRequests.plan(draft, stored, ownerProvider(), nowEpochS()) as? UploadPlan.Ready ?: return
        run(DeviceUploadResult.SAVED, clearTest = true) { gen -> send(plan, gen) }
    }

    /** `up.on`. Turning it on reaches here only after the consent dialog. */
    fun sendOn(on: Boolean) = run(if (on) DeviceUploadResult.TURNED_ON else DeviceUploadResult.TURNED_OFF) {
        source.writeUpload(UploadRequests.on(on), false)
    }

    /** `up.retry`, after the uploader stopped and the owner fixed the cause. */
    fun retry() = run(DeviceUploadResult.RETRYING) { source.writeUpload(UploadRequests.action(UploadAction.RETRY), false) }

    /** `up.forget=1`, after its dialog. An open draft is discarded first, as the firmware asks. */
    fun forget() = run(DeviceUploadResult.FORGOTTEN, closeForm = true, clearTest = true) {
        if (draftOpen) {
            source.writeUpload(UploadRequests.action(UploadAction.DISCARD), draftOnBluetooth)
            draftOpen = false
            draftOnBluetooth = false
        }
        source.writeUpload(UploadRequests.action(UploadAction.FORGET), false)
    }

    /**
     * `up.test`, then page 11 every [TEST_POLL_MS] until the test reports done or [TEST_WAIT_MS]
     * passes. Each read shows the steps as they come.
     */
    fun test() {
        val s = _state.value
        if (s.working || s.testing || !ui().canEdit || !s.hasTarget) {
            notify(DeviceConfigNotice.Busy)
            return
        }
        val before = s.status?.test?.at
        _state.value = s.copy(testing = true, test = null, result = null, rejected = null)
        testJob = launchOnLink { gen ->
            try {
                source.writeUpload(UploadRequests.action(UploadAction.TEST), false)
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
                update(gen) { it.copy(testing = false, result = result, rejected = field) }
            }
        }
    }

    /**
     * One action, then the target and status read back. The write's success stands, and a failed
     * read back marks the card [DeviceUploadState.stale], so it never shows the old target as the
     * board's state. [clearTest] drops a test that belonged to the target before the action.
     */
    private fun run(done: DeviceUploadResult, closeForm: Boolean = false, clearTest: Boolean = false, block: suspend (gen: Int) -> Unit) {
        val s = _state.value
        if (s.working || s.testing || !ui().canEdit) {
            notify(DeviceConfigNotice.Busy)
            return
        }
        _state.value = s.copy(working = true, result = null, rejected = null)
        launchOnLink { gen ->
            try {
                block(gen)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val (result, field) = failure(e)
                update(gen) { it.copy(working = false, result = result, rejected = field) }
                return@launchOnLink
            }
            val target = readTargetQuietly()
            val status = readStatusQuietly()
            update(gen) {
                it.copy(
                    working = false,
                    stale = target == null,
                    stored = target ?: it.stored,
                    status = status ?: it.status,
                    form = if (closeForm) null else it.form,
                    test = if (clearTest) null else it.test,
                    result = done,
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

    private suspend fun readStatusQuietly() = try {
        source.readUploadStatus()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    /** Discards the draft this phone opened, on the link it opened it on, while [gen] is current. */
    private suspend fun discardQuietly(gen: Int) {
        if (gen != generation) return
        try {
            source.writeUpload(UploadRequests.action(UploadAction.DISCARD), draftOnBluetooth)
            if (gen == generation) {
                draftOpen = false
                draftOnBluetooth = false
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The board drops the draft by itself after five minutes. Leaving the form tries again.
        }
    }

    /** The result line of a refused request, and the field the board named when the app knows it. */
    private fun failure(e: Exception): Pair<DeviceUploadResult, UploadField?> = when (e) {
        is SecretNeedsBluetoothException -> {
            notify(DeviceConfigNotice.SecretNeedsBluetooth)
            DeviceUploadResult.NEEDS_BLUETOOTH to null
        }
        is InvalidConfigException -> DeviceUploadResult.REJECTED to UploadField.ofDetail(e.key)
        is DeviceBusyException -> if (e.frame.detail == DETAIL_DRAFT_HELD) {
            DeviceUploadResult.DRAFT_HELD to null
        } else {
            notify(DeviceConfigNotice.Busy)
            DeviceUploadResult.FAILED to null
        }
        is NotAllowedOnLinkException -> (if (e.frame.detail == DETAIL_BLE_AUTH) DeviceUploadResult.NEEDS_PAIRING else DeviceUploadResult.NEEDS_BLUETOOTH) to null
        else -> DeviceUploadResult.FAILED to null
    }

    companion object {
        const val TEST_POLL_MS = 2_000L
        const val TEST_WAIT_MS = 150_000L
        const val DETAIL_DRAFT_HELD = "up-draft"
        const val DETAIL_BLE_AUTH = "ble-auth"
    }
}

/** [this] with one non secret value as typed. Kind, flavour, secrets and the CA have their own paths. */
internal fun UploadDraft.with(field: UploadField, value: String): UploadDraft = when (field) {
    UploadField.ENDPOINT -> copy(endpoint = value)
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
