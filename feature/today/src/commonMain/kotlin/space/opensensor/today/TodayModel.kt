package space.opensensor.today

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import space.opensensor.archive.ArchiveRecord
import space.opensensor.collection.SyncEndReason
import space.opensensor.data.DeviceMessage
import space.opensensor.data.SyncProgress
import space.opensensor.data.ble.ConfigSnapshot
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.ble.ThingStatus
import space.opensensor.data.ble.TransportKind
import space.opensensor.data.history.DeviceCapabilities
import space.opensensor.data.history.TodaySoFar
import space.opensensor.data.protocol.DeviceConfig
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.DeviceStatus
import space.opensensor.data.protocol.LiveReading
import space.opensensor.data.protocol.LiveSample
import space.opensensor.data.protocol.StatusNotice
import space.opensensor.data.sync.GpsSight
import space.opensensor.designsystem.LinkRetry
import space.opensensor.family.air.NowReading
import space.opensensor.family.air.Pm25NowCast
import space.opensensor.family.air.QcFlags
import space.opensensor.family.air.showsAirCards
import space.opensensor.settings.DetailLevel
import space.opensensor.strings.UiText
import space.opensensor.strings.cardText
import kotlin.time.Clock

/** How the phone archive places this device's readings in time, for the Smart Sync card. */
data class TodayArchive(
    val files: Int = 0,
    val estimatedRows: Long = 0,
    val unplacedRows: Long = 0,
    /** When the newest file came from the sensor to this phone. A file that a person added by hand does not count. */
    val lastSyncedMs: Long? = null,
) {
    companion object {
        /**
         * The summary of one thing's archive records, the rule Android's repository applies to its
         * Room rows: indexed telemetry files only, estimated when placed by an estimate alone,
         * unplaced when neither real nor estimated UTC exists.
         */
        fun of(records: List<ArchiveRecord>): TodayArchive {
            val files = records.filter { it.isIndexed && it.isTelemetry }
            return TodayArchive(
                files = files.size,
                estimatedRows = files.filter { it.hasEstimatedUtc }.sumOf { it.rows ?: 0L },
                unplacedRows = files.filter { !it.hasUtc && !it.hasEstimatedUtc }.sumOf { it.rows ?: 0L },
                lastSyncedMs = records.filter { it.sourceDevice != ArchiveRecord.IMPORTED }.maxOfOrNull { it.syncedAtEpochMs },
            )
        }
    }
}

/**
 * Everything Today shows about one device, as the platform reports it. Missing values stay null,
 * the screen never invents a reading. [status] and [live] carry the instant they arrived, for the
 * freshness labels.
 */
data class TodaySnapshot(
    val address: String? = null,
    val name: String? = null,
    val connection: ConnectionState = ConnectionState.Disconnected,
    val transport: TransportKind? = null,
    val info: DeviceInfo? = null,
    val status: DeviceStatus? = null,
    val statusAtEpochMs: Long? = null,
    val live: LiveSample? = null,
    val liveAtEpochMs: Long? = null,
    val sync: SyncProgress = SyncProgress(),
    val archive: TodayArchive = TodayArchive(),
    /** The last `GET_CONFIG` answer. */
    val config: ConfigSnapshot? = null,
    val reconnecting: LinkRetry? = null,
    /** The link failed because the phone and the sensor disagree about the pairing. The platform decides. */
    val needsPairingRepair: Boolean = false,
    /** Today (local calendar day) from the phone archive, once it has timed rows for this thing. */
    val todaySoFar: TodaySoFar? = null,
    /** A background worker or Collect all holds this device. The page waits, it never offers Reconnect. */
    val heldInBackground: Boolean = false,
    /** This phone reads the sensor's file list, as it does after a connect. It holds the link, so a sync waits. */
    val listing: Boolean = false,
    /** How many files of the sensor this phone does not have, from its last file list. Null without one. */
    val newFiles: Int? = null,
    /** When this phone read the last whole file list of the sensor. Null without one. */
    val listedAtMs: Long? = null,
) {
    /** The status every thing page reads, see [ThingStatus]. */
    val thing: ThingStatus get() = ThingStatus(connection, reconnecting != null, sync.running, heldInBackground, listing)
}

/**
 * The port between the shared Today screen and a platform's live link. Android adapts
 * `DeviceFacade`, iOS adapts the companion state of `BluetoothCompanion` and
 * `LanDiscovery`. Transport stays behind it, the screen only reads [snapshot] and calls the verbs.
 */
interface TodaySource {
    val snapshot: StateFlow<TodaySnapshot>

    /**
     * One-off outcomes for the snackbar, as shared [DeviceMessage]s worded once by `DeviceMessageText.kt`
     * in `:ui:strings`. Today sends only `FLUSH`, so it sees [DeviceMessage.Finalized], [DeviceMessage.Busy],
     * and [DeviceMessage.CommandRejected] or [DeviceMessage.CommandFailed] for it.
     */
    val notices: Flow<DeviceMessage>

    /** Smart Sync. The sync engine checks the device clock on its own, see `SmartSyncPolicy`. */
    fun sync()

