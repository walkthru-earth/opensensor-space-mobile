@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.web

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext
import space.opensensor.discover.DiscoverController
import space.opensensor.family.air.AirFamily
import space.opensensor.map.configureWebMap
import space.opensensor.net.FetchRangeEngine
import space.opensensor.publicfeed.OpenAqAggregatesFeed
import space.opensensor.publicfeed.platformH3Grid
import space.opensensor.settings.SettingsController
import space.opensensor.settings.ThemeChoice
import space.opensensor.settings.openWebSettings
import space.opensensor.uitest.inLanguage
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** Once for the page, before its first map. */
private val mapConfigured: Unit by lazy { configureWebMap() }

/** The page from the address to the tab and back, with public sensors off, so nothing is downloaded. */
@OptIn(ExperimentalTestApi::class)
class WebAppTest {
    private val scope = CoroutineScope(Job() + Dispatchers.Main)
    private var ready = 0

    @BeforeTest
    fun start() {
        AirFamily.install()
        mapConfigured
        // An entry of its own, so Back stays inside this page.
        push("#discover")
    }

    @AfterTest
    fun stop() {
        scope.cancel()
        push("")
    }

    private fun ComposeUiTest.show(kept: Boolean = true) {
        val discover = DiscoverController(scope, OpenAqAggregatesFeed(FetchRangeEngine()), platformH3Grid(), WebDiscoverPrefs("opensensor.discover.test"), "UTC", now = { 0 })
        val settings = SettingsController(scope, openWebSettings("opensensor.settings.test").repository)
        val archive = WebArchive("/fixtures/opfs-worker.js", scope)
        val adding = MyFiles(scope, { _, _ -> error("nothing is added here") })
        setContent { WebApp(settings, discover, archive, adding, Deleting(scope, delete = archive::delete), flowOf(false), kept, "1.2.3", { ready++ }) }
    }

    /** Keeps the test clock going while files load. The page waits on it too, which `awaitUntil` does not allow for. */
    private suspend fun ComposeUiTest.await(condition: () -> Boolean) {
        val start = TimeSource.Monotonic.markNow()
        while (!condition()) {
            if (start.elapsedNow() > 20.seconds) throw AssertionError("not true after 20 s")
            withContext(Dispatchers.Default) { delay(20) }
            waitForIdle()
        }
    }

    private fun ComposeUiTest.tab(name: String) = onNode(isSelectable() and hasText(name))

    private fun ComposeUiTest.count(text: String) = onAllNodesWithText(text).fetchSemanticsNodes().size

    @Test
    fun theAddressOpensItsTab() = renderTests {
        push("#settings")
        render {
            show()
            await { count("Units") + count("UNITS") > 0 }
            tab("Settings").assertIsSelected()
            await { title() == "Settings, opensensor.space" }
            await { ready == 1 }
            assertEquals(0, count("Developer"))
            assertEquals(0, count("Language"))
            assertEquals(0, count("My devices"))
            assertEquals(1, count("My files"))
        }
    }

    @Test
    fun aTabIsAnEntryOfTheHistory() = renderTests {
        render {
            show()
            await { ready == 1 }
            val before = entries()
            assertEquals("#discover", pageHash())
            tab("Settings").performClick()
            await { pageHash() == "#settings" }
            assertEquals(before + 1, entries())
            back()
            await { pageHash() == "#discover" && title() == "Discover, opensensor.space" }
            tab("Discover").assertIsSelected()
            forward()
            await { title() == "Settings, opensensor.space" }
            assertEquals(before + 1, entries(), "Back and Forward add no entry")
        }
    }

    @Test
    fun thePageAroundTheAppHasTheThemeChosenInSettings() = renderTests {
        val settings = openWebSettings("opensensor.settings.test").repository
        try {
            for ((choice, theme) in listOf(ThemeChoice.DARK to "dark", ThemeChoice.LIGHT to "light", ThemeChoice.SYSTEM to "")) {
                settings.setTheme(choice)
                render {
                    show()
                    await { pageTheme() == theme }
                    assertEquals(theme, keptTheme(), "for the next start")
                }
            }
        } finally {
            settings.setTheme(ThemeChoice.SYSTEM)
            clearTheme()
        }
    }

    @Test
    fun aBrowserThatKeepsNothingIsSaid() = renderTests {
        for ((language, words) in mapOf("en" to "Your browser does not keep settings. They last until you close this page.", "ar" to "متصفحك مش بيحتفظ بالإعدادات. بتفضل لحد ما الصفحة دي تتقفل.")) {
            inLanguage(language) {
                render {
                    show(kept = false)
                    await { count(words) == 1 }
                }
            }
        }
        render {
            ready = 0
            show()
            await { ready == 1 }
            assertTrue(count("Your browser does not keep settings. They last until you close this page.") == 0)
        }
    }
}

private fun push(hash: String): Unit = js("history.pushState(null, '', location.pathname + location.search + hash)")

private fun back(): Unit = js("history.back()")

private fun forward(): Unit = js("history.forward()")

private fun entries(): Int = js("history.length")

private fun title(): String = js("document.title")

private fun pageTheme(): String = js("document.documentElement.dataset.theme ?? ''")

private fun keptTheme(): String = js("localStorage.getItem('opensensor.theme') ?? ''")

private fun clearTheme(): Unit = js("{ delete document.documentElement.dataset.theme; localStorage.removeItem('opensensor.theme'); }")
