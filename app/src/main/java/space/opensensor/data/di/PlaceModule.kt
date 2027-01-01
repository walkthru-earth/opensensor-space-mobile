package space.opensensor.data.di

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import space.opensensor.data.local.security.EncryptedPlaceVault
import space.opensensor.data.local.security.KeystoreText
import space.opensensor.device.HostedPlace
import space.opensensor.device.HostedPlacePorts
import space.opensensor.device.OFFERS_HOSTED_PLACE
import space.opensensor.device.OFFERS_TRIPS
import space.opensensor.device.PlaceDesk
import space.opensensor.device.PlaceReceipt
import space.opensensor.device.PlaceReceipts
import space.opensensor.net.OkHttpJsonEngine
import space.opensensor.settings.SettingsRepository
import java.io.File
import java.security.SecureRandom
import javax.inject.Singleton

/** The way to a hosted place with nothing typed. [ports] is null while the switch in the code is off. [receipts] are there in any case. */
class HostedPlaceOffer(val ports: HostedPlacePorts?, val receipts: PlaceReceipts)

@Module
@InstallIn(SingletonComponent::class)
object PlaceModule {
    @Provides
    @Singleton
    fun providePlaceReceipts(@ApplicationContext context: Context): PlaceReceipts {
        val text = KeystoreText(EncryptedPlaceVault.KEY_ALIAS)
        return PlaceReceipts(EncryptedPlaceVault(File(context.noBackupFilesDir, EncryptedPlaceVault.FOLDER), Dispatchers.IO, text::encrypt, text::decrypt)) {
            ByteArray(PlaceReceipt.BYTES).also(SecureRandom()::nextBytes)
        }
    }

    /** One desk of each store for the process, so two screens never ask for a key at the same time. */
    @Provides
    @Singleton
    fun provideHostedPlaceOffer(receipts: PlaceReceipts, settings: SettingsRepository): HostedPlaceOffer = HostedPlaceOffer(
        if (OFFERS_HOSTED_PLACE) {
            val engine = OkHttpJsonEngine.create()
            HostedPlacePorts(HostedPlace.entries.map { PlaceDesk(it, engine) }, receipts, settings.showPublicSensors, trips = OFFERS_TRIPS)
        } else {
            null
        },
        receipts,
    )
}
