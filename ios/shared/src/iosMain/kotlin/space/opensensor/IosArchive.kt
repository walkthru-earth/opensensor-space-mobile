@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package space.opensensor

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSUserDomainMask
import space.opensensor.archive.ArchiveIndex
import space.opensensor.archive.ArchiveLayout
import space.opensensor.archive.ExportEntry
import space.opensensor.archive.IosArchiveStore
import space.opensensor.archive.IosClockAnchorStore
import space.opensensor.archive.IosExportSpace
import space.opensensor.archive.PrunedFiles
import space.opensensor.archive.directoryEntries
import space.opensensor.data.archive.IosArchiveDatabase
import space.opensensor.data.history.ArchiveIndexRepair
import space.opensensor.data.history.CellTrackReader
import space.opensensor.data.history.DerivedDayReader
import space.opensensor.data.history.DerivedStore
import space.opensensor.data.history.HistoryDeriver
import space.opensensor.data.history.HistoryOrchestrator
import space.opensensor.data.history.HistorySeriesReader
import space.opensensor.data.history.HistoryStartup
import space.opensensor.data.history.HistoryTiers
import space.opensensor.data.history.LegacyFileCleanup
import space.opensensor.data.history.TemplateRederive
import space.opensensor.data.history.UtcDayRange
import space.opensensor.data.local.database.KnownDeviceDao
import space.opensensor.data.local.database.ThingEpochDao
import space.opensensor.data.local.database.isDiskFull
import space.opensensor.data.sync.DeviceCoordinator
import space.opensensor.data.sync.ListCursors
import space.opensensor.data.sync.StorageJanitor
import space.opensensor.data.sync.ThingPlaces
import space.opensensor.data.sync.ThingSources
import space.opensensor.map.MapCache
import space.opensensor.net.BlockCache
import space.opensensor.net.DiskBlockStore
import space.opensensor.net.UrlSessionRangeEngine
import space.opensensor.settings.OldFilesChoice
import space.opensensor.settings.OldFilesPlan
import space.opensensor.settings.OldFilesRange
import space.opensensor.settings.OldFilesResult
import space.opensensor.settings.StorageControls
import space.opensensor.settings.StorageUsage
import space.opensensor.storage.AtomicFiles
import space.opensensor.storage.DatabaseGate
import space.opensensor.storage.DerivedQuota
import space.opensensor.storage.IosAtomicFiles
import space.opensensor.storage.IosStorageBudget
import space.opensensor.storage.IosStorageTree
import space.opensensor.storage.QuotaEnforcer
import space.opensensor.storage.StorageBudget
import space.opensensor.storage.StorageClass
import space.opensensor.storage.StorageRole
import space.opensensor.storage.StorageRoots
import space.opensensor.templates.BoardDescriptors
import space.opensensor.templates.TemplateHrefs

/**
 * The one phone archive of the iOS process: the store, its Room index and tiers, the shared derive
 * and the History reader. The sync runner and History share the same index instance, so a file
 * saved by a sync shows in History without a relaunch.
 */
internal object IosArchive {
    val store: IosArchiveStore by lazy { IosArchiveStore.inApplicationSupport() }

    /** The shared Room tables in `Application Support/database/opensensor.db`, after the one time receipt import. */
    private val database by lazy { IosArchiveDatabase(store, "$base/database") }

    /**
     * Opens the database for the whole app. While it cannot open, the shell shows one message, the saved
     * sensors stay unread, and the History start and Auto-sync do nothing.
     */
    val gate: DatabaseGate get() = database.gate
    val index: ArchiveIndex get() = database.index
    private val clockAnchorsRoot get() = store.finalRoot + "-clock-anchors"
    val clockAnchors by lazy { IosClockAnchorStore(clockAnchorsRoot) }

    /** Files removed in Settings, which sync skips. Kept outside the thing directories. */
    val pruned: PrunedFiles get() = database.pruned

    /** Where each station's incremental list left off, beside the index. */
    val cursors: ListCursors get() = database.cursors

    /** Where each Thing's data comes from, by Thing UUID, beside the index. */
    val sources: ThingSources get() = database.sources

    /** Each own fixed Thing's saved cell, for its pin on Discover (#226). Only the cell, never coordinates. */
    val places: ThingPlaces get() = database.places

