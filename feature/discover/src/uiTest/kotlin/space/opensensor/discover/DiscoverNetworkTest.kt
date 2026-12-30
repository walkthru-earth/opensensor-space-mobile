package space.opensensor.discover

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import space.opensensor.map.CameraRest
import space.opensensor.map.LocalMapNetwork
import space.opensensor.map.rememberMapStyle
import space.opensensor.net.BodyLimit
import space.opensensor.net.HttpRangeEngine
import space.opensensor.net.HttpRangeResponse
import space.opensensor.net.HttpTransportException
import space.opensensor.publicfeed.GeoBounds
import space.opensensor.publicfeed.OpenAqAggregatesFeed
import space.opensensor.publicfeed.platformH3Grid
import space.opensensor.uitest.awaitUntil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * One fake client for all of Discover, the readings and the basemap. The real basemap style is
 * loaded, and the map stand in asks the client for each address the style names, as MapLibre would.
 */
@OptIn(ExperimentalTestApi::class)
class DiscoverNetworkTest {
    private class FakeClient : HttpRangeEngine {
        // Requests can arrive on another thread while the test reads, so each read gets its own fixed list.
        private val seen = MutableStateFlow(emptyList<String>())
        val urls: List<String> get() = seen.value

        fun record(url: String) = seen.update { it + url }

        fun clear() {
            seen.value = emptyList()
        }

        override suspend fun get(url: String, range: String?, ifRange: String?, ifNoneMatch: String?, limit: BodyLimit): HttpRangeResponse {
            record(url)
            throw HttpTransportException("offline")
        }
    }

    private class MemoryPrefs : DiscoverPrefs {
        override suspend fun load() = DiscoverSaved()
        override suspend fun save(saved: DiscoverSaved) = Unit
    }

    @Composable
    private fun FakeMap(style: String?, client: FakeClient) = LaunchedEffect(style) {
        Regex("https?://[^\"{]+").findAll(style.orEmpty()).forEach { client.record(it.value) }
    }

    @Test
    fun openedAgainAfterTheSwitchWentOffItRequestsNothing() = runComposeUiTest {
        val client = FakeClient()
        val saved = MutableStateFlow(true)
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val controller = DiscoverController(scope, OpenAqAggregatesFeed(client), platformH3Grid(), MemoryPrefs(), "Africa/Cairo", now = { 0L }, io = Dispatchers.Unconfined)
        saved.onEach(controller::onPublicSensors).launchIn(scope)
        fun rest(zoom: Double) = controller.onCamera(CameraRest(GeoBounds(30.0, 29.0, 32.0, 31.0), zoom = zoom, lat = 30.0, lng = 31.0))
        var open by mutableStateOf(true)
        setContent {
            val network by saved.collectAsState(false)
            CompositionLocalProvider(LocalMapNetwork provides network) { if (open) FakeMap(rememberMapStyle(Color.White), client) }
        }
        rest(6.0)
        awaitUntil { client.urls.any { "collection.json" in it } && client.urls.any { "collection.json" !in it } }
        open = false
        waitForIdle()
        saved.value = false
        waitForIdle()
        client.clear()
        open = true
        waitForIdle()
        rest(6.5)
        controller.retry()
        // Past the 400 ms camera rest, when a read would leave.
        withContext(Dispatchers.Default) { delay(900) }
        waitForIdle()
        assertEquals(emptyList(), client.urls)
        assertTrue(controller.state.value.covered.isEmpty())
        scope.cancel()
    }
}
