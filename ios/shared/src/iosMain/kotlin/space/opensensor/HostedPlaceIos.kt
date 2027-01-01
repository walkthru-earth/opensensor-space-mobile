package space.opensensor

import kotlinx.coroutines.CancellationException
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import space.opensensor.device.HostedPlace
import space.opensensor.device.HostedPlacePorts
import space.opensensor.device.OFFERS_HOSTED_PLACE
import space.opensensor.device.OFFERS_TRIPS
import space.opensensor.device.PlaceDesk
import space.opensensor.device.PlaceReceipt
import space.opensensor.device.PlaceReceipts
import space.opensensor.device.VaultOfThisInstall
import space.opensensor.net.UrlSessionJsonEngine
import space.opensensor.settings.iosSettingsFilePath
import space.opensensor.storage.createProtectedDirectory

/** The way to a hosted place with nothing typed. [ports] is null while the switch in the code is off. */
internal object HostedPlaceIos {
    /** Beside the settings, so it goes with the app and comes back with a backup of this phone. */
    private val installed by lazy { iosSettingsFilePath().substringBeforeLast('/') + "/places-installed" }

    private val vault = VaultOfThisInstall(
        KeychainPlaceVault,
        known = { NSFileManager.defaultManager.fileExistsAtPath(installed) },
        clear = KeychainPlaceVault::clear,
        remember = {
            createProtectedDirectory(installed.substringBeforeLast('/'), "cannot make the settings folder")
            check(NSFileManager.defaultManager.createFileAtPath(installed, NSData(), null)) { "no mark of this install" }
        },
    )

    /** Takes the receipts of an earlier install away. A try that fails runs again with the first use of a receipt. */
    suspend fun start() {
        try {
            vault.settle()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            println("places: start failed, ${e::class.simpleName}")
        }
    }

    val receipts = PlaceReceipts(vault) { KeychainPlaceVault.random(PlaceReceipt.BYTES) }

    /** One desk of each store for the process, so two screens never ask for a key at the same time. */
    val ports: HostedPlacePorts? by lazy {
        if (!OFFERS_HOSTED_PLACE) return@lazy null
        val engine = UrlSessionJsonEngine.create()
        HostedPlacePorts(HostedPlace.entries.map { PlaceDesk(it, engine) }, receipts, settingsRepository.showPublicSensors, trips = OFFERS_TRIPS)
    }
}
