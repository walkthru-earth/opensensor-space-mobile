package space.opensensor.settings

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import space.opensensor.settings.AppPrefs
import space.opensensor.settings.DetailLevel
import space.opensensor.settings.SettingsRepository
import space.opensensor.settings.ThemeChoice
import space.opensensor.units.UnitSystem

/**
 * State and actions behind [SettingsScreen], free of Android and Hilt (the DiscoverController
 * pattern). Android wraps it in a Hilt ViewModel with `viewModelScope`, iOS builds it in `AppRoot`.
 *
 * [prefs] is null until the store has been read once. Hosts treat null as "not known yet", so the
 * Discover network switch never reads as on before the saved choice arrives.
 */
class SettingsController(
    private val scope: CoroutineScope,
    private val repository: SettingsRepository,
    /** Null hides the Storage card. */
    private val storage: StorageControls? = null,
    /** Whether the saved sensors can be read. The old and removed files need them, nothing else here does. */
    savedSensors: Flow<Boolean> = flowOf(true),
    /** The host logger. Gets the operation and the exception class name, never a path or an id. */
    private val log: (String) -> Unit = {},
) {
    val prefs: StateFlow<AppPrefs?> = repository.prefs.stateIn(scope, SharingStarted.Eagerly, null)

    private val _storageUsage = MutableStateFlow<StorageUsage?>(null)

    /** Null until measured once, or when the host has no [StorageControls]. */
    val storageUsage: StateFlow<StorageUsage?> = _storageUsage.asStateFlow()

    /** Whether a clear is running, so the card disables its buttons. */
    private val _clearing = MutableStateFlow(false)
    val clearing: StateFlow<Boolean> = _clearing.asStateFlow()

    private val _notCleared = MutableStateFlow<StorageClear?>(null)

    /** The clear that failed last. Its row says so beside the size that is really there. */
    val notCleared: StateFlow<StorageClear?> = _notCleared.asStateFlow()

    val hasStorage: Boolean get() = storage != null

    /** Whether the card offers the old and removed files. */
    val savedSensorsOpen: StateFlow<Boolean> = savedSensors.stateIn(scope, SharingStarted.Eagerly, false)

    private val _removedFiles = MutableStateFlow(0)

    /** Files removed from this phone that sync skips, measured with [storageUsage]. */
    val removedFiles: StateFlow<Int> = _removedFiles.asStateFlow()

    fun refreshStorage() {
        val controls = storage ?: return
        scope.launch { measure(controls) }
    }

    fun clearHistoryCache() = clear(StorageClear.HISTORY_CACHE) { it.clearHistoryCache() }

    fun clearMapCache() = clear(StorageClear.MAP_CACHE) { it.clearMapCache() }

    /** Lets the next sync download the removed files again, after the user confirmed. */
    fun downloadRemovedAgain() = clear(StorageClear.REMOVED_FILES) { it.downloadRemovedAgain() }

    private fun clear(what: StorageClear, action: suspend (StorageControls) -> Unit) {
        val controls = storage ?: return
        if (_clearing.value) return
        _clearing.value = true
        scope.launch {
            try {
                action(controls)
                _notCleared.value = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("settings: clear failed: ${e::class.simpleName}")
                _notCleared.value = what
            } finally {
                _clearing.value = false
                measure(controls)
            }
        }
    }

    private val _archiveDays = MutableStateFlow<OldFilesRange?>(null)

    /** The UTC days the phone archive spans, measured with [storageUsage]. Null offers every date. */
    val archiveDays: StateFlow<OldFilesRange?> = _archiveDays.asStateFlow()

    private val _oldFilesDates = MutableStateFlow<OldFilesChoice?>(null)

    /** The dates the old format cleanup looks at. Null until the person chose some, and then nothing is counted. */
    val oldFilesDates: StateFlow<OldFilesChoice?> = _oldFilesDates.asStateFlow()

    private val _oldFiles = MutableStateFlow<OldFilesState>(OldFilesState.Idle)

    /** The old format cleanup, a dry run first, then a confirmed removal. */
    val oldFiles: StateFlow<OldFilesState> = _oldFiles.asStateFlow()

    /** A new choice drops the last count, so a removal always matches what the user saw. */
    fun setOldFilesDates(dates: OldFilesChoice) {
        if (_oldFiles.value.busy) return
        _oldFilesDates.value = dates
        _oldFiles.value = OldFilesState.Idle
    }

    /** The dry run. Counts the old format files of [oldFilesDates] and changes nothing. Without a choice it does nothing. */
    fun findOldFiles() {
        val controls = storage ?: return
        if (_oldFiles.value.busy || _clearing.value) return
        val dates = _oldFilesDates.value ?: return
        _oldFiles.value = OldFilesState.Finding
        scope.launch {
            _oldFiles.value = try {
                OldFilesState.Found(controls.findOldFiles(dates))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("settings: find old files failed: ${e::class.simpleName}")
                OldFilesState.Failed
            }
        }
    }

    /** Removes the files of the last dry run, after the user confirmed. A sync may run meanwhile. */
    fun removeOldFiles() {
        val controls = storage ?: return
        val found = _oldFiles.value as? OldFilesState.Found ?: return
        if (found.plan.files == 0 || _clearing.value) return
        _oldFiles.value = OldFilesState.Removing(found.plan)
        _clearing.value = true
        scope.launch {
            try {
                _oldFiles.value = OldFilesState.Removed(controls.removeOldFiles(found.plan))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("settings: remove old files failed: ${e::class.simpleName}")
                _oldFiles.value = OldFilesState.RemoveFailed
            } finally {
                _clearing.value = false
                measure(controls)
            }
        }
    }

    private suspend fun measure(controls: StorageControls) {
        try {
            _storageUsage.value = controls.usage()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Keep the last measurement.
            log("settings: storage usage failed: ${e::class.simpleName}")
        }
        if (!savedSensorsOpen.value) return
        try {
            _removedFiles.value = controls.removedFiles()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("settings: removed files count failed: ${e::class.simpleName}")
        }
        try {
            _archiveDays.value = controls.archiveDays()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("settings: archive days failed: ${e::class.simpleName}")
        }
    }

    private val _notSaved = MutableStateFlow<SettingChoice?>(null)

    /** The choice whose last save failed. Its control shows the stored value again. */
    val notSaved: StateFlow<SettingChoice?> = _notSaved.asStateFlow()

    /** A failed save changes nothing in the store, so [prefs] keeps the value the control had. */
    private fun save(choice: SettingChoice, write: suspend () -> Unit) {
        scope.launch {
            _notSaved.value = try {
                write()
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("settings: save failed: ${e::class.simpleName}")
                choice
            }
        }
    }

    fun setDetailLevel(level: DetailLevel) {
        save(SettingChoice.DETAIL_LEVEL) { repository.setDetailLevel(level) }
    }

    fun setShowPublicSensors(on: Boolean) {
        save(SettingChoice.PUBLIC_SENSORS) { repository.setShowPublicSensors(on) }
    }

    fun setUnitSystem(system: UnitSystem) {
        save(SettingChoice.UNITS) { repository.setUnitSystem(system) }
    }

    fun setTheme(theme: ThemeChoice) {
        save(SettingChoice.THEME) { repository.setTheme(theme) }
    }

    /** The language of Android 12, where the app keeps it. Null is Automatic. */
    fun setLanguage(tag: String?) {
        save(SettingChoice.LANGUAGE) { repository.setLanguage(tag) }
    }
}

/** What the Storage card clears. */
enum class StorageClear { HISTORY_CACHE, MAP_CACHE, REMOVED_FILES }

/** The choices [SettingsController] saves. */
enum class SettingChoice { DETAIL_LEVEL, UNITS, PUBLIC_SENSORS, LANGUAGE, THEME }

/** The steps of the old format cleanup in the Storage card. */
sealed interface OldFilesState {
    /** Nothing counted yet. */
    data object Idle : OldFilesState

    data object Finding : OldFilesState

    data class Found(val plan: OldFilesPlan) : OldFilesState

    data class Removing(val plan: OldFilesPlan) : OldFilesState

    data class Removed(val result: OldFilesResult) : OldFilesState

    /** The count threw. Nothing changed. */
    data object Failed : OldFilesState

    /** The removal threw. Files that were not reached stay. */
    data object RemoveFailed : OldFilesState

    val busy: Boolean get() = this is Finding || this is Removing
}
