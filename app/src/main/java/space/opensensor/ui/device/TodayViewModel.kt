package space.opensensor.ui.device

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import space.opensensor.archive.ArchiveIndex
import space.opensensor.data.ArchiveTimeSummary
import space.opensensor.data.DeviceConnectionManager
import space.opensensor.data.DeviceEvent
import space.opensensor.data.DeviceFacade
import space.opensensor.data.DeviceMessage
import space.opensensor.data.DeviceOwnership
import space.opensensor.data.ManifestState
import space.opensensor.data.ReconnectState
import space.opensensor.data.SyncProgress
import space.opensensor.data.TimedLive
import space.opensensor.data.TimedStatus
import space.opensensor.data.TransportPreference
import space.opensensor.data.ble.BleConnectionFailure
import space.opensensor.data.ble.ConfigSnapshot
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.ble.DeviceSession
import space.opensensor.data.ble.TransportKind
import space.opensensor.data.coroutines.ApplicationScope
import space.opensensor.data.history.HistoryRepository
import space.opensensor.data.history.MetricCatalog
import space.opensensor.data.history.TodaySoFar
import space.opensensor.data.local.database.KnownDevice
import space.opensensor.data.local.database.KnownDeviceDao
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.settings.AppSettings
import space.opensensor.data.sync.SyncPlan
import space.opensensor.designsystem.LinkRetry
import space.opensensor.today.TodayArchive
import space.opensensor.today.TodayController
import space.opensensor.today.TodaySnapshot
import space.opensensor.today.TodaySource
import space.opensensor.today.keptReading
import space.opensensor.today.keptThing
import space.opensensor.today.pm25NowCast
import space.opensensor.today.todaySoFar

/**
 * Android host of the shared Today ([TodayController], `:feature:today`). The screen, its cards and
 * the confirmation dialogs are shared with iOS. This class only adapts the device's
 * [DeviceFacade] to the [TodaySource] port and reads the settings store.
 */
@HiltViewModel(assistedFactory = TodayViewModel.Factory::class)
class TodayViewModel @AssistedInject constructor(
    manager: DeviceConnectionManager,
    @Assisted private val deviceAddress: String,
    settings: AppSettings,
    history: HistoryRepository,
    knownDeviceDao: KnownDeviceDao,
    index: ArchiveIndex,
    @ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(deviceAddress: String): TodayViewModel
    }

    private val repository = manager.controller(deviceAddress)

    /** Info and errors stay Android's own snackbar lines. The clock question goes to the controller. */
    val events: SharedFlow<DeviceEvent> = repository.events

    private val enrolled = knownDeviceDao.observeAll().map { devices -> devices.firstOrNull { it.address == deviceAddress } }

    /** Only a saved token for this enrolled thing and a current mDNS result permit LAN-only reconnect. */
    val lanReconnectAvailable: StateFlow<Boolean> = combine(enrolled, repository.lanDevices) { known, discovered ->
        hasLanReconnectTarget(known, discovered)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** What the archive has of this sensor, which needs no link. */
    private val savedThing = enrolled.map { it?.thing }
    private val metricsOf = { thing: String -> MetricCatalog.shared.observe(thing, index) }

    private val source = RepositoryTodaySource(
        scope = viewModelScope,
        repository = repository,
        address = deviceAddress,
        todaySoFar = todaySoFar(repository.info, history::observeHourlyDay, kept = keptThing(savedThing, history.tiers, metricsOf)),
    )

    val controller = TodayController(
        scope = viewModelScope,
        source = source,
        detailLevel = settings.detailLevel,
        nowCast = pm25NowCast(repository.info, history::observeHourlyDay),
        nickname = settings.nickname(deviceAddress),
        kept = keptReading(savedThing, history.tiers, metricsOf),
    )

    /**
     * Forgets this device. It runs in the app scope, so leaving Today never cancels it, and it waits
     * while Collect all or a command holds the link, so a confirmed Forget is not dropped as busy. A
     * forget refused [FORGET_ATTEMPTS] times in a row stops and reports Busy once.
     */
    fun forget() {
        appScope.launch { forgetWhenFree(repository.busy) { quiet -> repository.forget(deviceAddress, quiet) } }
    }

    fun reconnectLanOnly() {
        repository.connect(deviceAddress, name = null, preference = TransportPreference.LAN_ONLY)
    }
}

