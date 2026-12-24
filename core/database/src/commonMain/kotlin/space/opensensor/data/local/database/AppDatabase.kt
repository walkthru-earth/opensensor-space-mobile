package space.opensensor.data.local.database

import androidx.room.AutoMigration
import androidx.room.ConstructedBy
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.RoomDatabaseConstructor
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO

/**
 * The one database of both phones, `opensensor.db`, opened through [configured] with the bundled SQLite
 * driver. Android uses every table. iOS uses `archived_file`, `pruned_file`, `list_cursor`, `thing_source`,
 * `thing_place`, `known_device` and `thing_epoch`. The other tables stay empty there, so one schema and one
 * version serve both (#100, #303).
 *
 * The schema is exported to `core/database/schemas/`. Version 2 adds `list_cursor` (#95) through an
 * automatic migration, since a new table needs no hand written step. Version 3 adds `thing_source`
 * (#223) through [Migration2To3], which also gives every Thing already stored a source row. Version 4
 * adds `thing_place` (#226), the cell of each own fixed Thing, through an automatic migration. Version 5
 * adds the footer digests to `archived_file` through [Migration4To5], which reopens every indexed row.
 * Version 6 adds the upload time and the `(thing, sha256)` index to `archived_file` (#273) through an
 * automatic migration. Version 7 adds `moving` to `thing_place` (#263) through an automatic
 * migration, false for every place already stored. Version 8 clears plaintext LAN tokens through
 * [Migration7To8].
 *
 * There is no destructive fallback. `sensor_installation` holds what a person typed or scanned, and
 * published builds go back to version 1, so each step stays and a version with no step
 * fails to open instead of losing rows. [databaseGate] turns that into one message on both phones.
 * `metric_bucket` and `derived_day` are caches of the archive that `HistoryDeriver` rebuilds.
 */
@ConstructedBy(AppDatabaseConstructor::class)
@Database(
    entities = [KnownDevice::class, ArchivedFile::class, MetricBucket::class, DerivedDay::class, ThingEpoch::class, SensorInstallation::class, PrunedFileEntity::class, ListCursorEntity::class, ThingSourceEntity::class, ThingPlaceEntity::class],
    version = AppDatabase.VERSION,
    exportSchema = true,
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 3, to = 4), AutoMigration(from = 5, to = 6), AutoMigration(from = 6, to = 7)],
)
abstract class AppDatabase : RoomDatabase() {
    // Internal, so the apps reach a DAO only through [GatedDaos].
    internal abstract fun knownDeviceDao(): KnownDeviceDao
    internal abstract fun archivedFileDao(): ArchivedFileDao
    internal abstract fun metricBucketDao(): MetricBucketDao
    internal abstract fun derivedDayDao(): DerivedDayDao
    internal abstract fun thingEpochDao(): ThingEpochDao
    internal abstract fun sensorInstallationDao(): SensorInstallationDao
    internal abstract fun prunedFileDao(): PrunedFileDao
    internal abstract fun listCursorDao(): ListCursorDao
    internal abstract fun thingSourceDao(): ThingSourceDao
    internal abstract fun thingPlaceDao(): ThingPlaceDao

    companion object {
        /** The schema version this build writes. */
        const val VERSION: Int = 8

        /** The file name on both phones. */
        const val FILE_NAME: String = "opensensor.db"

        /**
         * The settings both phones open the database with: the bundled SQLite driver
         * (the same SQLite build and file format on Android and iOS) and queries on the IO dispatcher.
         */
        fun configured(builder: RoomDatabase.Builder<AppDatabase>): AppDatabase = builder
            .setDriver(BundledSQLiteDriver())
            .addMigrations(Migration2To3, Migration4To5, Migration7To8)
            .setQueryCoroutineContext(Dispatchers.IO)
            .build()
    }
}

/** Room generates the actual for each target, so iOS opens the database without reflection. */
@Suppress("KotlinNoActualForExpect")
expect object AppDatabaseConstructor : RoomDatabaseConstructor<AppDatabase> {
    override fun initialize(): AppDatabase
}
