package space.opensensor.data.local.di

import android.content.Context
import android.util.Log
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import space.opensensor.archive.ArchiveIndex
import space.opensensor.archive.PrunedFiles
import space.opensensor.data.archive.RoomArchiveIndex
import space.opensensor.data.archive.RoomListCursors
import space.opensensor.data.archive.RoomPrunedFiles
import space.opensensor.data.archive.RoomThingPlaces
import space.opensensor.data.archive.RoomThingSources
import space.opensensor.data.local.database.AppDatabase
import space.opensensor.data.local.database.ArchivedFileDao
import space.opensensor.data.local.database.DerivedDayDao
import space.opensensor.data.local.database.GatedDaos
import space.opensensor.data.local.database.KnownDeviceDao
import space.opensensor.data.local.database.ListCursorDao
import space.opensensor.data.local.database.MetricBucketDao
import space.opensensor.data.local.database.PrunedFileDao
import space.opensensor.data.local.database.SensorInstallationDao
import space.opensensor.data.local.database.ThingEpochDao
import space.opensensor.data.local.database.ThingSourceDao
import space.opensensor.data.local.database.appDatabaseGate
import space.opensensor.data.local.database.openAppDatabase
import space.opensensor.data.local.security.LanCredentialStore
import space.opensensor.data.local.security.LanTokenCipher
import space.opensensor.data.local.security.LanTokenCipherContract
import space.opensensor.data.local.security.SecureKnownDeviceDao
import space.opensensor.data.sync.ListCursors
import space.opensensor.data.sync.ThingPlaces
import space.opensensor.data.sync.ThingSources
import space.opensensor.storage.DatabaseGate
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
class DatabaseModule {
    @Provides
    @Singleton
    fun provideTokenCipher(cipher: LanTokenCipher): LanTokenCipherContract = cipher

    @Provides
    @Singleton
    fun provideSecureKnownDeviceDao(daos: GatedDaos, cipher: LanTokenCipherContract): SecureKnownDeviceDao =
        SecureKnownDeviceDao(daos.knownDevices, cipher)

    @Provides
    fun provideKnownDeviceDao(dao: SecureKnownDeviceDao): KnownDeviceDao = dao

    @Provides
    fun provideLanCredentialStore(dao: SecureKnownDeviceDao): LanCredentialStore = dao

    @Provides
    fun provideArchivedFileDao(daos: GatedDaos): ArchivedFileDao = daos.archivedFiles

    @Provides
    fun provideMetricBucketDao(daos: GatedDaos): MetricBucketDao = daos.metricBuckets

    @Provides
    fun provideDerivedDayDao(daos: GatedDaos): DerivedDayDao = daos.derivedDays

    @Provides
    fun provideThingEpochDao(daos: GatedDaos): ThingEpochDao = daos.thingEpochs

    @Provides
    fun provideSensorInstallationDao(daos: GatedDaos): SensorInstallationDao = daos.sensorInstallations

    @Provides
    fun providePrunedFileDao(daos: GatedDaos): PrunedFileDao = daos.prunedFiles

    @Provides
    fun provideListCursorDao(daos: GatedDaos): ListCursorDao = daos.listCursors

    @Provides
    fun provideThingSourceDao(daos: GatedDaos): ThingSourceDao = daos.thingSources

    /** The shared index adapter over `archived_file`, the same class iOS uses (#100). */
    @Provides
    @Singleton
    fun provideArchiveIndex(dao: ArchivedFileDao): ArchiveIndex = RoomArchiveIndex(dao)

    @Provides
    @Singleton
    fun providePrunedFiles(dao: PrunedFileDao): PrunedFiles = RoomPrunedFiles(dao)

    @Provides
    @Singleton
    fun provideListCursors(dao: ListCursorDao): ListCursors = RoomListCursors(dao)

    /** Where each Thing's data comes from, keyed by its UUID, the same adapter iOS uses (#223). */
    @Provides
    @Singleton
    fun provideThingSources(dao: ThingSourceDao): ThingSources = RoomThingSources(dao)

    /** Each fixed Thing's saved cell, read only by Discover (#226). */
    @Provides
    @Singleton
    fun provideThingPlaces(daos: GatedDaos): ThingPlaces = RoomThingPlaces(daos.thingPlaces)

    @Provides
    @Singleton
    fun provideAppDatabase(@ApplicationContext appContext: Context): AppDatabase = openAppDatabase(appContext)

    /** The only DAOs of the app, so every reader and writer goes through the gate. */
    @Provides
    @Singleton
    fun provideGatedDaos(db: AppDatabase, gate: DatabaseGate): GatedDaos = GatedDaos(db, gate)

    /** Work that no screen started asks this gate before it begins. */
    @Provides
    @Singleton
    fun provideDatabaseGate(@ApplicationContext appContext: Context, db: AppDatabase): DatabaseGate =
        appDatabaseGate(appContext, db) { Log.w("DatabaseGate", it) }
}
