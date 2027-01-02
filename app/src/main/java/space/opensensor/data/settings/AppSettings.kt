package space.opensensor.data.settings

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import space.opensensor.settings.RefusedConfirmed
import space.opensensor.settings.SettingsRepository
import space.opensensor.settings.ThemeChoice
import space.opensensor.units.UnitSystem
import javax.inject.Inject
import javax.inject.Singleton

/** The shared detail level (`:core:settings`), under its old Android name so screens keep their imports. */
typealias DetailLevel = space.opensensor.settings.DetailLevel

/**
 * Android's view of the shared app preferences ([SettingsRepository], `:core:settings`). The store,
 * file, keys and defaults live there, once for Android and iOS.
 * This keeps the flows Android screens already collect.
 */
@Singleton
class AppSettings @Inject constructor(private val repository: SettingsRepository) {

    val detailLevel: Flow<DetailLevel> = repository.detailLevel

    /** "Show public sensors". Off, Discover makes no network request at all (AGENTS.md network boundary). */
    val showPublicSensors: Flow<Boolean> = repository.showPublicSensors

    suspend fun setShowPublicSensors(on: Boolean) = repository.setShowPublicSensors(on)

    /** Display units, Automatic by default. Display only, the archive and exports stay SI. */
    val unitSystem: Flow<UnitSystem> = repository.unitSystem

    suspend fun setUnitSystem(system: UnitSystem) = repository.setUnitSystem(system)

    /** The stored language tag, null for Automatic. Android 12 only. */
    val language: Flow<String?> = repository.prefs.map { it.language }.distinctUntilChanged()

    val theme: Flow<ThemeChoice> = repository.prefs.map { it.theme }.distinctUntilChanged()

    /** Detailed or Developer. */
    val detailed: Flow<Boolean> = detailLevel.map { it.detailed }

    /** Developer only. The Debug destination, raw views. */
    val advancedMode: Flow<Boolean> = detailLevel.map { it.developer }

    /** What the person calls each sensor, see [SettingsRepository.nicknames]. */
    val nicknames: Flow<Map<String, String>> = repository.nicknames

    fun nickname(address: String): Flow<String?> = repository.nickname(address)

    suspend fun setNickname(address: String, nickname: String?) = repository.setNickname(address, nickname)

    /** How many refused files the person confirmed for a sensor, see `RefusedConfirmations` of `:feature:device`. */
    fun refusedConfirmed(address: String): Flow<RefusedConfirmed> = repository.refusedConfirmed(address)

    suspend fun setRefusedConfirmed(address: String, confirmed: RefusedConfirmed) = repository.setRefusedConfirmed(address, confirmed)

    suspend fun setDetailLevel(level: DetailLevel) = repository.setDetailLevel(level)
}
