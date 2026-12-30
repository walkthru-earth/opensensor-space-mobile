package space.opensensor.settings

import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.mutablePreferencesOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import okio.Path.Companion.toPath
import space.opensensor.storage.RetentionPolicy
import space.opensensor.units.UnitSystem

/**
 * The app preferences on one Preferences DataStore, shared by Android, iOS and the browser. [prefs] emits the
 * current [AppPrefs], each setter writes only its own keys. Keep one instance per file per process
 * (DataStore's rule): Hilt provides a singleton on Android, `AppRoot` holds one on iOS.
 * A key goes with `-=`, since in the browser `remove` of a missing key throws a cast error.
 */
class SettingsRepository(private val store: DataStore<Preferences>) {
    val prefs: Flow<AppPrefs> = store.data.map { it.toAppPrefs() }.distinctUntilChanged()

    val detailLevel: Flow<DetailLevel> = prefs.map { it.detailLevel }.distinctUntilChanged()
    val showPublicSensors: Flow<Boolean> = prefs.map { it.showPublicSensors }.distinctUntilChanged()
    val unitSystem: Flow<UnitSystem> = prefs.map { it.unitSystem }.distinctUntilChanged()
    val retention: Flow<RetentionPolicy> = prefs.map { it.retention }.distinctUntilChanged()

    /** The stored values once, for callers outside a flow. */
    suspend fun current(): AppPrefs = prefs.first()

    suspend fun setDetailLevel(level: DetailLevel) {
        store.edit { it[SettingsKeys.DETAIL_LEVEL] = level.name }
    }

    suspend fun setShowPublicSensors(on: Boolean) {
        store.edit { it[SettingsKeys.SHOW_PUBLIC_SENSORS] = on }
    }

    suspend fun setUnitSystem(system: UnitSystem) {
        store.edit { it[SettingsKeys.UNIT_SYSTEM] = system.name }
    }

    /** Null is Automatic. */
    suspend fun setLanguage(tag: String?) {
        store.edit { if (tag == null) it -= SettingsKeys.LANGUAGE else it[SettingsKeys.LANGUAGE] = tag }
    }

    suspend fun setTheme(theme: ThemeChoice) {
        store.edit { it[SettingsKeys.THEME] = theme.name }
    }

    suspend fun setRetention(policy: RetentionPolicy) {
        store.edit {
            it[SettingsKeys.DERIVED_QUOTA_BYTES] = policy.derivedQuotaBytes
            it[SettingsKeys.MAP_CACHE_BYTES] = policy.mapCacheBytes
        }
    }

    /** Phone only nicknames by lowercase sensor id. They stay on the phone, see [setNickname]. */
    val nicknames: Flow<Map<String, String>> = store.data.map { p ->
        p.asMap().entries.mapNotNull { (key, value) ->
            val id = key.name.removePrefix(SettingsKeys.NICKNAME_PREFIX)
            if (id != key.name && value is String) id to value else null
        }.toMap()
    }.distinctUntilChanged()

    /**
     * Stores the nickname of sensor [id], or removes it when [nickname] is blank. The caller checks
     * the length. It is never put in a frame, a patch or a log.
     */
    suspend fun setNickname(id: String, nickname: String?) {
        val key = SettingsKeys.nickname(id)
        val value = nickname?.trim().orEmpty()
        store.edit { if (value.isEmpty()) it -= key else it[key] = value }
    }

    /** Whether bonded Bluetooth refused the identity of sensor [id] and accepted none since. */
    suspend fun isBluetoothRefused(id: String): Boolean = store.data.first()[SettingsKeys.bluetoothRefused(id)] ?: false

    suspend fun setBluetoothRefused(id: String, refused: Boolean) {
        val key = SettingsKeys.bluetoothRefused(id)
        store.edit { if (refused) it[key] = true else it -= key }
    }

