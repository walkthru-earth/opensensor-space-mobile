package space.opensensor.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import space.opensensor.data.local.database.KnownDeviceDao
import space.opensensor.data.settings.AppSettings
import space.opensensor.storage.DatabaseGate
import javax.inject.Inject

/**
 * The stored detail level for the navigation host, so the shell opens Debug only at the Developer
 * level it reads itself, not on a screen's word. Null until the store is read, which counts as no.
 */
@HiltViewModel
class ShellLevelViewModel @Inject constructor(
    settings: AppSettings,
    /** The shell shows one message while the database cannot open. */
    val database: DatabaseGate,
    private val known: KnownDeviceDao,
) : ViewModel() {
    val developer: StateFlow<Boolean?> = settings.advancedMode
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Whether this phone has a sensor, which decides where the app opens. */
    suspend fun hasSensor(): Boolean = database.read { known.observeAll().first().isNotEmpty() }
}
