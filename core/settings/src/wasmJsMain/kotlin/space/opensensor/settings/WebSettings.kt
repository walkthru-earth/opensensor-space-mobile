@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.settings

import androidx.datastore.core.DataStore
import androidx.datastore.core.IOException
import androidx.datastore.core.okio.WebLocalStorage
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesSerializer
import androidx.datastore.preferences.core.preferencesOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The `localStorage` key of the settings. Renaming it loses every visitor's choices. */
const val WEB_SETTINGS_KEY: String = "opensensor.settings"

/** The settings of the web app. */
class WebSettings internal constructor(
    val repository: SettingsRepository,
    /**
     * False when the browser refuses `localStorage`. The settings then last until the page closes, and the
     * app should say so. True does not promise that a save works, a full storage fails each one.
     */
    val kept: Boolean,
)

/**
 * Opens the one settings repository of the web app, kept in the browser's `localStorage`. The values
 * survive a closed tab and a restart, until the person or the browser clears the site's data. A save that
 * fails throws an [IOException], as on the phones.
 *
 * Another open tab of the app reads a change once the browser reports the write to it. DataStore takes no
 * lock on `localStorage`, so two tabs that save at the same moment can lose one of the two changes.
 *
 * Where the browser refuses `localStorage`, the settings start in memory with public sensors off, because an
 * earlier choice cannot be read and may have been off.
 *
 * [createSettingsDataStore] is not for the browser. DataStore keeps a path there in `sessionStorage`,
 * which goes with the tab.
 */
fun openWebSettings(key: String = WEB_SETTINGS_KEY): WebSettings {
    val kept = canReadLocalStorage(key)
    return WebSettings(SettingsRepository(if (kept) LocalStorageSettings(key) else MemorySettings()), kept)
}

/** Reads and writes nothing else, so a full storage still opens with its saved values. */
private fun canReadLocalStorage(key: String): Boolean =
    js("(() => { try { window.localStorage.getItem(key); return true } catch (e) { return false } })()")

/**
 * The settings in `localStorage`. The browser's own errors arrive as [JsException], which is no
 * [Exception], so shared code would not catch them. They leave here as [IOException].
 */
private class LocalStorageSettings(key: String) : DataStore<Preferences> {
    private val store = PreferenceDataStoreFactory.create(
        storage = WebLocalStorage(PreferencesSerializer, key),
        corruptionHandler = settingsCorruptionHandler(),
    )

    override val data: Flow<Preferences> = store.data.catch { throw if (it is JsException) it.asIoException() else it }

    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences = try {
        store.updateData(transform)
    } catch (e: JsException) {
        throw e.asIoException()
    }

    private fun JsException.asIoException() = IOException("localStorage failed. $message")
}

/** The settings of a browser without `localStorage`. */
private class MemorySettings : DataStore<Preferences> {
    private val writes = Mutex()

    override val data = MutableStateFlow(preferencesOf(SettingsKeys.SHOW_PUBLIC_SENSORS to false))

    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
        writes.withLock { transform(data.value).toPreferences().also { data.value = it } }
}