    /** The lowercase ids for which the Add sensor sheet no longer opens by itself. */
    val dismissedSetups: Flow<Set<String>> = store.data.map { it.dismissedSetups().toSet() }.distinctUntilChanged()

    /** Puts sensor [id] last on the list of [dismissedSetups] as the newest, or takes it off. */
    suspend fun setSetupDismissed(id: String, dismissed: Boolean) {
        val key = id.lowercase()
        store.edit {
            val others = it.dismissedSetups() - key
            val list = if (dismissed) (others + key).takeLast(MAX_DISMISSED_SETUPS) else others
            if (list.isEmpty()) it -= SettingsKeys.SETUP_DISMISSED else it[SettingsKeys.SETUP_DISMISSED] = list.joinToString(",")
        }
    }

    private fun Preferences.dismissedSetups(): List<String> =
        this[SettingsKeys.SETUP_DISMISSED]?.split(",")?.filter { it.isNotEmpty() }.orEmpty()

    /** Drops what is kept for a forgotten sensor. Its closed Add sensor sheet stays closed. */
    suspend fun forgetSensor(id: String) {
        store.edit {
            it -= SettingsKeys.nickname(id)
            it -= SettingsKeys.bluetoothRefused(id)
        }
    }

    companion object {
        /**
         * How many dismissed sensors are kept. A sensor of a neighbour is never added, so nothing takes it
         * off the list, and a phone that moves around would collect ids for ever. Every read and
         * write of the settings handles the whole file. Past the limit the oldest one goes, and its
         * sheet may open once more.
         */
        const val MAX_DISMISSED_SETUPS: Int = 64
    }
}

/** Reads [AppPrefs] with the defaults. Unknown names read as the default. */
fun Preferences.toAppPrefs(): AppPrefs {
    val defaults = AppPrefs()
    val level = this[SettingsKeys.DETAIL_LEVEL]?.let { name -> DetailLevel.entries.firstOrNull { it.name == name } }
        ?: defaults.detailLevel
    return AppPrefs(
        detailLevel = level,
        showPublicSensors = this[SettingsKeys.SHOW_PUBLIC_SENSORS] ?: defaults.showPublicSensors,
        unitSystem = UnitSystem.parse(this[SettingsKeys.UNIT_SYSTEM]),
        language = this[SettingsKeys.LANGUAGE],
        theme = ThemeChoice.parse(this[SettingsKeys.THEME]),
        retention = RetentionPolicy(
            derivedQuotaBytes = this[SettingsKeys.DERIVED_QUOTA_BYTES]?.takeIf { it >= 0 } ?: defaults.retention.derivedQuotaBytes,
            mapCacheBytes = this[SettingsKeys.MAP_CACHE_BYTES]?.takeIf { it >= 0 } ?: defaults.retention.mapCacheBytes,
        ),
    )
}

/**
 * The settings DataStore at [absolutePath], which ends in [SettingsKeys.RELATIVE_PATH]. A damaged
 * file is replaced instead of failing the app. Every value is the default again, except that public
 * sensors stay off until the person turns them on, since the lost choice may have been off. A file of zero
 * bytes is not damaged, removing the last value leaves one, so it reads as the defaults.
 * [migrations] run once before the first read (iOS imports its old UserDefaults values this way).
 * For Android and iOS only, the browser has `openWebSettings`.
 */
fun createSettingsDataStore(
    absolutePath: String,
    migrations: List<DataMigration<Preferences>> = emptyList(),
): DataStore<Preferences> = PreferenceDataStoreFactory.createWithPath(
    corruptionHandler = settingsCorruptionHandler(),
    migrations = migrations,
    produceFile = { absolutePath.toPath() },
)

/** Damaged settings are the defaults with public sensors off, see [createSettingsDataStore]. */
internal fun settingsCorruptionHandler(): ReplaceFileCorruptionHandler<Preferences> =
    ReplaceFileCorruptionHandler { mutablePreferencesOf(SettingsKeys.SHOW_PUBLIC_SENSORS to false) }
