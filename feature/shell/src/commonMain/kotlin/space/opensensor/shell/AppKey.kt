package space.opensensor.shell

import androidx.navigation3.runtime.NavKey
import androidx.savedstate.serialization.SavedStateConfiguration
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.polymorphic
import kotlinx.serialization.modules.subclassesOfSealed

/**
 * Every destination of the app, on both platforms. A key added elsewhere must join this hierarchy,
 * so [AppNavConfig] can save it without reflection (iOS has none).
 */
@Serializable
sealed interface AppKey : NavKey

/** The public sensor map. The phone opens on it while it has no sensor ([rememberFirstTab]). */
@Serializable
data object DiscoverKey : AppKey

/** Find and pick a logger. The root of the My devices tab. */
@Serializable
data object ScanKey : AppKey

/** App settings, the root of the Settings tab. Device settings live in the Device section. */
@Serializable
data object SettingsKey : AppKey

/** Live readings and device health for the connected logger. */
@Serializable
data class TodayKey(val address: String) : AppKey

/** Day, week, month and year charts from the phone archive of one logger (no session needed). */
@Serializable
data class HistoryKey(val address: String) : AppKey

/** Manifest, sync and export for the connected logger. */
@Serializable
data class FilesKey(val address: String) : AppKey

/**
 * Device configuration. Pairing mode, Wi-Fi, LAN token, bonds (protocol v2). With [atUpload] the page opens
 * at the Cloud upload card, for the notice that an upload stopped.
 */
@Serializable
data class DeviceKey(val address: String, val atUpload: Boolean = false) : AppKey

/** Advanced mode only. Raw status JSON, frame log, device log, raw commands. */
@Serializable
data class DebugKey(val address: String) : AppKey

/** Detailed level and up. One archived file decoded by the app's Parquet reader. */
@Serializable
data class FileMetricsKey(val thing: String, val name: String) : AppKey

/**
 * The Add sensor wizard (`:feature:setup`), full screen over My devices. [resume] reopens Finish
 * setup for an added sensor at Location. [pick] is a new sensor tapped on My devices, which the
 * wizard pairs at once, then opens Name. With [offer] the pick asked for setup by itself (#272), so
 * the wizard only lists it first on Find and pairing waits for the owner's tap.
 *
 * [opening] differs each time the wizard opens. Navigation 3 keeps what belongs to a key until its page has
 * faded out, so the same key opened again right after Back would bring back the wizard that was just closed.
 */
@Serializable
data class SetupKey(
    val resume: String? = null,
    val pick: String? = null,
    val pickName: String? = null,
    val offer: Boolean = false,
    val opening: Long = 0,
) : AppKey

/** Saves every [AppKey] in a back stack, the same way on Android and iOS. */
@OptIn(ExperimentalSerializationApi::class)
val AppNavConfig: SavedStateConfiguration = SavedStateConfiguration {
    serializersModule = SerializersModule {
        polymorphic(NavKey::class) {
            subclassesOfSealed<AppKey>()
        }
    }
}
