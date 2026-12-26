package space.opensensor.web

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RippleConfiguration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.ExperimentalResourceApi
import org.jetbrains.compose.resources.awaitPendingResourceStateLoads
import org.jetbrains.compose.resources.stringResource
import space.opensensor.designsystem.BodyText
import space.opensensor.designsystem.BrowserRoot
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.designsystem.ScreenPadding
import space.opensensor.discover.DiscoverController
import space.opensensor.discover.DiscoverScreen
import space.opensensor.map.LocalMapNetwork
import space.opensensor.settings.DetailLevel
import space.opensensor.settings.PrivacyPolicy
import space.opensensor.settings.SettingsController
import space.opensensor.settings.SettingsScreen
import space.opensensor.shell.AppShell
import space.opensensor.shell.DiscoverKey
import space.opensensor.shell.ScanKey
import space.opensensor.shell.SettingsKey
import space.opensensor.shell.ShellBottomBar
import space.opensensor.shell.TopTab
import space.opensensor.storage.DatabaseGate
import space.opensensor.units.systemUnitSystem
import space.opensensor.web.resources.Res
import space.opensensor.web.resources.web_not_kept
import kotlin.time.Duration.Companion.seconds

/** Settings is one column of cards. Wider lines are hard to read. */
private val SettingsWidth = 720.dp

/** Someone who moves with the keyboard has to see where they are. Material's own focus tint is hard to see over a map. */
@OptIn(ExperimentalMaterial3Api::class)
private val VisibleFocus = RippleConfiguration(rippleAlpha = RippleAlpha(draggedAlpha = 0.16f, focusedAlpha = 0.3f, hoveredAlpha = 0.08f, pressedAlpha = 0.12f))

/** The longest the loading page waits for the words of the first screen. */
private val WordsWait = 5.seconds

/** What this page shows. A browser pairs no sensor, so My devices and the Developer level stay out. */
private val WebTabs = listOf(TopTab.DISCOVER, TopTab.SETTINGS)
private val WebLevels = listOf(DetailLevel.SIMPLE, DetailLevel.DETAILED)

/**
 * The web app, the shared shell with Discover and Settings. Nothing shows before the settings are read,
 * and [onReady] is called once the first screen has its words.
 *
 * [kept] is false when the browser keeps no settings. A line above the bottom bar then says so.
 */
@OptIn(ExperimentalResourceApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun WebApp(
    settings: SettingsController,
    discover: DiscoverController,
    publicSensors: Flow<Boolean>,
    kept: Boolean,
    version: String,
    onReady: () -> Unit,
) = BrowserRoot {
    val network by publicSensors.collectAsState(false)
    val prefs by settings.prefs.collectAsState()
    val choices = prefs ?: return@BrowserRoot
    LaunchedEffect(Unit) {
        withFrameNanos {}
        // A picture that never arrives must not keep the loading page up. start.js holds it for the words and fonts.
        withTimeoutOrNull(WordsWait) { awaitPendingResourceStateLoads() }
        withFrameNanos {}
        onReady()
    }
    PageTheme(choices.theme)
    val database = remember { DatabaseGate(open = {}) }
    CompositionLocalProvider(LocalMapNetwork provides network, LocalUriHandler provides NewTab, LocalRippleConfiguration provides VisibleFocus) {
        OpenSensorTheme(darkTheme = choices.theme.isDark(isSystemInDarkTheme())) {
            AppShell(
                database = database,
                entries = {
                    entry<DiscoverKey> { DiscoverScreen(discover, choices.detailLevel, onAddSensor = null, onReload = ::reloadPage) }
                    // The shell keeps a stack for each tab. No bar item, link or button leads here.
                    entry<ScanKey> {}
                    entry<SettingsKey> {
                        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), contentAlignment = Alignment.TopCenter) {
                            SettingsScreen(
                                controller = settings,
                                appVersion = version,
                                automaticUnits = remember { systemUnitSystem() },
                                libraryList = { Res.readBytes("files/aboutlibraries.json").decodeToString() },
                                modifier = Modifier.widthIn(max = SettingsWidth),
                                // The address in gradle.properties is the policy of the phone apps.
                                privacyPolicy = PrivacyPolicy.Bundled,
                                detailLevels = WebLevels,
                            )
                        }
                    }
                },
                startTab = remember { WebRoute.tabOf(pageHash()) },
                bottomBar = { nav ->
                    BrowserHistory(nav)
                    PageZoom(allowed = nav.tab != TopTab.DISCOVER)
                    Column {
                        if (!kept) NotKept()
                        ShellBottomBar(nav, tabs = WebTabs)
                    }
                },
            )
        }
    }
}

@Composable
private fun NotKept() = BodyText(
    stringResource(Res.string.web_not_kept),
    Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(horizontal = ScreenPadding, vertical = 8.dp),
    style = MaterialTheme.typography.bodySmall.copy(textAlign = TextAlign.Center),
)