    /** The known sensors of My devices, without the LAN token (#303). */
    val knownDevices: KnownDeviceDao get() = database.knownDevices

    /** Each known sensor's thing generations, current and older. */
    val thingEpochs: ThingEpochDao get() = database.thingEpochs

    /**
     * Drops the saved cells and the receipts and stores of [things] once their sensor is forgotten, so none stays on the phone.
     * Throws when the Keychain kept one. The sensor then stays in the list, and the person can forget it again.
     */
    suspend fun forgetPlaces(things: List<String>) {
        val left = things.count {
            places.remove(it)
            !HostedPlaceIos.receipts.forget(it)
        }
        check(left == 0) { "the Keychain kept a receipt" }
    }

    /** The History tiers, Room's `metric_bucket`, which [deriver] keeps in step with the archive. */
    val tiers: HistoryTiers get() = database.tiers
    val reader: HistorySeriesReader by lazy {
        HistorySeriesReader(store, index, tiers, derived = DerivedDayReader(derivedStore, database.derivedDays), gate = gate)
    }

    /** The rows' own cells, for the track of a History window. */
    val tracks by lazy { CellTrackReader(store, index, Dispatchers.Default, gate) }

    /**
     * The archive's one coordinator, shared by sync, the janitor, the index repair and [oldFiles]. It
     * admits one sync per thing and holds the writer leases, thing gates and tombstones.
     */
    val coordinator: DeviceCoordinator by lazy { DeviceCoordinator(pruned) }

    /** The shared index repair. Only [history] and [deriver] run it, so no backfill runs outside a pass. */
    private val repair by lazy {
        ArchiveIndexRepair(
            store,
            index,
            writers = coordinator,
            onTemplateDigest = boardDescriptors::confirm,
            onTemplateLink = templateHrefs::request,
        )
    }

    /** The shared order of the History passes (#100), the backfill then [deriver]. */
    private val history by lazy { HistoryOrchestrator(repair, index, log = ::println) }

    /** The derive pipeline Android runs too (#304). Every pass goes through [history]. */
    private val deriver by lazy {
        HistoryDeriver(store, index, database.derivedDays, derivedStore, repair, clockAnchors, derivedQuota, history, io = Dispatchers.IO, log = ::println)
    }

    /**
     * Fetches the template an indexed file's footer href names when nothing resolves its desc (#260).
     * One anonymous, read only GET per desc, only on the firmware template host, never a redirect, and
     * only while the Settings switch for public data is on.
     */
    private val templateHrefs by lazy {
        TemplateHrefs(
            engine = UrlSessionRangeEngine.create(allowsExpensive = true, allowsConstrained = true, followRedirects = false),
            descriptors = boardDescriptors,
            allowed = settingsRepository.showPublicSensors,
            log = ::println,
        )
    }

    /**
     * The shared History start (#125). The janitor and the feed block quota first, then the backfill,
     * then [deriver], and again whenever a record waits for its index. The first step waits for [gate].
     * [startIndexRepair] starts it once.
     */
    val historyStartup by lazy { HistoryStartup(history, { gate.awaitOpen(); janitor.run() }, { feedBlocks.enforce() }, log = ::println, rederive = templateRederive, templateHrefs = templateHrefs::run) }

    /** The one template gate of the process, which [historyStartup] watches. */
    private val templateRederive by lazy { TemplateRederive(index, log = ::println) }

    private val base get() = store.finalRoot.substringBeforeLast('/')

    /** Rebuildable data lives in `Library/Caches` (#61). */
    val roots: StorageRoots by lazy {
        StorageRoots(
            mapOf(
                StorageRole.Archive to store.finalRoot,
                StorageRole.Partials to store.partialRoot,
                StorageRole.ClockAnchors to clockAnchorsRoot,
                StorageRole.Derived to "${cachesDirectory()}/${ArchiveLayout.DERIVED}",
                StorageRole.Temp to "$base/${AtomicFiles.TEMP_DIR}",
                StorageRole.Exports to IosExportSpace.temporaryRoot(),
                StorageRole.FeedBlocks to "${cachesDirectory()}/feed-blocks",
                StorageRole.Templates to "${cachesDirectory()}/board-templates",
            ),
        )
    }

