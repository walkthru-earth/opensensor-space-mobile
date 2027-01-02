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
import androidx.compose.runtime.rememberCoroutineScope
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
import space.opensensor.designsystem.AppIcons
import space.opensensor.designsystem.BodyText
import space.opensensor.designsystem.BottomBarTab
import space.opensensor.designsystem.BrowserRoot
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.designsystem.ScreenPadding
import space.opensensor.discover.DiscoverController
import space.opensensor.discover.DiscoverScreen
import space.opensensor.files.FileMetricsScreen
import space.opensensor.files.FilesScreen
import space.opensensor.history.HistoryScreen
import space.opensensor.history.HistoryTopBar
import space.opensensor.history.sensorLabels
import space.opensensor.map.LocalMapNetwork
import space.opensensor.settings.DetailLevel
import space.opensensor.settings.PrivacyPolicy
import space.opensensor.settings.SettingsController
import space.opensensor.settings.SettingsScreen
import space.opensensor.shell.AppShell
import space.opensensor.shell.DiscoverKey
import space.opensensor.shell.FileMetricsKey
import space.opensensor.shell.FilesKey
import space.opensensor.shell.HistoryKey
import space.opensensor.shell.ScanKey
import space.opensensor.shell.SettingsKey
import space.opensensor.shell.ShellBottomBar
import space.opensensor.shell.TopTab
import space.opensensor.storage.DatabaseGate
import space.opensensor.units.UnitFormatter
import space.opensensor.units.UnitSystem
import space.opensensor.units.systemUnitSystem
import space.opensensor.web.resources.Res
import space.opensensor.web.resources.web_my_files
import space.opensensor.web.resources.web_not_kept
import kotlin.time.Duration.Companion.seconds

/** Settings is one column of cards. Wider lines are hard to read. */
private val SettingsWidth = 720.dp

/** Someone who moves with the keyboard has to see where they are. Material's own focus tint is hard to see over a map. */
@OptIn(ExperimentalMaterial3Api::class)
private val VisibleFocus = RippleConfiguration(rippleAlpha = RippleAlpha(draggedAlpha = 0.16f, focusedAlpha = 0.3f, hoveredAlpha = 0.08f, pressedAlpha = 0.12f))

/** The longest the loading page waits for the words of the first screen. */
private val WordsWait = 5.seconds

/** A browser pairs no sensor, so the Developer level stays out. */
private val WebLevels = listOf(DetailLevel.SIMPLE, DetailLevel.DETAILED)

/**
 * The web app, the shared shell with Discover, My files in the place of My devices, and Settings. Nothing shows before the settings are read,
 * and [onReady] is called once the first screen has its words.
 *
 * [kept] is false when the browser keeps no settings. A line above the bottom bar then says so.
 */
@OptIn(ExperimentalResourceApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun WebApp(
    settings: SettingsController,
    discover: DiscoverController,
    archive: WebArchive,
    adding: MyFiles,
    deleting: Deleting,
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
    // My files says itself when the recordings do not open. Discover and Settings never ask for them.
    val database = remember { DatabaseGate(open = {}) }
    val units = remember(choices.unitSystem) { UnitFormatter(if (choices.unitSystem == UnitSystem.AUTO) systemUnitSystem() else choices.unitSystem) }
    CompositionLocalProvider(LocalMapNetwork provides network, LocalUriHandler provides NewTab, LocalRippleConfiguration provides VisibleFocus) {
        OpenSensorTheme(darkTheme = choices.theme.isDark(isSystemInDarkTheme())) {
            AppShell(
                database = database,
                entries = { nav ->
                    entry<DiscoverKey> { DiscoverScreen(discover, choices.detailLevel, onAddSensor = null, onReload = ::reloadPage) }
                    entry<ScanKey> {
                        WhenOpen(archive, onBack = null, deleting) {
                            val here by remember(archive) { archive.index.here() }.collectAsState(null)
                            val left by archive.left.collectAsState()
                            MyFilesScreen(adding, deleting, left, here, onChoose = {
                                chooseFiles { files ->
                                    deleting.forget()
                                    adding.add(files)
                                }
                            }, onHistory = { nav.open(ScanKey, HistoryKey(ALL)) }, onFiles = { nav.open(ScanKey, FilesKey(ALL)) })
                        }
                    }
                    entry<HistoryKey> {
                        val back = { nav.popIfTop { it is HistoryKey } }
                        WhenOpen(archive, back, deleting) { HistoryScreen(archive.history, units, choices.detailLevel) { HistoryTopBar(back) } }
                    }
                    entry<FilesKey> { key ->
                        val back = { nav.popIfTop { it is FilesKey } }
                        WhenOpen(archive, back, deleting) {
                            val here by remember(archive) { archive.index.here() }.collectAsState(null)
                            val boards = here?.sensors.orEmpty().associate { it.thing to it.board }
                            FilesScreen(
                                archive.filesOfAll,
                                choices.detailLevel,
                                onOpenFileMetrics = { thing, name -> nav.open(key, FileMetricsKey(thing, name)) },
                                onBack = back,
                                sensors = sensorLabels(boards.keys.toList(), boards),
                            )
                        }
                    }
                    entry<FileMetricsKey> { key ->
                        val back = { nav.popIfTop { it is FileMetricsKey } }
                        WhenOpen(archive, back, deleting) {
                            val scope = rememberCoroutineScope()
                            val metrics = remember(key) { archive.metricsIn(scope) }
                            LaunchedEffect(metrics) { metrics.load(key.thing, key.name) }
                            val state by metrics.state.collectAsState()
                            val rows by metrics.rows.collectAsState()
                            FileMetricsScreen(state, choices.detailLevel, key.name, rows, metrics::page, back)
                        }
                    }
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
                        ShellBottomBar(nav, middle = BottomBarTab(TopTab.MY_DEVICES, stringResource(Res.string.web_my_files), AppIcons.Storage))
                    }
                },
            )
        }
    }
}

/** History and Files show the whole archive, not the one of a device. */
private const val ALL = "archive"

@Composable
private fun NotKept() = BodyText(
    stringResource(Res.string.web_not_kept),
    Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(horizontal = ScreenPadding, vertical = 8.dp),
    style = MaterialTheme.typography.bodySmall.copy(textAlign = TextAlign.Center),
)
