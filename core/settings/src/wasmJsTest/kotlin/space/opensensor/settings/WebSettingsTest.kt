@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.settings

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import space.opensensor.storage.RetentionPolicy
import space.opensensor.units.UnitSystem
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

private fun localItem(key: String): String? = js("window.localStorage.getItem(key)")

private fun setLocalItem(key: String, value: String): Unit = js("{ window.localStorage.setItem(key, value); }")

private fun sessionItem(key: String): String? = js("window.sessionStorage.getItem(key)")

private fun clearStorage(): Unit = js("{ window.localStorage.clear(); window.sessionStorage.clear(); }")

/** [webSettingsRepository] on the real `localStorage`. A second repository stands for the next visit. */
class WebSettingsTest {
    @AfterTest
    fun clear() = clearStorage()

    @Test
    fun everySettingIsThereOnTheNextVisit() = runTest {
        val key = "every"
        val repo = webSettingsRepository(key)
        assertEquals(AppPrefs(), repo.current())
        repo.setDetailLevel(DetailLevel.DEVELOPER)
        repo.setShowPublicSensors(false)
        repo.setUnitSystem(UnitSystem.IMPERIAL)
        repo.setRetention(RetentionPolicy(derivedQuotaBytes = 5_000_000_000, mapCacheBytes = 0))
        repo.setNickname("AA:BB", "Balcony / شرفة")

        val next = webSettingsRepository(key)
        assertEquals(
            AppPrefs(DetailLevel.DEVELOPER, showPublicSensors = false, unitSystem = UnitSystem.IMPERIAL, retention = RetentionPolicy(5_000_000_000, 0)),
            next.current(),
        )
        assertEquals(mapOf("aa:bb" to "Balcony / شرفة"), next.nicknames.first())
    }

    @Test
    fun valuesAreInLocalStorageAndNotInTheSessionThatEndsWithTheTab() = runTest {
        webSettingsRepository("where").setUnitSystem(UnitSystem.METRIC)
        assertNotNull(localItem("where"))
        assertNull(sessionItem("where"))
    }

    @Test
    fun damagedSettingsReadAsDefaultsWithPublicSensorsOff() = runTest {
        for ((i, damaged) in listOf("not base64 !", "bm90IGpzb24=").withIndex()) {
            setLocalItem("damaged$i", damaged)
            assertEquals(AppPrefs(showPublicSensors = false), webSettingsRepository("damaged$i").current(), damaged)
        }
    }
}
