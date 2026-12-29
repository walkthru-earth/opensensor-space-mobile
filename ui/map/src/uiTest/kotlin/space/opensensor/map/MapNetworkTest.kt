package space.opensensor.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import space.opensensor.designsystem.OpenSensorTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Every map takes its style from [rememberMapStyle], so this holds for Discover, the area picker of
 * setup and Device settings, and the History track, on both phones. The root follows the saved switch as
 * `MainActivity` and `AppRoot` do, and a page of it opens and closes.
 */
@OptIn(ExperimentalTestApi::class)
class MapNetworkTest {
    /** Counts each basemap request. */
    private class FakeClient {
        var requests = 0

        fun basemap(): String {
            requests++
            return ONLINE
        }
    }

    private val client = FakeClient()
    private val drawn = mutableListOf<String?>()
    private var open by mutableStateOf(true)

    @Composable
    private fun MapPage() {
        drawn += rememberMapStyle(Color.White) { client.basemap() }
    }

    private fun ComposeUiTest.showRoot(saved: Flow<Boolean>) = setContent {
        val network by saved.collectAsState(false)
        CompositionLocalProvider(LocalMapNetwork provides network) { if (open) MapPage() }
    }

    @Test
    fun aMapOpenedAgainAfterTheSwitchWentOffRequestsNothing() = runComposeUiTest {
        val saved = MutableStateFlow(true)
        showRoot(saved)
        waitForIdle()
        assertEquals(1, client.requests)
        open = false
        waitForIdle()
        saved.value = false
        waitForIdle()
        drawn.clear()
        open = true
        waitForIdle()
        assertEquals(1, client.requests, "the switch is off, so nothing new is requested")
        assertTrue(drawn.isNotEmpty() && ONLINE !in drawn, "drawn while off $drawn")
    }

    @Test
    fun turningTheSwitchOffTakesTheOnlineStyleAwayAtOnce() = runComposeUiTest {
        val saved = MutableStateFlow(true)
        showRoot(saved)
        waitForIdle()
        assertEquals(ONLINE, drawn.last())
        drawn.clear()
        saved.value = false
        waitForIdle()
        assertTrue(drawn.isNotEmpty() && ONLINE !in drawn, "drawn after off $drawn")
    }

    @Test
    fun aSwitchThatIsNotReadYetCountsAsOff() = runComposeUiTest {
        val saved = MutableSharedFlow<Boolean>(replay = 1)
        showRoot(saved)
        waitForIdle()
        assertEquals(0, client.requests)
        assertTrue(drawn.isNotEmpty() && ONLINE !in drawn)
        saved.tryEmit(true)
        waitForIdle()
        assertEquals(1, client.requests)
        assertEquals(ONLINE, drawn.last())
    }

    @Test
    fun theStyleFollowsTheAppThemeNotOnlyTheSystem() = runComposeUiTest {
        val asked = mutableListOf<Boolean>()
        var dark by mutableStateOf(true)
        setContent {
            OpenSensorTheme(darkTheme = dark) {
                CompositionLocalProvider(LocalMapNetwork provides true) {
                    rememberMapStyle(Color.White) {
                        asked += it
                        ONLINE
                    }
                }
            }
        }
        waitForIdle()
        dark = false
        waitForIdle()
        assertEquals(listOf(true, false), asked)
    }

    @Test
    fun aThemeChangeWhileTheBasemapIsReadDrawsNoPaper() = runComposeUiTest {
        var dark by mutableStateOf(true)
        val light = CompletableDeferred<String>()
        var cancelled = false
        setContent {
            OpenSensorTheme(darkTheme = dark) {
                CompositionLocalProvider(LocalMapNetwork provides true) {
                    drawn += rememberMapStyle(Color.White) { asksDark ->
                        if (asksDark) {
                            // Compose reports a cancelled read of a file in a browser as a missing file.
                            try {
                                awaitCancellation()
                            } catch (_: CancellationException) {
                                cancelled = true
                                throw IllegalStateException("no file")
                            }
                        }
                        light.await()
                    }
                }
            }
        }
        waitForIdle()
        dark = false
        waitForIdle()
        assertTrue(cancelled)
        light.complete(ONLINE)
        waitForIdle()
        assertEquals(listOf(null, ONLINE), drawn.distinct())
    }

    private companion object {
        const val ONLINE = "online"
    }
}
