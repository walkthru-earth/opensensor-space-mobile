package space.opensensor.settings

import androidx.datastore.core.okio.WebLocalStorage
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.PreferencesSerializer

/** The `localStorage` key of the settings. Renaming it loses every visitor's choices. */
const val WEB_SETTINGS_KEY: String = "opensensor.settings"

/**
 * The one settings repository of the web app, kept in the browser's `localStorage`. The values survive
 * a closed tab and a restart, until the person clears the site's data. Another open tab of the app sees
 * a change at once, and of two changes at the same moment the later one wins.
 *
 * [createSettingsDataStore] is not for the browser. DataStore keeps a path there in `sessionStorage`,
 * which goes with the tab.
 */
fun webSettingsRepository(key: String = WEB_SETTINGS_KEY): SettingsRepository = SettingsRepository(
    PreferenceDataStoreFactory.create(
        storage = WebLocalStorage(PreferencesSerializer, key),
        corruptionHandler = settingsCorruptionHandler(),
    ),
)