    /** Free space per class, asked before a sync opens any file (#55). */
    val budget: StorageBudget by lazy { IosStorageBudget(roots) }

    /**
     * iOS has no per app cache quota call, so the derived quota is the stored policy's, read at each
     * enforcement.
     */
    val derivedQuota: DerivedQuota by lazy {
        DerivedQuota(QuotaEnforcer(roots, IosStorageTree(), log = ::println)) { settingsRepository.current().retention.derivedQuotaBytes }
    }

    /** Board templates sensors served over `GET_DESCRIPTOR` (#191), in `Library/Caches`, keyed by SHA-256. */
    val boardDescriptors: BoardDescriptors by lazy {
        BoardDescriptors(DiskBlockStore(roots.rootOf(StorageRole.Templates), derivedAtomic, IosStorageTree()))
    }

    /**
     * The disk block cache of the public feed (#94), in `Library/Caches` where iOS purges it under
     * storage pressure. iOS has no per app cache quota call, so the quota is the stored policy's, and
     * 0 while the volume runs low. [startIndexRepair] applies it once at start.
     */
    val feedBlocks: BlockCache by lazy {
        val store = DiskBlockStore(roots.rootOf(StorageRole.FeedBlocks), derivedAtomic, IosStorageTree())
        BlockCache(store, quotaBytes = {
            settingsRepository.current().retention.blockCacheQuotaWithin(Long.MAX_VALUE, budget.freeBytes(StorageClass.Rebuildable))
        })
    }

    /**
     * The Settings Storage card. Clearing touches the derived day files, the feed blocks and the map
     * tiles only (#61). Old format sensor files leave the phone only through [oldFiles], after the user
     * confirms. Sync skips them until the user chooses Download again.
     */
    val storageControls: StorageControls by lazy {
        object : StorageControls {
            override suspend fun usage(): StorageUsage {
                val used = budget.usage()
                return StorageUsage(
                    sensorFilesBytes = used[StorageClass.Durable] ?: 0L,
                    historyCacheBytes = used[StorageClass.Rebuildable] ?: 0L,
                    mapCacheBytes = withContext(Dispatchers.IO) { MapCache.bytes() },
                    temporaryBytes = used[StorageClass.Scratch] ?: 0L,
                )
            }

            override suspend fun clearHistoryCache() {
                withContext(Dispatchers.IO) { derivedQuota.clear() }
                feedBlocks.clear()
            }

            override suspend fun clearMapCache() = MapCache.clear()

            override suspend fun archiveDays(): OldFilesRange? = oldFiles.archiveDays()?.let { OldFilesRange(it.fromEpochDay, it.toEpochDay) }

            override suspend fun findOldFiles(dates: OldFilesChoice): OldFilesPlan {
                val plan = when (dates) {
                    OldFilesChoice.EveryDate -> oldFiles.planEveryDate()
                    is OldFilesChoice.Days -> oldFiles.plan(UtcDayRange(dates.range.fromEpochDay, dates.range.toEpochDay))
                }
                return OldFilesPlan(plan.files, plan.bytes, plan.things, dates, skipped = plan.skipped, handle = plan)
            }

            override suspend fun removeOldFiles(plan: OldFilesPlan): OldFilesResult {
                val planned = plan.handle as? LegacyFileCleanup.Plan ?: return OldFilesResult(0, 0, plan.files)
                val report = oldFiles.remove(planned)
                return OldFilesResult(report.removed, report.bytes, report.kept, report.failed, report.rebuildFailed, report.mayReturn)
            }

            override suspend fun removedFiles(): Int = pruned.observeAll().first().size

            override suspend fun downloadRemovedAgain() {
                pruned.clear()
            }
        }
    }

    /**
     * The phone only cleanup of old format files behind Settings. The index change already
     * rebuilds the derived days through [startIndexRepair], the explicit rebuild runs it now and also
     * visits the things whose files all went, so their stale day files are removed.
     */
    private val oldFiles by lazy {
        LegacyFileCleanup(
            store = store,
            index = index,
            roots = roots,
            tree = IosStorageTree(),
            writers = coordinator,
            io = Dispatchers.IO,
            afterRemoval = { deriver.deriveAfterRemoval(it) },
            log = ::println,
            isDiskFull = ::isDiskFull,
        )
    }

