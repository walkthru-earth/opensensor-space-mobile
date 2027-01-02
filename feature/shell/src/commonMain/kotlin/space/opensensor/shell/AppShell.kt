package space.opensensor.shell

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberDecoratedNavEntries
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import org.jetbrains.compose.resources.stringResource
import space.opensensor.designsystem.AppIcons
import space.opensensor.designsystem.BottomBarTab
import space.opensensor.designsystem.BrandBottomBar
import space.opensensor.storage.DatabaseGate
import space.opensensor.strings.resources.Res
import space.opensensor.strings.resources.nav_settings
import space.opensensor.strings.resources.tab_discover
import space.opensensor.strings.resources.tab_my_devices

/**
 * The app root on Android and iOS. One bottom bar (Discover, My devices, Settings) around one
 * Navigation 3 [NavDisplay]. Nothing is asked at launch.
 *
 * Each tab keeps its own back stack, decorated separately so a device left open in My devices keeps
 * its saved state and ViewModels while another tab shows. A key leaves its stack only on a real pop,
 * which is when its state is cleared. The rules live in [TabNavigator].
 *
 * Back (Android predictive back, the iOS start edge swipe) reaches [NavDisplay] through Navigation
 * Event. A screen that must take Back first, such as the open Discover sheet, registers its own
 * `NavigationBackHandler`, which wins because handlers run last in, first out.
 *
 * While [database] cannot open, one message covers the app ([DatabaseProblemScreen]). From there the
 * person can go to Discover and Settings, which work without it. Every other page shows the message until
 * it opens.
 *
 * [entries] supplies each platform's screens until they move to common. [bottomBar] defaults to
 * [ShellBottomBar]. [home] is the tab Back ends on, which the phones take from [rememberFirstTab]. The app
 * starts there too, unless a web link names another [startTab]. With [hasSensor] the app asks once more when it
 * comes back to the map ([homeAfterReturn]), since Android keeps its pages for days.
 */
@Composable
fun AppShell(
    database: DatabaseGate,
    entries: EntryProviderScope<NavKey>.(TabNavigator) -> Unit,
    modifier: Modifier = Modifier,
    home: TopTab = TopTab.DISCOVER,
    startTab: TopTab = home,
    hasSensor: (suspend () -> Boolean)? = null,
    bottomBar: @Composable (TabNavigator) -> Unit = { ShellBottomBar(it) },
) {
    val discover = rememberNavBackStack(AppNavConfig, TopTab.DISCOVER.root)
    val devices = rememberNavBackStack(AppNavConfig, TopTab.MY_DEVICES.root)
    val settings = rememberNavBackStack(AppNavConfig, TopTab.SETTINGS.root)
    var tab by rememberSaveable { mutableStateOf(startTab) }
    // Only a first start runs this. Pages that Android restored were away, so the app asks again there too.
    val firstStart = remember { mutableStateOf(false) }
    var homeNow by rememberSaveable {
        firstStart.value = true
        mutableStateOf(home)
    }
    val nav = remember(discover, devices, settings) {
        TabNavigator(
            stacks = mapOf(TopTab.DISCOVER to discover, TopTab.MY_DEVICES to devices, TopTab.SETTINGS to settings),
            readTab = { tab },
            writeTab = { tab = it },
            readHome = { homeNow },
        )
    }

    val latestHasSensor by rememberUpdatedState(hasSensor)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        var wasAway = !firstStart.value
        // Runs at each start of the app, also after a stop too short to draw anything.
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val returns = wasAway
            wasAway = true
            val ask = latestHasSensor
            if (!returns || ask == null) return@repeatOnLifecycle
            val next = homeAfterReturn(homeNow, onFirstPage = { nav.onFirstPage }) { ask() }
            if (next != homeNow) {
                homeNow = next
                tab = next
            }
        }
    }

    val notice = rememberDatabaseNotice(database)

    // Navigation 3 keeps each decorated entry while its key stays on the stack, so the content built
    // on first composition would hold the values [entries] captured then (settings still unread, say).
    // Each entry's content therefore looks itself up again in the latest [entries] when it composes.
    val latestEntries by rememberUpdatedState(entries)
    val provider: (NavKey) -> NavEntry<NavKey> = remember(nav, notice) {
        { key ->
            val built = entryProvider<NavKey> { latestEntries(nav) }(key)
            NavEntry(key, contentKey = built.contentKey, metadata = built.metadata) { current ->
                val failed = notice.failed
                when {
                    current is DiscoverKey || current is SettingsKey || notice.open -> entryProvider<NavKey> { latestEntries(nav) }(current).Content()
                    failed != null -> DatabaseProblemScreen(failed.problem, failed.retrying, notice.stillFailed, notice::tryAgain)
                }
            }
        }
    }

    // One decorated list per tab. Switching tabs only changes what is drawn.
    val entriesByTab = TopTab.entries.associateWith { t ->
        key(t) {
            rememberDecoratedNavEntries(
                backStack = nav.stack(t),
                entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator(), rememberViewModelStoreNavEntryDecorator()),
                entryProvider = provider,
            )
        }
    }

    val failed = notice.failed
    if (failed != null && notice.coversApp) {
        DatabaseProblemScreen(failed.problem, failed.retrying, notice.stillFailed, notice::tryAgain, modifier, onOpen = {
            nav.select(it)
            notice.uncover()
        })
        return
    }

    Scaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.background,
        // Screens own their top insets. Only the bar's height is passed down, and consumed so a
        // screen's own Scaffold does not add the navigation bar inset a second time.
        contentWindowInsets = WindowInsets(0),
        bottomBar = { if (nav.showsBottomBar || !notice.open) bottomBar(nav) },
    ) { padding ->
        NavDisplay(
            entries = nav.visibleTabs.flatMap { entriesByTab.getValue(it) },
            modifier = Modifier.padding(padding).consumeWindowInsets(padding),
            onBack = { nav.pop() },
        )
    }
}

/**
 * The shared bottom bar ([BrandBottomBar]) with the three tabs, the same on both phone apps. The web app connects no
 * sensor, so its middle tab is [middle], over the same stack.
 */
@Composable
fun ShellBottomBar(nav: TabNavigator, modifier: Modifier = Modifier, middle: BottomBarTab<TopTab>? = null) {
    BrandBottomBar(
        tabs = listOf(
            BottomBarTab(TopTab.DISCOVER, stringResource(Res.string.tab_discover), AppIcons.Outlined.Map),
            middle ?: BottomBarTab(TopTab.MY_DEVICES, stringResource(Res.string.tab_my_devices), AppIcons.Outlined.Sensors),
            BottomBarTab(TopTab.SETTINGS, stringResource(Res.string.nav_settings), AppIcons.Outlined.Settings),
        ),
        selected = nav.tab,
        onSelect = nav::select,
        modifier = modifier,
    )
}
