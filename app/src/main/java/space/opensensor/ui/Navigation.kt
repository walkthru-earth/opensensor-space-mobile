package space.opensensor.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import space.opensensor.shell.AppShell
import space.opensensor.shell.DebugKey
import space.opensensor.shell.DeviceKey
import space.opensensor.shell.DiscoverKey
import space.opensensor.shell.FileMetricsKey
import space.opensensor.shell.FilesKey
import space.opensensor.shell.HistoryKey
import space.opensensor.shell.ScanKey
import space.opensensor.shell.SettingsKey
import space.opensensor.shell.SetupKey
import space.opensensor.shell.TabNavigator
import space.opensensor.shell.TodayKey
import space.opensensor.shell.rememberFirstTab
import space.opensensor.storage.DatabaseState
import space.opensensor.ui.debug.DebugScreen
import space.opensensor.ui.device.DeviceRoute
import space.opensensor.ui.device.TodayRoute
import space.opensensor.ui.discover.DiscoverRoute
import space.opensensor.ui.files.FileMetricsRoute
import space.opensensor.ui.files.FilesRoute
import space.opensensor.ui.history.HistoryScreen
import space.opensensor.ui.permissions.rememberLanGranted
import space.opensensor.ui.scan.ScanScreen
import space.opensensor.ui.settings.SettingsScreen
import space.opensensor.ui.setup.SetupRoute

/**
 * The Android host of the shared shell ([AppShell], `:feature:shell`). The shell owns the bottom
 * bar, the per-tab back stacks and the Back rules on both apps. This file supplies the Android
 * screens as entries, each with its Hilt ViewModels, until a screen moves to common.
 */
@Composable
fun MainNavigation(modifier: Modifier = Modifier, level: ShellLevelViewModel = hiltViewModel()) {
    // Matching a Wi-Fi sensor to a saved one reads the database.
    val database by level.database.state.collectAsStateWithLifecycle()
    if (database == DatabaseState.Open) LanDiscoveryEffect()
    // Read at tap time, so a level changed in Settings applies without recomposing the entries.
    val developer = { level.developer.value == true }
    val home = rememberFirstTab(level::hasSensor) ?: return
    AppShell(database = level.database, entries = { nav -> androidEntries(nav, developer) }, modifier = modifier, home = home, hasSensor = level::hasSensor)
}

/** Every Android destination. Hilt stays at this edge, the shell never sees it. */
private fun EntryProviderScope<NavKey>.androidEntries(nav: TabNavigator, developer: () -> Boolean) {
    entry<DiscoverKey> {
        DiscoverRoute(onAddSensor = { nav.openSetup(DiscoverKey) }, onOpenSensor = { address -> nav.openSensor(DiscoverKey, address) })
    }
    entry<ScanKey> {
        ScanScreen(
            onOpen = { address -> nav.open(ScanKey, TodayKey(address)) },
            onAdd = { address, name -> nav.openSetup(ScanKey, pick = address, pickName = name) },
            onSetup = { request -> nav.finishSetup(request.id, request.name, request.known, request.auto) },
            onSetupMany = { nav.openSetup(ScanKey) },
        )
    }
    entry<SettingsKey> {
        SettingsScreen()
    }
    entry<TodayKey> { key ->
        TodayRoute(
            address = key.address,
            // The Station page is the hub. Each page is a plain push, so Back returns here.
            onOpenHistory = { nav.open(key, HistoryKey(key.address)) },
            onOpenFiles = { nav.open(key, FilesKey(key.address)) },
            onOpenDevice = { nav.open(key, DeviceKey(key.address)) },
            onOpenUpload = { nav.open(key, DeviceKey(key.address, atUpload = true)) },
            // The shell checks the stored level itself, and the Debug screen pops when the level drops.
            onOpenDebug = { nav.openDebug(key, key.address, developer = developer()) },
            onDisconnected = { nav.closeSensor(key) },
        )
    }
    entry<HistoryKey> { key ->
        HistoryScreen(
            address = key.address,
            onBack = { nav.popIfTop { it == key } },
        )
    }
    entry<FilesKey> { key ->
        FilesRoute(
            address = key.address,
            onBack = { nav.popIfTop { it == key } },
            onOpenFileMetrics = { thing, name -> nav.open(key, FileMetricsKey(thing, name)) },
            onDisconnected = { nav.closeSensor(key) },
        )
    }
    entry<FileMetricsKey> { key ->
        FileMetricsRoute(
            thing = key.thing,
            name = key.name,
            onBack = { nav.popIfTop { it is FileMetricsKey } },
        )
    }
    entry<DeviceKey> { key ->
        DeviceRoute(
            address = key.address,
            atUpload = key.atUpload,
            onBack = { nav.popIfTop { it == key } },
            onDisconnected = { nav.closeSensor(key) },
        )
    }
    entry<SetupKey> { key ->
        SetupRoute(
            resume = key.resume,
            pick = key.pick,
            pickName = key.pickName,
            offer = key.offer,
            onClose = { nav.popIfTop { it == key } },
            onOpenSensor = { address -> nav.finishSetupAt(key, address) },
        )
    }
    entry<DebugKey> { key ->
        DebugScreen(
            address = key.address,
            onBack = { nav.popIfTop { it is DebugKey } },
            onDisconnected = { nav.closeSensor(key) },
        )
    }
}

/**
 * Browse mDNS for `_ossync._tcp` while the app is started and the local-network permission is
 * already held (API 37+, always on below). It never asks. A Scan tap and a Wi-Fi action on the Device screen ask. Stopping on background keeps the radio and the permission
 * honest: discovery is only ever running while the user is looking at the app.
 */
@Composable
private fun LanDiscoveryEffect(viewModel: LanDiscoveryViewModel = hiltViewModel()) {
    val granted = rememberLanGranted()
    LifecycleStartEffect(granted) {
        viewModel.setActive(granted)
        onStopOrDispose { viewModel.setActive(false) }
    }
}
