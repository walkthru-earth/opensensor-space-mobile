package space.opensensor.data

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import space.opensensor.collection.CollectionController
import space.opensensor.collection.CollectionFailure
import space.opensensor.collection.CollectionIntent
import space.opensensor.collection.CollectionOrigin
import space.opensensor.collection.CollectionScope
import space.opensensor.collection.CollectionState
import space.opensensor.collection.KeepAlive
import space.opensensor.collection.KeepAliveKind
import space.opensensor.collection.Lease
import space.opensensor.collection.LinkPreference
import space.opensensor.collection.LinkProvider
import space.opensensor.collection.PrepareStep
import space.opensensor.collection.StartResult
import space.opensensor.collection.StopSource
import space.opensensor.collection.StorageFailure
import space.opensensor.collection.SyncEndReason
import space.opensensor.collection.endReason
import space.opensensor.data.background.AndroidKeepAlive
import space.opensensor.data.ble.BleDisconnectCauses
import space.opensensor.data.ble.DeviceSession
import space.opensensor.data.coroutines.ApplicationScope
import space.opensensor.data.coroutines.IoDispatcher
import space.opensensor.data.coroutines.MonotonicTime
import space.opensensor.data.coroutines.WallClock
import space.opensensor.data.lan.LanDevice
import space.opensensor.data.protocol.ConfigPatch
import space.opensensor.data.sync.ArchiveCollector
import space.opensensor.data.sync.FileOutcome
import space.opensensor.data.sync.FileProblem
import space.opensensor.data.sync.SyncEndCause
import space.opensensor.data.sync.failed
import space.opensensor.link.DisconnectCause
import space.opensensor.link.bluetoothDecides
import space.opensensor.link.retryable
import space.opensensor.model.ThingId
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import javax.inject.Inject
import kotlin.concurrent.withLock

