@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.web

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.ComposeViewport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import org.jetbrains.compose.resources.configureWebResources
import space.opensensor.discover.DiscoverController
import space.opensensor.family.air.AirFamily
import space.opensensor.map.configureWebMap
import space.opensensor.model.LaunchCheck
import space.opensensor.net.FetchRangeEngine
import space.opensensor.publicfeed.OpenAqAggregatesFeed
import space.opensensor.publicfeed.platformH3Grid
import space.opensensor.settings.SettingsController
import space.opensensor.settings.openWebSettings
import kotlin.time.Clock

/** The entry of the web app. `start.js` loads it once the browser has what it needs. */
@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    LaunchCheck.strict = developmentBuild()
    // The page is outside the folder of its build (docs/web.md).
    val files = buildFolder()
    configureWebResources { resourcePathMapping { files + it } }
    AirFamily.install()
    configureWebMap()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val stored = openWebSettings()
    val settings = SettingsController(scope, stored.repository)
    val discover = DiscoverController(
        scope = scope,
        feed = OpenAqAggregatesFeed(FetchRangeEngine()),
        h3 = platformH3Grid(),
        prefs = WebDiscoverPrefs(),
        timeZoneId = timeZone(),
        now = { Clock.System.now().toEpochMilliseconds() },
        savePublicSensorsOn = { stored.repository.setShowPublicSensors(true) },
    )
    stored.repository.showPublicSensors.onEach(discover::onPublicSensors).launchIn(scope)
    val archive = WebArchive(files + "opfs-worker.js", scope)
    val adding = MyFiles(scope, archive::import, archive::showInHistory)
    val deleting = Deleting(scope, adding::forget, archive::delete)
    // Without this Compose fetches a face from Google for a letter the bundled fonts lack.
    ComposeViewport("app", configure = { fontFallbackUrl = null }) {
        WebApp(settings, discover, archive, adding, deleting, stored.repository.showPublicSensors, stored.kept, appVersion(), ::ready)
    }
}

/** Webpack replaces the name while it builds, so a production script holds only the answer. */
private fun developmentBuild(): Boolean = js("process.env.NODE_ENV !== 'production'")

private fun timeZone(): String = js("Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC'")

private fun appVersion(): String = js("document.querySelector('meta[name=app-version]')?.content ?? ''")

private fun buildFolder(): String = js("globalThis.openSensorFiles")

/** Takes the loading page of `index.html` away. */
private fun ready(): Unit = js("{ globalThis.openSensorReady?.(); }")
