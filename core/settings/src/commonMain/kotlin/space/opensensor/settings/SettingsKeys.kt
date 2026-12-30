package space.opensensor.settings

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey

/**
 * The storage contract. Android has written these names since before the shared module existed, so
 * renaming one loses every Android user's choice. `SettingsRepositoryTest` holds the golden list.
 */
object SettingsKeys {
    /**
     * The file, relative to the app's files directory on Android (`preferencesDataStore("settings")`
     * wrote `files/datastore/settings.preferences_pb`) and to Application Support on iOS.
     */
    const val RELATIVE_PATH: String = "datastore/settings.preferences_pb"

    /** The [DetailLevel] name. */
    val DETAIL_LEVEL: Preferences.Key<String> = stringPreferencesKey("detail_level")

    val SHOW_PUBLIC_SENSORS: Preferences.Key<Boolean> = booleanPreferencesKey("show_public_sensors")

    /** The `UnitSystem` name. Missing or unknown reads as Automatic. */
    val UNIT_SYSTEM: Preferences.Key<String> = stringPreferencesKey("unit_system")

    /**
     * The BCP 47 tag of the chosen language, missing for Automatic. Only Android 12 reads and writes
     * it, newer Android and iOS keep the choice themselves (docs/screens.md, Languages).
     */
    val LANGUAGE: Preferences.Key<String> = stringPreferencesKey("language")

    /** The [ThemeChoice] name. Missing or unknown follows the phone. */
    val THEME: Preferences.Key<String> = stringPreferencesKey("theme")

    /** `RetentionPolicy.derivedQuotaBytes`. Missing or negative reads as the default. */
    val DERIVED_QUOTA_BYTES: Preferences.Key<Long> = longPreferencesKey("derived_quota_bytes")

    /** `RetentionPolicy.mapCacheBytes`. Missing or negative reads as the default. */
    val MAP_CACHE_BYTES: Preferences.Key<Long> = longPreferencesKey("map_cache_bytes")

    /**
     * The sensors whose Add sensor sheet opened by itself and was closed, lowercase ids with a comma
     * between them, the newest last. Never sent and never logged.
     */
    val SETUP_DISMISSED: Preferences.Key<String> = stringPreferencesKey("setup_dismissed")

    /** One phone only nickname per sensor, `nickname:<lowercase id>`. Never sent to the sensor. */
    const val NICKNAME_PREFIX: String = "nickname:"

    fun nickname(id: String): Preferences.Key<String> = stringPreferencesKey(NICKNAME_PREFIX + id.lowercase())

    /** Set while bonded Bluetooth refuses the identity of a sensor, `ble_refused:<lowercase id>`. */
    fun bluetoothRefused(id: String): Preferences.Key<Boolean> = booleanPreferencesKey("ble_refused:" + id.lowercase())

    /** The app wide keys. The per sensor ones are not in it. */
    val ALL: List<Preferences.Key<*>> =
        listOf(DETAIL_LEVEL, SHOW_PUBLIC_SENSORS, UNIT_SYSTEM, DERIVED_QUOTA_BYTES, MAP_CACHE_BYTES, LANGUAGE, THEME, SETUP_DISMISSED)
}