    // Temps stay in Application Support, on the same volume as Library/Caches, where the janitor sweeps them.
    private val derivedAtomic by lazy { IosAtomicFiles("$base/${AtomicFiles.TEMP_DIR}") }
    private val derivedStore by lazy { DerivedStore.of(roots, derivedAtomic) }
    private val janitor by lazy {
        StorageJanitor(roots, IosStorageTree(), store, index, Dispatchers.IO, log = ::println, quota = derivedQuota, coordinator = coordinator, keepDays = { deriver.keepDaysOf(it) }, cursors = cursors)
    }

    /**
     * A failure that escapes a launch here would end the process on Kotlin/Native, so the scope logs
     * the class name only. Each loop catches its own errors first, and this is the last guard.
     */
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default +
            CoroutineExceptionHandler { _, e -> println("archive task ended: ${e::class.simpleName}") },
    )
    private var started = false

    /** Called under the SYNC or COMMAND lease, so it only saves the receipt. */
    suspend fun recordClockAnchor(thing: String, boot: String, utcNs: Long, monotonicUs: Long) {
        deriver.persistClockAnchor(thing, boot, utcNs, monotonicUs)
    }

    /** Tells History what a whole listing of [thing] named, see `HistoryDeriver.releaseUnlisted`. */
    suspend fun releaseUnlisted(thing: String, listed: Set<String>) = deriver.releaseUnlisted(thing, listed)

    /**
     * The daily export's listing (#301), the same steps as Android. One derive pass builds every day
     * whose sources changed and every current day the quota or iOS evicted, so no day is missing or
     * older than its sources, then the `derived/v1` files are listed under the zip names
     * Android uses. Files runs it inside [holdingDailyFiles], so nothing it listed is evicted until the
     * zip is staged.
     */
    suspend fun dailyFiles(): List<ExportEntry> {
        deriver.ensureDailyFiles()
        return withContext(Dispatchers.IO) { derivedStore.shareable(directoryEntries(derivedStore.root, ArchiveLayout.DERIVED)) }
    }

    /** Runs [block] with the derived quota paused, the hold of the daily export. */
    suspend fun <T> holdingDailyFiles(block: suspend () -> T): T = derivedQuota.holding(block)

    /**
     * History index repair (F39): at start, and again whenever a record is waiting for its index,
     * fills the index columns of every verified file from its Parquet footer. It only reads files.
     * Call on the main thread. Safe to call more than once, the first call starts it.
     */
    fun startIndexRepair() {
        if (started) return
        started = true
        // The startup sweep of #60, the feed block quota, the backfill and the derive, in the shared order.
        historyStartup.start(scope, deriveThings = { deriver.deriveStale(it) }) { deriver.deriveStale() }
        scope.launch { HostedPlaceIos.start() }
        // Cached served templates register before a sensor's own copy is asked for.
        scope.launch {
            try {
                boardDescriptors.load()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                println("board template cache unreadable: ${e::class.simpleName}")
            }
        }
        // Every archive change, a sync's new file or a removal, derives again after any backfill in flight.
        scope.launch {
            index.observeAll().conflate().collect {
                try {
                    deriver.deriveStale()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Originals and receipts survive; the next archive change or process start retries.
                    println("derived history retry needed: ${e::class.simpleName}")
                }
            }
        }
    }
}

/**
 * The sync runner over the process archive, so History sees what it saves. Swift calls this once
 * (`IosArchiveKt.sharedSensorSync()`), which also starts the History index repair.
 */
fun sharedSensorSync(): SensorSync {
    IosArchive.startIndexRepair()
    return SensorSync(IosArchive.store, IosArchive.index, Dispatchers.Default, Dispatchers.Main, recordClockAnchor = IosArchive::recordClockAnchor, developer = { settingsRepository.current().detailLevel.developer }, budget = IosArchive.budget, coordinator = IosArchive.coordinator, cursors = IosArchive.cursors, sources = IosArchive.sources, onWholeListing = IosArchive::releaseUnlisted)
}

/** `Library/Caches` of this app. */
internal fun cachesDirectory(): String {
    val url = NSFileManager.defaultManager.URLForDirectory(NSCachesDirectory, NSUserDomainMask, null, true, null)
    return checkNotNull(url?.path) { "Library/Caches is unavailable" }
}
