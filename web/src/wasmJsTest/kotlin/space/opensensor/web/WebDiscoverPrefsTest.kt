@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.web

import kotlinx.coroutines.test.runTest
import space.opensensor.discover.DiscoverSaved
import space.opensensor.discover.SavedCamera
import space.opensensor.publicfeed.FeedWindow
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class WebDiscoverPrefsTest {
    private val key = "opensensor.discover.test"
    private val prefs = WebDiscoverPrefs(key)

    @AfterTest
    fun clear() = remove(key)

    @Test
    fun whatIsSavedIsReadAgain() = runTest {
        assertEquals(DiscoverSaved(), prefs.load())
        val saved = DiscoverSaved(SavedCamera(5.6, -0.19, 7.5), "pm25", FeedWindow.entries.last(), firstRunDone = true)
        prefs.save(saved)
        assertEquals(saved, WebDiscoverPrefs(key).load())
        prefs.save(DiscoverSaved())
        assertEquals(DiscoverSaved(), WebDiscoverPrefs(key).load())
    }

    @Test
    fun anythingElseUnderTheKeyStartsFresh() = runTest {
        for (text in listOf("", "{", "[]", "null", "\"x\"", """{"lat":"x","lng":{},"zoom":[]}""", """{"lat":500,"lng":0,"zoom":3}""", """{"lat":1,"lng":2}""", """{"window":"decade"}""")) {
            put(key, text)
            assertEquals(DiscoverSaved(), prefs.load(), text)
        }
    }

    @Test
    fun aBrowserWithoutStorageStartsFreshAndSavesNothing() = runTest {
        refuseStorage()
        try {
            prefs.save(DiscoverSaved(firstRunDone = true))
            assertEquals(DiscoverSaved(), prefs.load())
        } finally {
            allowStorage()
        }
        assertEquals(DiscoverSaved(), prefs.load())
    }
}

private fun put(key: String, value: String): Unit = js("localStorage.setItem(key, value)")

private fun remove(key: String): Unit = js("localStorage.removeItem(key)")

private fun refuseStorage(): Unit = js("{ globalThis.keptStorage = Object.getOwnPropertyDescriptor(window, 'localStorage'); Object.defineProperty(window, 'localStorage', { get() { throw new DOMException('no', 'SecurityError') }, configurable: true }); }")

private fun allowStorage(): Unit = js("Object.defineProperty(window, 'localStorage', globalThis.keptStorage)")
