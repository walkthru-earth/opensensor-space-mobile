package space.opensensor

import android.app.Application
import android.app.LocaleManager
import android.app.UiModeManager
import android.content.ComponentCallbacks2
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import androidx.annotation.RequiresApi
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import space.opensensor.app.BuildConfig
import space.opensensor.data.background.AutoSyncScheduler
import space.opensensor.data.background.SyncNotifications
import space.opensensor.data.background.SyncTriggers
import space.opensensor.data.coroutines.ApplicationScope
import space.opensensor.data.coroutines.IoDispatcher
import space.opensensor.data.coroutines.suspendRunCatching
import space.opensensor.data.history.HistoryDeriver
import space.opensensor.data.history.HistoryStartup
import space.opensensor.map.MapCache
import space.opensensor.model.LaunchCheck
import space.opensensor.settings.SettingsRepository
import space.opensensor.storage.DatabaseGate
import space.opensensor.storage.MemoryPressure
import space.opensensor.storage.RetentionPolicy
import space.opensensor.strings.Languages
import space.opensensor.thing.ThingKinds
import javax.inject.Inject
import javax.inject.Provider
import android.content.res.Configuration as ResConfiguration

/**
 * WorkManager is configured here (default initializer disabled in the manifest) so [SyncWorker]
 * can be Hilt-injected; the scheduler then keeps the periodic auto-sync registration in step
 * with the `known_device.autoSync` rows for the life of the process, and [SyncTriggers] re-arms
 * the event-driven starts (Wi-Fi arrival, companion presence) that outlive the process.
 */
@HiltAndroidApp
class OpenSensorApplication :
    Application(),
    Configuration.Provider {

    init {
        // Before Hilt injects anything, so a missed AppFamilies.launch fails in a debug build only.
        LaunchCheck.strict = BuildConfig.DEBUG
    }

    // First, so the sensor families are in the catalog before any field below reads it.
    // ThingModuleTest holds this order.
    @Inject
    lateinit var thingKinds: ThingKinds

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var autoSyncScheduler: AutoSyncScheduler

    @Inject
    lateinit var syncTriggers: SyncTriggers

    @Inject
    lateinit var historyStartup: HistoryStartup

    @Inject
    lateinit var historyDeriver: HistoryDeriver

    @Inject
    lateinit var settings: SettingsRepository

    @Inject
    lateinit var database: DatabaseGate

    // The process scope logs a failure of the startup work below instead of ending the process.
    @Inject @ApplicationScope
    lateinit var appScope: CoroutineScope

    @Inject @IoDispatcher
    lateinit var io: CoroutineDispatcher

    @Inject
    lateinit var syncNotifications: Provider<SyncNotifications>

    /** Resources in the chosen language on Android 12, built on first use. */
    private var localized: Resources? = null

    /** `@ApplicationContext` strings (notifications, messages) follow the language chosen on Android 12. */
    override fun getResources(): Resources {
        val phone = super.getResources()
        if (AppLanguage.chosen == null) return phone
        return localized ?: AppLanguage.wrap(baseContext).resources.also { localized = it }
    }

    /** Applies the choice on Android 12. The caller recreates its activity. */
    fun applyLanguage(tag: String?) {
        AppLanguage.chosen = tag
        localized = null
        AppLanguage.alignDefault(baseContext)
        syncNotifications.get().refreshChannels()
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(workerFactory).build()

    override fun onCreate() {
        super.onCreate()
        // The shared History start (#100, #125), first so nothing below delays it. The janitor sweeps
        // temps and stale partials and adopts orphan finals (#60), the feed block quota applies, then
        // old indexes backfill and History derives, and again whenever a record waits for its index.
        // Screen navigation only observes Room; syncs derive after newly archived files arrive.
        historyStartup.start(appScope + io, deriveThings = { historyDeriver.deriveStale(it) }) { historyDeriver.deriveStale() }
        // Android 12 keeps the chosen language in the settings store. One small blocking read, so the
        // first screen, service and notification already use it.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            val stored = runBlocking { suspendRunCatching { settings.current().language }.getOrNull() }
            AppLanguage.chosen = Languages.of(stored)?.tag
        } else {
            appScope.launch { handStoredLanguageToSystem() }
        }
        // Shared Compose screens read the first default locale. Make it the app's language.
        AppLanguage.alignDefault(baseContext)
        // The basemap tile cache stays in cacheDir under its cap, set before any map runs (#61).
        // The default cap is set at once, then the stored cap replaces it without blocking the main
        // thread. A map that already started keeps the default until the next start.
        MapCache.configure(cacheDir.absolutePath, RetentionPolicy.DEFAULT_MAP_CACHE_BYTES)
        appScope.launch {
            val stored = suspendRunCatching { settings.current().retention.mapCacheBytes }.getOrNull()
            if (stored != null && stored != RetentionPolicy.DEFAULT_MAP_CACHE_BYTES) {
                withContext(Dispatchers.Main) { MapCache.configure(cacheDir.absolutePath, stored) }
            }
        }
        // The system keeps the theme for this app, so the next start and its splash screen already use it.
        appScope.launch {
            val uiMode = getSystemService(UiModeManager::class.java)
            settings.prefs.map { it.theme }.distinctUntilChanged().collect { uiMode.setApplicationNightMode(it.nightMode) }
        }
        appScope.launch {
            database.awaitOpen()
            autoSyncScheduler.start(appScope)
            syncTriggers.register(appScope)
        }
    }

    override fun onConfigurationChanged(newConfig: ResConfiguration) {
        super.onConfigurationChanged(newConfig)
        localized = null
        AppLanguage.alignDefault(baseContext)
        // Channel names in system settings follow a new phone or per-app language.
        syncNotifications.get().refreshChannels()
    }

    /**
     * A choice stored on Android 12 moves to the per-app language once, after an update or a restore on
     * Android 13. A language already set there wins.
     */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private suspend fun handStoredLanguageToSystem() {
        val stored = suspendRunCatching { settings.current().language }.getOrNull() ?: return
        val manager = getSystemService(LocaleManager::class.java)
        val tag = Languages.of(stored)?.tag
        if (tag != null && manager.applicationLocales.isEmpty) manager.applicationLocales = AppLanguage.perApp(tag, manager.systemLocales)
        suspendRunCatching { settings.setLanguage(null) }
    }

    /** Rebuildable memory caches (the discover feed) shrink when the UI hides and clear before a kill (#61). */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        memoryPressureLevel(level)?.let(MemoryPressure::signal)
    }

    internal companion object {
        /**
         * Hidden or cached levels, and the running levels a foreground app gets while the device runs
         * low (API 33 and older), mapped to the shared signal. Other levels ask for nothing.
         */
        @Suppress("DEPRECATION")
        fun memoryPressureLevel(level: Int): MemoryPressure.Level? = when {
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> MemoryPressure.Level.Critical
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> MemoryPressure.Level.Critical
            level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> MemoryPressure.Level.Moderate
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> MemoryPressure.Level.Moderate
            else -> null
        }
    }
}
