package space.opensensor

import space.opensensor.device.HostedPlace
import space.opensensor.device.HostedPlacePorts
import space.opensensor.device.OFFERS_HOSTED_PLACE
import space.opensensor.device.PlaceDesk
import space.opensensor.device.PlaceReceipt
import space.opensensor.device.PlaceReceipts
import space.opensensor.net.UrlSessionJsonEngine
import kotlin.experimental.ExperimentalNativeApi

/** The way to a hosted place with nothing typed. [ports] is null while the switch in the code is off. */
internal object HostedPlaceIos {
    val receipts = PlaceReceipts(KeychainPlaceVault) { KeychainPlaceVault.random(PlaceReceipt.BYTES) }

    /** One desk for the process, so two screens never ask for a key at the same time. A debug build asks the one for tests. */
    val ports: HostedPlacePorts? by lazy {
        if (!OFFERS_HOSTED_PLACE) return@lazy null
        @OptIn(ExperimentalNativeApi::class)
        val place = if (Platform.isDebugBinary) HostedPlace.DEVELOPMENT else HostedPlace.PRODUCTION
        HostedPlacePorts(PlaceDesk(place, UrlSessionJsonEngine.create()), receipts, settingsRepository.showPublicSensors)
    }
}
