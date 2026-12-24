package space.opensensor.ui.settings

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.map
import space.opensensor.data.storage.AppStorageControls
import space.opensensor.settings.SettingsController
import space.opensensor.settings.SettingsRepository
import space.opensensor.storage.DatabaseGate
import space.opensensor.storage.DatabaseState
import javax.inject.Inject

/** Holds the shared [SettingsController] (`:feature:settings`) for the Settings tab, so it survives rotation. */
@HiltViewModel
class SettingsViewModel @Inject constructor(repository: SettingsRepository, storage: AppStorageControls, database: DatabaseGate) : ViewModel() {
    val controller = SettingsController(viewModelScope, repository, storage, database.state.map { it == DatabaseState.Open }, log = { Log.w(TAG, it) })

    private companion object {
        const val TAG = "SettingsViewModel"
    }
}
