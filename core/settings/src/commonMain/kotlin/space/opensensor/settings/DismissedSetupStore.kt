package space.opensensor.settings

import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import okio.Path.Companion.toPath

/**
 * The sensors whose Add sensor sheet opened by itself and was closed, in a file of their own. A sensor
 * on it can belong to a neighbour, so the file is left out of the backup on both phones and of the move to
 * a new Android phone, which carry the settings. Never sent and never logged. Keep one instance per process, as DataStore requires.
 */
class DismissedSetupStore(private val store: DataStore<Preferences>) {
    /** The lowercase ids. A list that cannot be read is empty, so at worst a sheet opens once more. */
    val ids: Flow<Set<String>> = store.data
        .catch { if (it is Exception) emit(emptyPreferences()) else throw it }
        .map { it.list().toSet() }
        .distinctUntilChanged()

    /** Puts sensor [id] last on the list as the newest, or takes it off. */
    suspend fun set(id: String, dismissed: Boolean) {
        val key = id.lowercase()
        store.edit {
            val others = it.list() - key
            val list = if (dismissed) (others + key).takeLast(MAX) else others
            if (list.isEmpty()) it -= IDS else it[IDS] = list.joinToString(",")
        }
    }

    private fun Preferences.list(): List<String> = this[IDS]?.split(",")?.filter { it.isNotEmpty() }.orEmpty()

    companion object {
        /**
         * The file, relative to the app's files directory on Android and to Application Support on iOS. It has
         * its own folder because iOS marks the folder. `data_extraction_rules.xml` on Android must not
         * include it, which `BackupRulesTest` checks.
         */
        const val RELATIVE_PATH: String = "not-backed-up/dismissed_setups.preferences_pb"

        /**
         * How many sensors are kept. A sensor of a neighbour is never added, so nothing takes it off the
         * list, and a phone that moves around would collect ids for ever. Past the limit the oldest one
         * goes, and its sheet may open once more.
         */
        const val MAX: Int = 64

        /** The ids with a comma between them, the newest last. */
        private val IDS = stringPreferencesKey("setup_dismissed")
    }
}

/**
 * The store at the path [file] gives, which ends in [DismissedSetupStore.RELATIVE_PATH]. DataStore asks for
 * it at the first read or save, and an error there counts as a failed read or save. A damaged file
 * is replaced by an empty list.
 */
fun createDismissedSetupStore(file: () -> String): DismissedSetupStore = DismissedSetupStore(
    PreferenceDataStoreFactory.createWithPath(
        corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        produceFile = { file().toPath() },
    ),
)
