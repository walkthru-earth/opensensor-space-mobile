package space.opensensor.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import space.opensensor.storage.RetentionPolicy
import space.opensensor.units.UnitSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** An in-memory DataStore, so the repository logic runs the same on the JVM and the iOS simulator. */
private class MemoryStore(initial: Preferences = emptyPreferences()) : DataStore<Preferences> {
    val state = MutableStateFlow(initial)
    override val data: Flow<Preferences> = state
    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
        val next = transform(state.value)
        state.value = next
        return next
    }
}

class SettingsRepositoryTest {
    @Test
    fun keysAreAndroidsNames() {
        // Golden list. Renaming any of these drops every Android user's saved choice.
        assertEquals(
            listOf(
                "detail_level",
                "show_public_sensors",
                "unit_system",
                "derived_quota_bytes",
                "map_cache_bytes",
                "language",
                "theme",
                "setup_dismissed",
            ),
            SettingsKeys.ALL.map { it.name },
        )
        assertEquals("datastore/settings.preferences_pb", SettingsKeys.RELATIVE_PATH)
    }

    @Test
    fun theChosenLanguageIsKeptAndAutomaticRemovesIt() = runTest {
        val store = MemoryStore()
        val repository = SettingsRepository(store)
        assertNull(repository.current().language, "Automatic")
        repository.setLanguage("ar")
        assertEquals("ar", SettingsRepository(store).current().language)
        repository.setLanguage(null)
        assertNull(repository.current().language)
        assertFalse(SettingsKeys.LANGUAGE in store.data.first())
    }

    @Test
    fun theThemeIsKeptAndAnUnknownNameFollowsTheSystem() = runTest {
        val store = MemoryStore()
        assertEquals(ThemeChoice.SYSTEM, SettingsRepository(store).current().theme)
        SettingsRepository(store).setTheme(ThemeChoice.DARK)
        assertEquals(ThemeChoice.DARK, SettingsRepository(store).current().theme)
        store.edit { it[SettingsKeys.THEME] = "SEPIA" }
        assertEquals(ThemeChoice.SYSTEM, SettingsRepository(store).current().theme)
    }

    @Test
    fun eachThemeAgainstALightAndADarkSystem() {
        assertEquals(listOf(false, true), listOf(false, true).map { ThemeChoice.SYSTEM.isDark(it) })
        assertEquals(listOf(false, false), listOf(false, true).map { ThemeChoice.LIGHT.isDark(it) })
        assertEquals(listOf(true, true), listOf(false, true).map { ThemeChoice.DARK.isDark(it) })
    }

    @Test
    fun emptyStoreReadsTheDefaults() = runTest {
        val prefs = SettingsRepository(MemoryStore()).current()
        assertEquals(AppPrefs(DetailLevel.SIMPLE, showPublicSensors = true, unitSystem = UnitSystem.AUTO), prefs)
    }

    @Test
    fun everySetterRoundTrips() = runTest {
        val store = MemoryStore()
        val repo = SettingsRepository(store)
        repo.setDetailLevel(DetailLevel.DEVELOPER)
        repo.setShowPublicSensors(false)
        repo.setUnitSystem(UnitSystem.IMPERIAL)
        assertEquals(AppPrefs(DetailLevel.DEVELOPER, showPublicSensors = false, unitSystem = UnitSystem.IMPERIAL), repo.current())
        assertEquals("DEVELOPER", store.state.value[SettingsKeys.DETAIL_LEVEL])
        assertEquals("IMPERIAL", store.state.value[SettingsKeys.UNIT_SYSTEM])
    }

    @Test
    fun unknownNamesFallBackToDefaults() = runTest {
        val prefs = mutablePreferencesOf(
            SettingsKeys.DETAIL_LEVEL to "EXPERT",
            SettingsKeys.UNIT_SYSTEM to "furlongs",
        )
        assertEquals(AppPrefs(), SettingsRepository(MemoryStore(prefs)).current())
    }

    @Test
    fun retentionPersistsAcrossInstances() = runTest {
        val store = MemoryStore()
        SettingsRepository(store).setRetention(RetentionPolicy(derivedQuotaBytes = 8L * 1024 * 1024, mapCacheBytes = 0))
        // A new repository over the same bytes is the next process start.
        val restarted = SettingsRepository(MemoryStore(store.state.value))
        assertEquals(RetentionPolicy(8L * 1024 * 1024, 0), restarted.current().retention)
        assertEquals(8L * 1024 * 1024, store.state.value[SettingsKeys.DERIVED_QUOTA_BYTES])
    }

