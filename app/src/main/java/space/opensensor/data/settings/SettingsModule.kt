package space.opensensor.data.settings

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.first
import space.opensensor.device.PlaceReceipts
import space.opensensor.settings.DismissedSetupStore
import space.opensensor.settings.SettingsKeys
import space.opensensor.settings.SettingsRepository
import space.opensensor.settings.createDismissedSetupStore
import space.opensensor.settings.createSettingsDataStore
import java.io.File
import javax.inject.Singleton

/**
 * The shared [SettingsRepository] at the file the old `preferencesDataStore("settings")` used,
 * `files/datastore/settings.preferences_pb`, so an upgrade keeps every choice. One instance per
 * process, as DataStore requires.
 */
@Module
@InstallIn(SingletonComponent::class)
object SettingsModule {
    @Provides
    @Singleton
    fun provideSettingsRepository(@ApplicationContext context: Context): SettingsRepository =
        SettingsRepository(createSettingsDataStore(File(context.filesDir, SettingsKeys.RELATIVE_PATH).absolutePath))

    /** The sensors whose Add sensor wizard was closed, in a file that `data_extraction_rules.xml` leaves out. */
    @Provides
    @Singleton
    fun provideDismissedSetupStore(@ApplicationContext context: Context): DismissedSetupStore =
        createDismissedSetupStore { File(context.filesDir, DismissedSetupStore.RELATIVE_PATH).absolutePath }

    @Provides
    fun provideDeveloperLevel(settings: SettingsRepository): DeveloperLevel =
        DeveloperLevel { settings.detailLevel.first().developer }

    @Provides
    fun provideSensorSettings(settings: SettingsRepository, receipts: PlaceReceipts): SensorSettings = object : SensorSettings {
        override suspend fun forget(address: String) = settings.forgetSensor(address)
        override suspend fun forgetThing(thing: String) {
            receipts.forget(thing)
        }

        override suspend fun setBluetoothRefused(address: String, refused: Boolean) = settings.setBluetoothRefused(address, refused)
        override suspend fun isBluetoothRefused(address: String): Boolean = settings.isBluetoothRefused(address)
    }
}

/**
 * Whether the phone is at the Developer level right now. Automatic device upkeep reads it once per
 * connection: only Developer may keep Wi-Fi sync off on a sensor.
 */
fun interface DeveloperLevel {
    suspend fun developer(): Boolean
}

/** What the phone keeps per sensor outside the database, its nickname and a refusal over Bluetooth, dropped when it is forgotten. */
interface SensorSettings {
    suspend fun forget(address: String)

    /** The same for what the phone keeps by the Thing UUID, the receipt and the store of a hosted place. Also when the board has a new UUID. */
    suspend fun forgetThing(thing: String)

    /** Bonded Bluetooth [refused] the identity of [address], or accepted it again. */
    suspend fun setBluetoothRefused(address: String, refused: Boolean)

    suspend fun isBluetoothRefused(address: String): Boolean
}
