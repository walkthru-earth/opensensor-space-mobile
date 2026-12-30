package space.opensensor.settings

import androidx.datastore.core.DataMigration
import androidx.datastore.preferences.core.Preferences
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSUserDefaults
import platform.Foundation.NSUserDomainMask
import space.opensensor.storage.createProtectedDirectory

/**
 * The settings file on iOS, `Application Support/datastore/settings.preferences_pb`. Application
 * Support is private to the app, hidden from the Files app and backed up, as settings should be.
 */
fun iosSettingsFilePath(): String = "${applicationSupport()}/${SettingsKeys.RELATIVE_PATH}"

@OptIn(ExperimentalForeignApi::class)
private fun applicationSupport(): String {
    val base: NSURL = requireNotNull(
        NSFileManager.defaultManager.URLForDirectory(
            directory = NSApplicationSupportDirectory,
            inDomain = NSUserDomainMask,
            appropriateForURL = null,
            create = true,
            error = null,
        ),
    ) { "Application Support is unavailable" }
    return requireNotNull(base.path) { "Bad Application Support path" }
}

/** The one settings repository for the iOS app, with the old UserDefaults values imported once. */
fun iosSettingsRepository(defaults: NSUserDefaults = NSUserDefaults.standardUserDefaults): SettingsRepository =
    SettingsRepository(createSettingsDataStore(iosSettingsFilePath(), listOf(UserDefaultsSettingsMigration(defaults))))

/** The one store of dismissed sensors for the iOS app, beside the settings in [support] but in no backup. */
fun iosDismissedSetupStore(support: String = applicationSupport()): DismissedSetupStore =
    createDismissedSetupStore { notBackedUpFile(support) }

/**
 * Makes the folder of the dismissed sensors under [support] and keeps it out of every backup, then returns
 * the file. The mark is on the folder because each save puts a new file in place of the old one, which
 * would lose a mark. Throws when the folder cannot be marked, so no id is written where a backup finds it.
 */
@OptIn(ExperimentalForeignApi::class)
private fun notBackedUpFile(support: String): String {
    val file = "$support/${DismissedSetupStore.RELATIVE_PATH}"
    val dir = file.substringBeforeLast('/')
    createProtectedDirectory(dir, "cannot create the folder of the dismissed sensors")
    check(NSURL.fileURLWithPath(dir, isDirectory = true).setResourceValue(true, NSURLIsExcludedFromBackupKey, null)) {
        "cannot keep the dismissed sensors out of the backup"
    }
    return file
}

/**
 * Imports the two settings iOS kept in UserDefaults before the shared store (`discover.showPublicSensors`
 * and `settings.unitSystem`), then removes them. A key already in the store wins.
 */
class UserDefaultsSettingsMigration(private val defaults: NSUserDefaults) : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences): Boolean =
        defaults.objectForKey(LEGACY_SHOW_PUBLIC) != null || defaults.objectForKey(LEGACY_UNIT_SYSTEM) != null

    override suspend fun migrate(currentData: Preferences): Preferences {
        val out = currentData.toMutablePreferences()
        if (defaults.objectForKey(LEGACY_SHOW_PUBLIC) != null && SettingsKeys.SHOW_PUBLIC_SENSORS !in currentData) {
            out[SettingsKeys.SHOW_PUBLIC_SENSORS] = defaults.boolForKey(LEGACY_SHOW_PUBLIC)
        }
        val units = defaults.stringForKey(LEGACY_UNIT_SYSTEM)
        if (units != null && SettingsKeys.UNIT_SYSTEM !in currentData) {
            out[SettingsKeys.UNIT_SYSTEM] = units
        }
        return out.toPreferences()
    }

    override suspend fun cleanUp() {
        defaults.removeObjectForKey(LEGACY_SHOW_PUBLIC)
        defaults.removeObjectForKey(LEGACY_UNIT_SYSTEM)
    }

    companion object {
        const val LEGACY_SHOW_PUBLIC: String = "discover.showPublicSensors"
        const val LEGACY_UNIT_SYSTEM: String = "settings.unitSystem"
    }
}
