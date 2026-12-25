@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.settings

import androidx.datastore.core.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import space.opensensor.storage.RetentionPolicy
import space.opensensor.units.UnitSystem
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

private fun localItem(key: String): String? = js("window.localStorage.getItem(key)")

private fun setLocalItem(key: String, value: String): Unit = js("{ window.localStorage.setItem(key, value); }")

private fun sessionItem(key: String): String? = js("window.sessionStorage.getItem(key)")

private fun clearStorage(): Unit = js("{ window.localStorage.clear(); window.sessionStorage.clear(); }")

/** [openWebSettings] on the real `localStorage`. A second repository stands for the next visit. */
class WebSettingsTest {
    private fun repository(key: String) = openWebSettings(key).also { assertTrue(it.kept) }.repository

    @AfterTest
    fun clear() = clearStorage()

    @Test
    fun everySettingIsThereOnTheNextVisit() = runTest {
        val key = "every"
        val repo = repository(key)
        assertEquals(AppPrefs(), repo.current())
        repo.setDetailLevel(DetailLevel.DEVELOPER)
        repo.setShowPublicSensors(false)
        repo.setUnitSystem(UnitSystem.IMPERIAL)
        repo.setRetention(RetentionPolicy(derivedQuotaBytes = 5_000_000_000, mapCacheBytes = 0))
        repo.setNickname("AA:BB", "Balcony / شرفة")

        val next = repository(key)
        assertEquals(
            AppPrefs(DetailLevel.DEVELOPER, showPublicSensors = false, unitSystem = UnitSystem.IMPERIAL, retention = RetentionPolicy(5_000_000_000, 0)),
            next.current(),
        )
        assertEquals(mapOf("aa:bb" to "Balcony / شرفة"), next.nicknames.first())
    }

    @Test
    fun valuesAreInLocalStorageAndNotInTheSessionThatEndsWithTheTab() = runTest {
        repository("where").setUnitSystem(UnitSystem.METRIC)
        assertNotNull(localItem("where"))
        assertNull(sessionItem("where"))
    }

    @Test
    fun damagedSettingsReadAsDefaultsWithPublicSensorsOff() = runTest {
        for ((i, damaged) in listOf("not base64 !", "bm90IGpzb24=").withIndex()) {
            setLocalItem("damaged$i", damaged)
            assertEquals(AppPrefs(showPublicSensors = false), repository("damaged$i").current(), damaged)
        }
    }

    /**
     * `SettingsController` catches `Exception` to say that a choice was not saved. The storage is really
     * full here, so the browser throws its own error.
     */
    @Test
    fun aFullStorageFailsTheSaveWithAnExceptionAndKeepsTheSavedSettings() = runTest {
        val repo = repository("full")
        repo.setUnitSystem(UnitSystem.METRIC)
        fillStorage()
        assertFailsWith<IOException> { repo.setNickname("aa", "x".repeat(100)) }
        assertEquals(AppPrefs(unitSystem = UnitSystem.METRIC), repo.current())
        assertEquals(emptyMap(), repo.nicknames.first())
        assertEquals(AppPrefs(unitSystem = UnitSystem.METRIC), repository("full").current())

        emptyFiller()
        repo.setNickname("aa", "Balcony")
        assertEquals(mapOf("aa" to "Balcony"), repository("full").nicknames.first())
    }

    @Test
    fun refusedStorageGivesSettingsForThisVisitWithPublicSensorsOff() = runTest {
        for (refusal in listOf("throws", "null")) {
            refuseStorage(refusal)
            try {
                val settings = openWebSettings("refused")
                assertFalse(settings.kept, refusal)
                assertEquals(AppPrefs(showPublicSensors = false), settings.repository.current(), refusal)
                settings.repository.setUnitSystem(UnitSystem.IMPERIAL)
                settings.repository.setShowPublicSensors(true)
                assertEquals(AppPrefs(unitSystem = UnitSystem.IMPERIAL), settings.repository.current(), refusal)
            } finally {
                giveStorageBack()
            }
        }
        val next = openWebSettings("refused")
        assertTrue(next.kept)
        assertEquals(AppPrefs(), next.repository.current())
    }

    /**
     * A same origin iframe is a browsing context of its own with the same `localStorage`, like another
     * tab. It repeats the writes a second repository made, and the browser tells this page about them.
     */
    @Test
    fun anOpenRepositorySeesTheChangeOfAnotherTab() = runTest {
        val open = repository("tabs")
        assertEquals(AppPrefs(), open.current())
        val seen = Channel<UnitSystem>(Channel.UNLIMITED)
        val watching = backgroundScope.launch(Dispatchers.Default) { open.unitSystem.collect { seen.send(it) } }
        withContext(Dispatchers.Default) {
            withTimeout(10.seconds) { assertEquals(UnitSystem.AUTO, seen.receive()) }
            repository("tabs").setUnitSystem(UnitSystem.IMPERIAL)
            // The browser sends no event to the page that wrote.
            delay(300)
            assertTrue(seen.tryReceive().isFailure)
            repeatWritesInAnotherContext()
            withTimeout(10.seconds) { assertEquals(UnitSystem.IMPERIAL, seen.receive()) }
        }
        watching.cancel()
    }
}

private fun fillStorage(): Unit = js(
    """{
    let part = 0;
    for (let size = 1 << 23; size >= 1; size = size >> 1) {
        try { localStorage.setItem("filler" + part++, "x".repeat(size)); } catch (e) {}
    }
    }""",
)

private fun emptyFiller(): Unit = js("{ for (const key of Object.keys(localStorage)) if (key.startsWith('filler')) localStorage.removeItem(key); }")

private fun refuseStorage(how: String): Unit = js(
    """{
    window.realStorage = Object.getOwnPropertyDescriptor(window, "localStorage");
    const get = () => { if (how === "null") return null; throw new DOMException("denied", "SecurityError"); };
    Object.defineProperty(window, "localStorage", { configurable: true, get });
    }""",
)

private fun giveStorageBack(): Unit = js("{ Object.defineProperty(window, 'localStorage', window.realStorage); }")

private fun repeatWritesInAnotherContext(): Unit = js(
    """{
    const frame = document.body.appendChild(document.createElement("iframe"));
    const other = frame.contentWindow.localStorage;
    const items = Object.entries({ ...other });
    other.clear();
    for (const [key, value] of items) other.setItem(key, value);
    frame.remove();
    }""",
)