/** UI and worker entrypoints for one device. CollectionController alone owns its transfer. */
class DeviceFacade internal constructor(
    internal val linkOwner: DeviceLinkOwner,
    private val collector: ArchiveCollector,
    private val keepAlive: KeepAlive,
    private val collectionBudget: CollectionBudget,
    private val admission: CollectionAdmission,
    @ApplicationScope applicationScope: CoroutineScope,
    @IoDispatcher io: CoroutineDispatcher,
    private val clock: WallClock,
    private val monotonic: MonotonicTime,
) {
    @Inject
    constructor(
        linkOwner: DeviceLinkOwner,
        collector: ArchiveCollector,
        keepAlive: AndroidKeepAlive,
        collectionBudget: CollectionBudget,
        admission: CollectionAdmission,
        @ApplicationScope applicationScope: CoroutineScope,
        @IoDispatcher io: CoroutineDispatcher,
        clock: WallClock,
        monotonic: MonotonicTime,
    ) : this(linkOwner, collector, keepAlive as KeepAlive, collectionBudget, admission, applicationScope, io, clock, monotonic)

    private val scope = CoroutineScope(applicationScope.coroutineContext + SupervisorJob(applicationScope.coroutineContext[Job]) + io)
    private val lock = ReentrantLock()
    private var address: String? = null
    private var request: Request? = null

    /** True from reservation until controller.start returned. Guarded by [lock]. */
    private var starting = false
    private lateinit var controller: CollectionController

    /** The controller state, read by tests. The UI reads [sync] and [ownership]. */
    internal val collectionState: StateFlow<CollectionState> get() = controller.state

    private val progress = MutableStateFlow(SyncProgress())
    val sync = progress.asStateFlow()
    private val needed = MutableStateFlow(false)
    val foregroundNeeded = needed.asStateFlow()
    private val waiting = MutableStateFlow<ReconnectState?>(null)
    val reconnecting: StateFlow<ReconnectState?> = combine(waiting, linkOwner.reconnecting, linkOwner.collectionActive) { collection, idle, reserved ->
        if (reserved) collection else idle
    }.stateIn(scope, SharingStarted.Eagerly, null)

    /**
     * Who holds this device for a collection right now: nobody, an interactive run started from
     * the app, or a background worker. Reserved from admission to cleanup, so it stays set while a
     * run waits for its link to come back.
     */
    val ownership: StateFlow<DeviceOwnership> = combine(linkOwner.collectionActive, linkOwner.backgroundOwner, ::deviceOwnership)
        .stateIn(scope, SharingStarted.Eagerly, DeviceOwnership.IDLE)

    /** [ownership] read straight from the link owner, without the flow's dispatch delay. Tests only. */
    internal fun ownershipNow(): DeviceOwnership = deviceOwnership(linkOwner.collectionActive.value, linkOwner.backgroundOwner.value)

    internal fun bind(address: String) {
        check(this.address == null || this.address == address)
        if (this.address != null) return
        this.address = address
        linkOwner.bind(address)
        controller = CollectionController(
            ThingId.BleAddress(address),
            LinkProvider { device, preference ->
                val active = lock.withLock { requireNotNull(request).also { it.replaced = null } }
                // A run asks for a link only after the run it replaced cleaned up. The archive's shared
                // coordinator admits one collection per thing, as on iOS.
                collector.coordinator.admit(linkOwner.lendLink(device, preference, active.background, forCollection = true))
            },
            collector,
            KeepAlive { kind, intent -> acquireLease(kind, intent) },
            scope,
            permits = collectionBudget.permits,
            time = monotonic,
            clock = clock::nowEpochMs,
            log = { Log.i("Collection", it) },
            onTerminal = { terminal ->
                publish(terminal)
                notifyTerminal(terminal)
            },
            onOutcome = { intent, outcome ->
                lock.withLock {
                    request?.takeIf { it.intent.id == intent.id }?.let { active ->
                        active.outcomes[outcome.name] = outcome
                        if (outcome is FileOutcome.Synced && !outcome.alreadyArchived) active.newlySynced.putIfAbsent(outcome.name, outcome)
                    }
                }
            },
            onListed = { link, listing ->
                lock.withLock {
                    val state = controller.state.value as? CollectionState.Preparing
                    if (state?.step == PrepareStep.LIST && request?.intent?.id == state.intentId) {
                        request?.lastListedAttempt = state.attempt
                        linkOwner.collectionListed(link.session, listing)
                    }
                }
            },
            onClockSet = { link, result -> linkOwner.collectionClockSet(link.session, result) },
            onCleanup = { linkOwner.closeReturnedLend() },
            onFinalizing = { _, _ ->
                val active = lock.withLock { requireNotNull(request) }
                linkOwner.collectionFinished(refresh = active.intent.origin == CollectionOrigin.USER_TAP, startedMs = active.startedMs)
            },
        )
        scope.launch { controller.state.collect { publish(it) } }
    }

    private fun acquireLease(kind: KeepAliveKind, intent: CollectionIntent): Lease? {
        if (kind == KeepAliveKind.WIFI) return keepAlive.acquire(kind, intent)
        val active = lock.withLock { request?.takeIf { it.intent.id == intent.id } } ?: return null
        val acquired = if (intent.origin == CollectionOrigin.WORKER) {
            active.protection.acquire(kind, intent)
        } else if (keepAlive is AndroidKeepAlive) {
            keepAlive.acquireProcess(intent) { loss ->
                active.loss = loss
                applyLoss(intent.id, loss)
            }
        } else {
            keepAlive.acquire(kind, intent)
        }
        val lease = acquired ?: return null
        return Lease {
            try { lease.close() } finally { releaseRequest(active) }
        }
    }

    private fun applyLoss(intentId: Long, loss: AndroidKeepAlive.ServiceLoss) {
        when (loss) {
            AndroidKeepAlive.ServiceLoss.REFUSED -> controller.keepAliveRefused(KeepAliveKind.PROCESS, intentId)
            AndroidKeepAlive.ServiceLoss.TIMEOUT -> controller.stop(StopSource.FGS_TIMEOUT, intentId)
            AndroidKeepAlive.ServiceLoss.DESTROYED -> controller.stop(StopSource.SYSTEM, intentId)
        }
        publish(controller.state.value)
    }

    private fun releaseRequest(active: Request) {
        publish(controller.state.value)
        val released = lock.withLock {
            if (request !== active) false else { request = null; true }
        }
        if (released) {
            val previous = active.replaced
            if (previous == null) {
                linkOwner.releaseCollection(active.background?.owner)
            } else {
                // A restart took over the reservation of a run still cleaning up. Hand it back
                // only once that run let go of its link.
                scope.launch {
                    withContext(NonCancellable) { controller.awaitCleanup(previous) }
                    linkOwner.releaseCollection(active.background?.owner)
                }
            }
        }
        active.admission.close()
    }

    private fun start(intent: CollectionIntent, background: BackgroundLinkRequest? = null, protection: KeepAlive = keepAlive): StartReceipt? {
        val admitted = admission.acquire(intent.origin) ?: return null
        val active = Request(intent, background, protection, admitted, clock.nowEpochMs())
        val reserved = lock.withLock {
            val previous = request
            // A stopped interactive run still cleaning up hands its reservation to the next tap.
            // Never while another start is between here and controller.start, or both would own it.
            val restarting = previous != null && !starting && !controller.state.value.active && previous.background == null && background == null
            if ((previous != null && !restarting) || (previous == null && !linkOwner.reserveCollection(background?.owner))) {
                false
            } else {
                if (restarting) active.replaced = previous?.intent?.id
                request = active
                if (intent.scope == CollectionScope.All) wholeIntent = intent.id
                starting = true
                true
            }
        }
        if (!reserved) {
            admitted.close()
            return null
        }
        val result = try {
            controller.start(intent)
        } finally {
            lock.withLock { starting = false }
        }
        publish(controller.state.value)
        active.loss?.let { applyLoss(intent.id, it) }
        if (result !is StartResult.Started) releaseRequest(active)
        return StartReceipt(result, active)
    }

    private fun interactive(scope: CollectionScope, clockConfirmed: Boolean) {
        val device = address ?: return
        val intent = CollectionIntent(nextIntent.incrementAndGet(), ThingId.BleAddress(device), scope, CollectionOrigin.USER_TAP, clockConfirmed)
        if (start(intent) == null) linkOwner.emitCollectionEvent(DeviceEvent.Info(DeviceMessage.BusyBeforeSync))
    }

    /**
     * Sync everything. The clock follows the automatic rule shared with connection setup, so
     * there is no mode or confirmation to pass.
     */
    fun syncAll() = interactive(CollectionScope.All, clockConfirmed = true)
    fun syncOne(name: String) = interactive(CollectionScope.One(name), clockConfirmed = true)
    fun cancelSync() { stop(StopSource.USER) }
    fun stop(by: StopSource, intentId: Long? = null): Boolean = controller.stop(by, intentId).also { publish(controller.state.value) }
    fun cancelReconnect() { stop(StopSource.USER); linkOwner.cancelReconnect() }

    /**
     * One worker collection of every file. Returns what it saved and why it ended. When the caller is
     * cancelled the call throws instead, after [onCancelled] got what was saved before the stop.
     */
    suspend fun syncInBackground(
        address: String,
        lanTarget: LanDevice?,
        bleConnectTimeoutMs: Long = DeviceLinkOwner.BACKGROUND_BLE_CONNECT_MS,
        owner: String = "background",
        protection: KeepAlive = KeepAlive { _, _ -> null },
        stopSource: () -> StopSource = { StopSource.SYSTEM },
        onCancelled: (BackgroundSyncResult) -> Unit = {},
    ): BackgroundSyncResult {
        check(this.address == address)
        val name = displayName.value
        val preference = if (lanTarget == null) LinkPreference.BLE else LinkPreference.LAN
        val intent = CollectionIntent(nextIntent.incrementAndGet(), ThingId.BleAddress(address), CollectionScope.All, CollectionOrigin.WORKER, clockConfirmed = true, linkPreference = preference)
        val receipt = start(intent, BackgroundLinkRequest(lanTarget, bleConnectTimeoutMs, owner), protection)
            ?: return BackgroundSyncResult(address, name, null, 0, 0, 0, skipped = "interactive collection or device ownership")
        try {
            val terminal = if (receipt.result is StartResult.Started) controller.state.first { it.intentId == intent.id && !it.active } else controller.state.value
            // Stop publishes before cleanup; a verified commit can settle while cleanup drains.
            withContext(NonCancellable) { controller.awaitCleanup(intent.id); linkOwner.closeReturnedLend() }
            publish(terminal)
            val outcomes = lock.withLock { receipt.request.outcomes.values.toList() }
            val saved = lock.withLock { receipt.request.newlySynced.values.toList() }
            val settledFailures = outcomes.count { it.failed }
            return when (terminal) {
                is CollectionState.Done -> BackgroundSyncResult(address, displayName.value ?: name, if (lanTarget == null) space.opensensor.data.ble.TransportKind.BLE else space.opensensor.data.ble.TransportKind.LAN, saved.size, saved.sumOf { it.bytes }, (terminal.summary.notSaved.map { it.name } + outcomes.filter { it.failed }.map { it.name }).toSet().size)
                is CollectionState.Failed -> {
                    val cause = (terminal.failure as? CollectionFailure.Link)?.cause
                    val absent = cause is space.opensensor.link.DisconnectCause.Unreachable || (cause is space.opensensor.link.DisconnectCause.Timeout && cause.phase == space.opensensor.link.TimeoutPhase.OPEN)
                    // Wi-Fi saw a new hardware id, so the run goes on to its Bluetooth link.
                    val leftToBluetooth = cause?.bluetoothDecides == true
                    val skipped = (absent || leftToBluetooth) && outcomes.isEmpty()
                    BackgroundSyncResult(
                        address,
                        name,
                        null,
                        saved.size,
                        saved.sumOf { it.bytes },
                        settledFailures + if (skipped) 0 else 1,
                        skipped = if (!skipped) {
                            null
                        } else if (leftToBluetooth) {
                            "new hardware id, left to Bluetooth"
                        } else {
                            "device unavailable"
                        },
                        incomplete = !skipped && cause?.retryable == true
                    )
                }
                else -> {
                    BackgroundSyncResult(address, name, null, saved.size, saved.sumOf { it.bytes }, settledFailures, incomplete = true)
                }
            }
        } catch (e: CancellationException) {
            stop(stopSource(), intent.id)
            // A cancelled call returns nothing, so hand what was verified before the stop to the caller.
            // The worker's deadline cuts runs here, and its summary and derive still count these (#59).
            withContext(NonCancellable) { controller.awaitCleanup(intent.id) }
            val saved = lock.withLock { receipt.request.newlySynced.values.toList() }
            val settledFailures = lock.withLock { receipt.request.outcomes.values.count { it.failed } }
            onCancelled(BackgroundSyncResult(address, displayName.value ?: name, null, saved.size, saved.sumOf { it.bytes }, settledFailures, incomplete = true))
            throw e
        } finally {
            withContext(NonCancellable) {
                controller.awaitCleanup(intent.id)
                linkOwner.closeReturnedLend()
            }
        }
    }

    private var terminalNotice: Long? = null
    private var progressIntent: Long? = null

    /** The last run that asked for every file. Its end is published again after [request] is gone. */
    private var wholeIntent: Long? = null
    private var lastStep: PrepareStep? = null
    private fun publish(state: CollectionState) = lock.withLock {
        if (state !== controller.state.value) return@withLock
        val active = request
        val interactive = active?.intent?.origin == CollectionOrigin.USER_TAP
        needed.value = state.active && interactive
        waiting.value = (state as? CollectionState.Waiting)?.let { ReconnectState(it.retry, it.retryLimit, "link lost") }
        val old = progress.value
        // The same end is published again, as by a disconnect hours later. It keeps the time it ended.
        val endedAt = old.finishedAtEpochMs?.takeIf { !old.running && progressIntent == state.intentId } ?: clock.nowEpochMs()
        val next = when (state) {
            CollectionState.Idle -> old
            is CollectionState.Preparing -> {
                lastStep = state.step
                if (state.step == PrepareStep.LIST && active?.lastListedAttempt != state.attempt) linkOwner.collectionListing()
                if (old.running && progressIntent == state.intentId) old else SyncProgress(running = true, startedAtEpochMs = clock.nowEpochMs())
            }
            is CollectionState.Transferring -> old.copy(running = true, endReason = null, current = state.progress.current, filesDone = state.progress.filesDone, filesTotal = state.progress.filesTotal, bytesDone = state.progress.receivedBytes, bytesTotal = state.progress.bytesTotal, bytesPerSecond = state.progress.bytesPerSecond)
            is CollectionState.Waiting, is CollectionState.Finalizing -> old.copy(running = true, endReason = null)
            is CollectionState.Done -> old.copy(running = false, filesDone = state.summary.files, filesTotal = state.summary.files, outcomes = state.summary.outcomes, current = null, finishedAtEpochMs = endedAt, endCause = SyncEndCause.COMPLETED, endReason = state.endReason(), savedAll = state.summary.complete && state.intentId == wholeIntent)
            is CollectionState.Failed -> old.copy(running = false, current = null, outcomes = active?.outcomes?.values?.toList() ?: old.outcomes, finishedAtEpochMs = endedAt, endCause = SyncEndCause.FAILURE, endReason = state.endReason())
            is CollectionState.Stopped -> old.copy(running = false, current = null, outcomes = active?.outcomes?.values?.toList() ?: old.outcomes, finishedAtEpochMs = endedAt, endCause = SyncEndCause.STOPPED, endReason = state.endReason())
        }
        progressIntent = state.intentId
        progress.value = next
        linkOwner.publishProgress(next)
    }

    private fun notifyTerminal(state: CollectionState) = lock.withLock {
        if (state.intentId != null && terminalNotice != state.intentId) {
            if (state !is CollectionState.Done && state === controller.state.value) linkOwner.collectionListFailed()
            terminalNotice = state.intentId
            when (state) {
                is CollectionState.Done -> {
                    val summary = state.summary
                    linkOwner.emitCollectionEvent(DeviceEvent.Info(if (summary.outcomes.isEmpty() && summary.notSaved.isEmpty()) DeviceMessage.UpToDate else DeviceMessage.SyncFinished(summary.newFiles, summary.files)))
                    summary.notSaved.forEach {
                        val problem = when (it.problem) {
                            FileProblem.CHECK_FAILED, FileProblem.LOCAL_CONFLICT -> DeviceMessage.FileProblem.CHECK_FAILED
                            FileProblem.REFUSED -> DeviceMessage.FileProblem.DEVICE_REFUSED
                            else -> DeviceMessage.FileProblem.FAILED
                        }
                        linkOwner.emitCollectionEvent(DeviceEvent.Error(DeviceMessage.FileNotSynced(it.name.substringAfterLast('/'), problem)))
                    }
                }
                is CollectionState.Failed -> {
                    val failure = state.failure
                    val shortBytes = (failure as? CollectionFailure.Storage)?.shortBytes
                    if (failure is CollectionFailure.Link && BleDisconnectCauses.needsPairingRepair(failure.cause)) {
                        // Retrying cannot help, the user pairs again. The banner says how.
                        linkOwner.collectionNeedsPairingRepair()
                        return@withLock
                    }
                    // The open already said why the board was refused.
                    if (((failure as? CollectionFailure.Link)?.cause as? DisconnectCause.Rejected)?.identity != null) return@withLock
                    val reason = failure.endReason()
                    val message = when {
                        failure is CollectionFailure.Storage && failure.kind == StorageFailure.NO_SPACE && shortBytes != null -> DeviceMessage.NotEnoughSpace(shortBytes)
                        // The open failure already said the firmware must be updated, with versions.
                        reason == SyncEndReason.UPDATE_FIRMWARE -> return@withLock
                        lastStep == PrepareStep.LIST && reason in GENERIC_ENDS -> DeviceMessage.FileListNotReady
                        else -> DeviceMessage.SyncEnded(reason)
                    }
                    linkOwner.emitCollectionEvent(DeviceEvent.Error(message))
                }
                is CollectionState.Stopped -> linkOwner.emitCollectionEvent(
                    DeviceEvent.Info(if (state.endReason() == SyncEndReason.STOPPED) DeviceMessage.SyncStopped else DeviceMessage.SyncEnded(SyncEndReason.INTERRUPTED)),
                )
                else -> Unit
            }
        }
    }

    private class StartReceipt(val result: StartResult, val request: Request)

    private class Request(val intent: CollectionIntent, val background: BackgroundLinkRequest?, val protection: KeepAlive, val admission: Lease, val startedMs: Long) {
        var lastListedAttempt: Int? = null
        val outcomes = linkedMapOf<String, FileOutcome>()
        val newlySynced = linkedMapOf<String, FileOutcome.Synced>()

        @Volatile var loss: AndroidKeepAlive.ServiceLoss? = null

        /** The stopped run whose reservation this restart took over, until it cleaned up. Guarded by the facade lock. */
        var replaced: Long? = null
    }

    val session get() = linkOwner.session
    val connectionState get() = linkOwner.connectionState
    val activeTransport get() = linkOwner.activeTransport
    val config get() = linkOwner.config
    val wifiScan get() = linkOwner.wifiScan
    val logTail get() = linkOwner.logTail
    val backgroundOwner get() = linkOwner.backgroundOwner
    val busy get() = linkOwner.busy
    val lanDevices get() = linkOwner.lanDevices
    val lanDiscoveryError get() = linkOwner.lanDiscoveryError
    val info get() = linkOwner.info
    val status get() = linkOwner.status
    val statusRaw get() = linkOwner.statusRaw
    val live get() = linkOwner.live
    val manifest get() = linkOwner.manifest
    val archiveTimeSummary get() = linkOwner.archiveTimeSummary
    val syncDiagnostics get() = linkOwner.syncDiagnostics
    val events get() = linkOwner.events
    val displayName get() = linkOwner.displayName
    val isDemo get() = linkOwner.isDemo
    val plan get() = linkOwner.plan
    val interactiveSessionAddress get() = linkOwner.interactiveSessionAddress
    val currentKnownDevice get() = linkOwner.currentKnownDevice
    val knownDevices get() = linkOwner.knownDevices
    val connectsRunning get() = linkOwner.connectsRunning
    val connectFailure get() = linkOwner.connectFailure
    fun connect(address: String, name: String?, demo: Boolean = false, preference: TransportPreference = TransportPreference.AUTO): Boolean = linkOwner.connect(address, name, demo, preference)

    /** True when [address] belongs to a demo sensor, never in a release build. */
    fun isDemoAddress(address: String): Boolean = linkOwner.isDemoAddress(address)
    fun disconnect() {
        val disconnectClaim = linkOwner.claimDisconnectIntent()
        val intentId = controller.state.value.intentId
        stop(StopSource.APP)
        scope.launch {
            intentId?.let { controller.awaitCleanup(it) }
            linkOwner.disconnectNow(disconnectClaim)
        }
    }
    suspend fun disconnectNow() {
        val disconnectClaim = linkOwner.claimDisconnectIntent()
        val intentId = controller.state.value.intentId
        stop(StopSource.APP)
        intentId?.let { controller.awaitCleanup(it) }
        linkOwner.disconnectNow(disconnectClaim)
    }

    /** Tests only. Production lends through [DeviceLinkOwner.lendLink]. */
    internal suspend fun lendLink(address: String, prefer: LinkPreference) = linkOwner.lendLink(address, prefer)

    fun refreshManifest() = linkOwner.refreshManifest()
    suspend fun setAutoSync(address: String, enabled: Boolean) = linkOwner.setAutoSync(address, enabled)
    suspend fun setCompanionAssociation(address: String, associationId: Int?) = linkOwner.setCompanionAssociation(address, associationId)
    fun flush() = linkOwner.flush()
    fun requestStatus() = linkOwner.requestStatus()
    fun refreshConfig() = linkOwner.refreshConfig()
    suspend fun readConfig() = linkOwner.readConfig()
    fun applyConfig(patch: ConfigPatch, change: DeviceMessage.ConfigChange = DeviceMessage.ConfigChange.SETTINGS) = linkOwner.applyConfig(patch, change)
    suspend fun applySensorConfig(patch: ConfigPatch) = linkOwner.applySensorConfig(patch)
    suspend fun readLocation() = linkOwner.readLocation()
    suspend fun writeLocation(patch: ConfigPatch) = linkOwner.writeLocation(patch)
    suspend fun readSite() = linkOwner.readSite()
    suspend fun writeSite(patch: ConfigPatch) = linkOwner.writeSite(patch)
    suspend fun readBoardSettings() = linkOwner.readBoardSettings()
    suspend fun writeBoardSettings(patch: ConfigPatch) = linkOwner.writeBoardSettings(patch)
    suspend fun readUploadTarget() = linkOwner.readUploadTarget()
    suspend fun readUploadStatus() = linkOwner.readUploadStatus()
    suspend fun peekUploadStatus() = linkOwner.peekUploadStatus()
    suspend fun setClock() = linkOwner.setClock()
    suspend fun peekUploadGen() = linkOwner.peekUploadGen()
    suspend fun peekLocation() = linkOwner.peekLocation()
    suspend fun <T> withUploadSession(bluetoothOnly: Boolean, block: suspend (held: DeviceSession, current: () -> DeviceSession?) -> T): T = linkOwner.withUploadSession(bluetoothOnly, block)
    suspend fun writeUploadOn(session: DeviceSession, patch: ConfigPatch) = linkOwner.writeUploadOn(session, patch)
    suspend fun readUploadGenOn(session: DeviceSession) = linkOwner.readUploadGenOn(session)
    fun startWifiScan() = linkOwner.startWifiScan()
    fun clearWifiScan() = linkOwner.clearWifiScan()
    fun rebootAndReconnect() = linkOwner.rebootAndReconnect()
    fun refreshLogTail(maxBytes: Int = DeviceSession.LOG_RING_BYTES) = linkOwner.refreshLogTail(maxBytes)
    fun fetchToken() = linkOwner.fetchToken()
    fun rotateToken() = linkOwner.rotateToken()
    fun clearBonds() = linkOwner.clearBonds()

    /** False when the link owner refused the forget because another command held the device. */
    suspend fun forget(address: String, quiet: Boolean = false): Boolean {
        if (this.address == address) disconnectNow()
        return linkOwner.forget(address, quiet)
    }

    private companion object {
        val nextIntent = AtomicLong(0)

        /** Endings with no action for the user, so a failed listing says the list was not ready. */
        val GENERIC_ENDS = setOf(SyncEndReason.LINK_LOST, SyncEndReason.OTHER)
    }
}

/** Per-device collection holder, see [DeviceFacade.ownership]. */
enum class DeviceOwnership { IDLE, INTERACTIVE, BACKGROUND }

internal fun deviceOwnership(collectionActive: Boolean, backgroundOwner: String?): DeviceOwnership = when {
    backgroundOwner != null -> DeviceOwnership.BACKGROUND
    collectionActive -> DeviceOwnership.INTERACTIVE
    else -> DeviceOwnership.IDLE
}