    @Test
    fun missingOrNegativeQuotasReadAsTheDefault() = runTest {
        assertEquals(RetentionPolicy(), SettingsRepository(MemoryStore()).current().retention)
        val bad = mutablePreferencesOf(SettingsKeys.DERIVED_QUOTA_BYTES to -1L, SettingsKeys.MAP_CACHE_BYTES to 5L)
        assertEquals(RetentionPolicy(RetentionPolicy.DEFAULT_DERIVED_QUOTA_BYTES, 5L), SettingsRepository(MemoryStore(bad)).current().retention)
    }

    @Test
    fun aFeedChoiceAnOlderBuildStoredIsIgnored() = runTest {
        // Older builds stored the Discover feed, the made up sample included. There is one real feed now.
        for (name in listOf("SAMPLE", "OPENAQ", "openaq-v9", "")) {
            val prefs = mutablePreferencesOf(stringPreferencesKey("discover_source") to name)
            assertEquals(AppPrefs(), SettingsRepository(MemoryStore(prefs)).current(), "stored $name")
        }
        assertTrue(AppPrefs().showPublicSensors, "public sensors stays on by default")
    }

    @Test
    fun nicknamesStayPerSensorAndGoWhenTheSensorIsForgotten() = runTest {
        val store = MemoryStore()
        val repo = SettingsRepository(store)
        repo.setNickname("AA:BB:CC:DD:EE:FF", "  Balcony  ")
        repo.setNickname("11:22:33:44:55:66", "Roof")
        assertEquals(mapOf("aa:bb:cc:dd:ee:ff" to "Balcony", "11:22:33:44:55:66" to "Roof"), repo.nicknames.first())
        assertEquals(AppPrefs(), repo.current())

        repo.forgetSensor("AA:BB:CC:DD:EE:FF")
        assertEquals(mapOf("11:22:33:44:55:66" to "Roof"), repo.nicknames.first())
        repo.forgetSensor("11:22:33:44:55:66")
        assertEquals(emptyMap(), repo.nicknames.first())
        assertTrue(store.state.value.asMap().isEmpty(), "a forgotten sensor leaves no key")

        repo.setNickname("x", "Kitchen")
        repo.setNickname("x", " ")
        assertEquals(emptyMap(), repo.nicknames.first())
    }

    @Test
    fun aSensorRefusedOverBluetoothIsRememberedUntilItIsAcceptedOrForgotten() = runTest {
        val store = MemoryStore()
        val repo = SettingsRepository(store)
        assertFalse(repo.isBluetoothRefused("AA:BB"))
        repo.setBluetoothRefused("AA:BB", true)
        assertTrue(repo.isBluetoothRefused("aa:bb"))
        assertFalse(repo.isBluetoothRefused("CC:DD"))
        assertEquals(emptyMap(), repo.nicknames.first())
        repo.setBluetoothRefused("AA:BB", false)
        assertTrue(store.state.value.asMap().isEmpty(), "an accepted sensor leaves no key")

        repo.setBluetoothRefused("AA:BB", true)
        repo.forgetSensor("AA:BB")
        assertTrue(store.state.value.asMap().isEmpty(), "a forgotten sensor leaves no key")
    }

    @Test
    fun aDismissedSetupIsKeptAcrossARestartUntilTheSensorIsAdded() = runTest {
        val store = MemoryStore()
        val repo = SettingsRepository(store)
        assertEquals(emptySet(), repo.dismissedSetups.first())
        repo.setSetupDismissed("AA:BB", true)
        repo.setSetupDismissed("CC:DD", true)
        repo.setSetupDismissed("aa:bb", true)
        val restarted = SettingsRepository(MemoryStore(store.state.value))
        assertEquals(setOf("aa:bb", "cc:dd"), restarted.dismissedSetups.first(), "one entry per sensor, any case")
        assertEquals(AppPrefs(), restarted.current())

        repo.forgetSensor("AA:BB")
        assertEquals(setOf("aa:bb", "cc:dd"), repo.dismissedSetups.first(), "forgetting a sensor does not ask for it again")

        repo.setSetupDismissed("AA:BB", false)
        assertEquals(setOf("cc:dd"), repo.dismissedSetups.first())
        repo.setSetupDismissed("CC:DD", false)
        assertTrue(store.state.value.asMap().isEmpty(), "an empty list leaves no key")
    }

    @Test
    fun theDismissedListKeepsOnlyTheNewest() = runTest {
        val repo = SettingsRepository(MemoryStore())
        val max = SettingsRepository.MAX_DISMISSED_SETUPS
        repeat(max) { repo.setSetupDismissed("s$it", true) }
        // Closed again, so it is the newest now and the next oldest one goes instead.
        repo.setSetupDismissed("s0", true)
        repo.setSetupDismissed("new", true)
        val kept = repo.dismissedSetups.first()
        assertEquals(max, kept.size)
        assertTrue("new" in kept && "s0" in kept)
        assertFalse("s1" in kept)
    }
}