/**
 * Runs [forget] once [busy] is false, and again while it answers false, at most [attempts] times. The
 * link owner refuses a forget while another command holds the link, and one can take it between the
 * check and the call. Every try but the last is quiet, so a forget that never runs reports Busy once.
 * False when every try was refused.
 */
internal suspend fun forgetWhenFree(
    busy: Flow<Boolean>,
    attempts: Int = FORGET_ATTEMPTS,
    retryDelayMs: Long = 250,
    forget: suspend (quiet: Boolean) -> Boolean,
): Boolean {
    require(attempts > 0)
    repeat(attempts) { tried ->
        busy.first { !it }
        if (forget(tried < attempts - 1)) return true
        if (tried < attempts - 1) delay(retryDelayMs)
    }
    return false
}

internal const val FORGET_ATTEMPTS = 5

/** [DeviceFacade] as the shared Today port. Every verb is a call the old screen made. */
internal class RepositoryTodaySource(
    scope: CoroutineScope,
    private val repository: DeviceFacade,
    private val address: String,
    todaySoFar: Flow<TodaySoFar?>,
) : TodaySource {
    private val demoEndpoint = repository.isDemoAddress(address)

    override val snapshot: StateFlow<TodaySnapshot> = combine(
        repository.session, repository.connectionState, repository.info, repository.status, repository.live,
        repository.sync, repository.reconnecting, repository.activeTransport, todaySoFar, repository.archiveTimeSummary,
        repository.displayName, repository.config, repository.ownership, repository.manifest, repository.plan,
    ) { values ->
        val session = values[0] as DeviceSession?
        val connection = values[1] as ConnectionState
        val status = values[3] as TimedStatus?
        val live = values[4] as TimedLive?
        val reconnect = values[6] as ReconnectState?
        val archive = values[9] as ArchiveTimeSummary
        TodaySnapshot(
            address = session?.address ?: address,
            name = values[10] as String?,
            connection = connection,
            // From the repository's own flow, not from the session object, see activeTransport.
            transport = values[7] as TransportKind?,
            info = values[2] as DeviceInfo?,
            status = status?.status,
            statusAtEpochMs = status?.receivedAtEpochMs,
            live = live?.sample,
            liveAtEpochMs = live?.receivedAtEpochMs,
            sync = values[5] as SyncProgress,
            archive = TodayArchive(files = archive.files, estimatedRows = archive.estimatedRows, unplacedRows = archive.unplacedRows, lastSyncedMs = archive.lastSyncedMs),
            config = values[11] as ConfigSnapshot?,
            reconnecting = reconnect?.let { LinkRetry(it.attempt, it.maxAttempts, it.reason) },
            needsPairingRepair = BleConnectionFailure.needsPairingRepair(connection),
            todaySoFar = values[8] as TodaySoFar?,
            heldInBackground = values[12] == DeviceOwnership.BACKGROUND,
            // A closed link can leave its last LIST unanswered.
            listing = connection.isReady && (values[13] as ManifestState).isLoading,
            newFiles = (values[13] as ManifestState).newFiles(values[14] as SyncPlan?),
            listedAtMs = (values[13] as ManifestState).last?.atEpochMs,
        )
    }.stateIn(scope, SharingStarted.Eagerly, TodaySnapshot(address = address))

    /** Only the clock question. Info and error lines are shown from [DeviceFacade.events]. */
    override val notices: Flow<DeviceMessage> = emptyFlow()

    /** Collection applies the automatic clock rule. */
    override fun sync() = repository.syncAll()

    override fun flush() = repository.flush()

    override fun stopSync() = repository.cancelSync()

    override suspend fun peekLocation() = repository.peekLocation()

    override fun reconnect() {
        repository.connect(address, name = null, demo = demoEndpoint)
    }

    override fun disconnect() = repository.disconnect()
}
