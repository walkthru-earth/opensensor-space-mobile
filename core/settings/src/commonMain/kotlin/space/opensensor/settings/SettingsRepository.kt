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

    /** The nickname of sensor [id], null while it has none. */
    fun nickname(id: String): Flow<String?> = nicknames.map { it.nicknameOf(id) }.distinctUntilChanged()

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

    /** The number of files a store does not take that the person confirmed for sensor [id], and for which target. */
    fun refusedConfirmed(id: String): Flow<RefusedConfirmed> = store.data.map {
        RefusedConfirmed(it[SettingsKeys.refusedConfirmed(id)] ?: 0, it[SettingsKeys.refusedConfirmedGen(id)])
    }.distinctUntilChanged()

    suspend fun setRefusedConfirmed(id: String, confirmed: RefusedConfirmed) {
        val count = SettingsKeys.refusedConfirmed(id)
        val gen = SettingsKeys.refusedConfirmedGen(id)
        store.edit {
            it -= count
            it -= gen
            if (confirmed.count > 0) {
                it[count] = confirmed.count
                confirmed.gen?.let { value -> it[gen] = value }
            }
        }
    }

    /** Drops what is kept for a forgotten sensor. */
    suspend fun forgetSensor(id: String) {
        store.edit {
            it -= SettingsKeys.nickname(id)
            it -= SettingsKeys.bluetoothRefused(id)
            it -= SettingsKeys.refusedConfirmed(id)
            it -= SettingsKeys.refusedConfirmedGen(id)
        }
    }
}

/** The nickname of sensor [id] in [SettingsRepository.nicknames], whatever the case of the id. */
fun Map<String, String>.nicknameOf(id: String): String? = this[id.lowercase()]

/** The longest nickname, in characters. */
const val NICKNAME_MAX: Int = 32

/** How many refused files the person confirmed at the target with the commit count [gen], page 8 `gen`. */
data class RefusedConfirmed(val count: Long = 0, val gen: Long? = null) {
    /** The number that holds for the target with [now], 0 for another one. */
    fun at(now: Long?): Long = if (gen == now) count else 0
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