    /** `FLUSH`, finalizing the buffered rows. Called only after the user confirmed it. */
    fun flush()

    /** Stops this phone's running sync. Files already verified stay synced. */
    fun stopSync()

    fun reconnect()
    fun disconnect()

    /**
     * Page 1 for the GPS line while Today shows, which nobody waits for. Null when something else uses the link. The
     * platform records it in [space.opensensor.data.sync.GpsSights]. An empty answer means the board has no page 1.
     */
    suspend fun peekLocation(): DeviceConfig? = null
}

/** The state Today draws: the snapshot, the detail level, and what follows from both. */
data class TodayUiState(
    val snapshot: TodaySnapshot = TodaySnapshot(),
    val level: DetailLevel = DetailLevel.SIMPLE,
    /** What this device can do, from `INFO` and LIVE (shared mapping, no schema strings in the UI). */
    val capabilities: DeviceCapabilities = DeviceCapabilities.from(snapshot.info),
    /** The PM2.5 NowCast of this thing from the phone archive (#93), null until it has the hours. */
    val nowCast: Pm25NowCast? = null,
    /** The [QcFlags] of the live sample (#91). */
    val liveFlags: Int = QcFlags.NONE,
    /** What the phone knows of the GPS receiver while the link is ready, null without one. */
    val gps: GpsSight? = null,
    /** What the person calls this sensor on this phone. */
    val nickname: String? = null,
    /** The newest reading of this sensor on this phone, null while the archive is being read. */
    val kept: KeptReading? = null,
) {
    /** The name of the page. */
    val shownName: String? get() = nickname ?: snapshot.name

    /** The live sample read through the template, null before both exist. */
    val reading: LiveReading? = capabilities.reading(snapshot.live)

    /** What the air hero shows, the NowCast when there is one, else the live sample, with its flags. */
    val airReading: NowReading get() = NowReading.of(reading, nowCast, liveFlags)

    /** Nothing links this phone to the sensor and nothing is trying to. */
    val away: Boolean get() = snapshot.thing.offersReconnect

    /** [away] with nothing more to say about it. A link that failed, or a pairing that needs repair, has its reason in the banner. */
    val notConnected: Boolean get() = away && snapshot.connection is ConnectionState.Disconnected && !snapshot.needsPairingRepair

    /**
     * Whether the hero is the reading this phone kept ([KeptReadingCard]) and not the one of the sensor. That is while no
     * live sample is there, and without a link also when the archive is newer than the last sample. A reading with a time ahead
     * of this phone is not known to be newer.
     */
    val showsKept: Boolean
        get() {
            val kept = kept ?: return false
            val keptMs = kept.reading?.let { it.endEpochS * 1000 }
            return when {
                liveSupport == LiveSupport.UNSUPPORTED -> false
                snapshot.live == null -> away || keptMs != null
                snapshot.connection.isReady -> false
                else -> keptMs != null && keptMs > (snapshot.liveAtEpochMs ?: 0) && !kept.isAheadOf(Clock.System.now().toEpochMilliseconds())
            }
        }

    /** Whether the live values can show yet, see [LiveSupport]. */
    val liveSupport: LiveSupport
        get() = when {
            snapshot.info == null -> LiveSupport.PENDING
            capabilities.thing == null -> LiveSupport.UNSUPPORTED
            else -> LiveSupport.READY
        }

    /** The particle reading (mood and PM2.5) applies to this device and sample. */
    val showsAirCards: Boolean get() = capabilities.showsAirCards(snapshot.live)

    /** The family presenter the Thing's capabilities pick, see [HeroRegistry]. */
    val presenter: FamilyPresenter = HeroRegistry.presenterFor(capabilities.capabilities)

    /** The board's power columns, found by observed property. */
    val power: BoardPower = BoardPower.of(capabilities.thing)

    /** The other sensors beside the headline one, each with its own readings. Empty where the presenter lists them already. */
    val otherSensors: List<SensorReadings> =
        capabilities.thing?.let { thing -> presenter.headline(thing, reading)?.let { otherSensors(thing, it, presenter.unshown(thing, reading)) } }.orEmpty()

    val cards: List<TodayCard> get() = todayCards(this)

    /**
     * The one STATUS `nt` notice to show at every level, the raised bit of highest priority, as the board
     * screen shows it. Only while the link is ready, so a STATUS from an earlier link never shows as current.
     */
    val notice: StatusNotice? get() = snapshot.status?.topNotice?.takeIf { snapshot.connection.isReady }
}

/**
 * Whether Today can read LIVE. [PENDING] while `INFO` has not arrived, a quiet wait. [UNSUPPORTED]
 * only once `INFO` arrived with a dictionary the app has no template for. [READY] otherwise.
 */
enum class LiveSupport { PENDING, UNSUPPORTED, READY }

