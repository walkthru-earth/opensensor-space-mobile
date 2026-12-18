package space.opensensor.data.history

import android.util.Log
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import space.opensensor.archive.ArchiveIndex
import space.opensensor.archive.ArchiveStore
import space.opensensor.data.archive.RoomDerivedDays
import space.opensensor.data.coroutines.IoDispatcher
import space.opensensor.data.local.database.DerivedDayDao
import space.opensensor.data.local.database.MetricBucketDao
import space.opensensor.storage.AtomicFiles
import space.opensensor.storage.DerivedQuota
import space.opensensor.storage.StorageRoots
import javax.inject.Singleton

/**
 * Android's wiring of the shared derive pipeline of `:core:history` (#304). The deriver, the derived
 * store and the Day view reader are the classes iOS runs. Room holds the derived days and tiers.
 */
@Module
@InstallIn(SingletonComponent::class)
object HistoryModule {
    /** `cacheDir/derived/v1`, a cache the OS or the quota may clear (#61). */
    @Provides
    @Singleton
    fun provideDerivedStore(roots: StorageRoots, atomic: AtomicFiles): DerivedStore = DerivedStore.of(roots, atomic)

    @Provides
    @Singleton
    fun provideDerivedDays(bucketDao: MetricBucketDao, dayDao: DerivedDayDao): DerivedDays = RoomDerivedDays(bucketDao, dayDao)

    /** The Day view reads a derived day file only under the signature the deriver recorded. */
    @Provides
    @Singleton
    fun provideDerivedDayFiles(store: DerivedStore, days: DerivedDays, indexer: HistoryIndexer): DerivedDayFiles =
        DerivedDayReader(store, days, indexer.templates)

    @Provides
    @Singleton
    fun provideHistoryDeriver(
        store: ArchiveStore,
        index: ArchiveIndex,
        days: DerivedDays,
        derived: DerivedStore,
        indexer: HistoryIndexer,
        quota: DerivedQuota,
        orchestrator: HistoryOrchestrator,
        backfill: DeriveBackfill,
        @IoDispatcher io: CoroutineDispatcher,
    ): HistoryDeriver = HistoryDeriver(
        store = store,
        index = index,
        days = days,
        derived = derived,
        repair = indexer.repair,
        clockAnchors = indexer.clockAnchors,
        quota = quota,
        orchestrator = orchestrator,
        templates = indexer.templates,
        backfill = backfill,
        io = io,
        log = { Log.i(TAG, it) },
        debug = { Log.d(TAG, it) },
    )

    private const val TAG = "HistoryDeriver"
}