/** The cards of Today, in screen order. Each one is a stable list key. */
enum class TodayCard(val key: String) {
    /** The hero slot, drawn by the [FamilyPresenter]. */
    NOW("now"),
    TODAY_SO_FAR("today"),
    ENVIRONMENT("environment"),
    SMART_SYNC("smart-sync"),
    CLOCK("clock"),
    READINGS("readings"),
    PARTICLES("particles"),

    /** The measured columns no other card shows, see [FamilyPresenter.otherReadings]. */
    METRICS("metrics"),

    /** The board's other sensors that measure what the headline sensor measures too, see [otherSensors]. */
    SENSORS("sensors"),
    BOARD("board"),
    STORAGE("storage"),
    DEVICE_INFO("info"),
}

/**
 * Which cards Today shows, the same on both platforms. Simple has the hero, today so far and Smart
 * Sync. Detailed adds the board, storage and the device card. Developer adds
 * the clock. The
 * [FamilyPresenter] adds its own cards after today so far and before the board, so the air
 * family keeps its environment, readings and particle cards. A thing gets one card of the readings no
 * other card shows, only when there is one, and an air thing only once a sample is there. A thing with several sensors for one quantity gets a card of the other
 * sensors, whether the headline one answers or not. A sensor that is away since the app started has no board and no storage card,
 * which would only say that they wait. Conditional cards sit after the first one, so a
 * level change never moves the
 * top of the list.
 */
fun todayCards(state: TodayUiState): List<TodayCard> = buildList {
    val presenter = state.presenter
    add(TodayCard.NOW)
    add(TodayCard.TODAY_SO_FAR)
    addAll(presenter.simpleCards(state))
    add(TodayCard.SMART_SYNC)
    // The clock is set automatically. Only Developer sees its state.
    if (state.level.developer) add(TodayCard.CLOCK)
    val nothingRead = state.showsKept && state.snapshot.info == null
    if (state.level.detailed) {
        addAll(presenter.detailedCards(state))
        if (state.otherSensors.isNotEmpty()) add(TodayCard.SENSORS)
        if (!nothingRead && (presenter.boardTemperature(state) || state.power.battery != null)) add(TodayCard.BOARD)
        if (!nothingRead || state.snapshot.status != null) add(TodayCard.STORAGE)
        if (state.snapshot.info != null) add(TodayCard.DEVICE_INFO)
    }
}

/**
 * Plain-language sync state, derived only from what the platform reports. A run that ended early
 * is [STOPPED] (the user, another action or the OS ended it) or [FAILED], never caught up.
 * [LISTING] is the file list read after a connect, or by a running sync until its total is known.
 */
enum class SyncMood { RUNNING, LISTING, NEW, CAUGHT_UP, SOME_FAILED, STOPPED, FAILED, AWAY, READY, EMPTY }

/** How long a run or a list proves that all files are here. The boards close a file about every quarter of an hour. */
internal const val ALL_HERE_MS = 15 * 60_000L

/**
 * True while this phone knows that it has every file of the sensor: after a run that saved all of them, or a whole list
 * that left nothing to copy ([newFiles] is 0), for [ALL_HERE_MS].
 */
fun allFilesHere(sync: SyncProgress, newFiles: Int?, listedAtMs: Long?, nowMs: Long): Boolean {
    // The clock of the page can be a second behind. A time further ahead is from a clock that was set back.
    fun recent(atMs: Long?) = atMs != null && nowMs - atMs in -60_000 until ALL_HERE_MS
    return (sync.savedAll && !sync.running && recent(sync.finishedAtEpochMs)) || (newFiles == 0 && recent(listedAtMs))
}

/**
 * What the one line of sync says. [newFiles] is what the last file list left to copy, null without a list, and [allHere]
 * comes from [allFilesHere]. Without a link, when the sensor is [away], a list of before says nothing any more.
 */
fun syncMood(
    sync: SyncProgress,
    archive: TodayArchive,
    listing: Boolean = false,
    newFiles: Int? = null,
    away: Boolean = false,
    allHere: Boolean = false,
): SyncMood {
    val reason = sync.endReason
    return when {
        sync.listing -> SyncMood.LISTING
        sync.running -> SyncMood.RUNNING
        listing -> SyncMood.LISTING
        reason == SyncEndReason.STOPPED || reason == SyncEndReason.INTERRUPTED -> SyncMood.STOPPED
        reason != null && reason != SyncEndReason.COMPLETED -> SyncMood.FAILED
        sync.finishedAtEpochMs != null && sync.failures.isNotEmpty() -> SyncMood.SOME_FAILED
        away -> SyncMood.AWAY
        newFiles != null && newFiles > 0 -> SyncMood.NEW
        allHere -> SyncMood.CAUGHT_UP
        archive.files > 0 -> SyncMood.READY
        else -> SyncMood.EMPTY
    }
}

/** The line for a [SyncMood.STOPPED] or [SyncMood.FAILED] ending, or [UiText.None] for any other mood. */
internal fun syncEndLine(sync: SyncProgress, level: DetailLevel): UiText {
    val reason = sync.endReason
    return if (sync.running || reason == null || reason == SyncEndReason.COMPLETED) UiText.None else reason.cardText(level.developer)
}
