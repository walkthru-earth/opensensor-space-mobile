package space.opensensor.devices

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import space.opensensor.designsystem.AppIcons
import space.opensensor.designsystem.BrandCard
import space.opensensor.designsystem.CardGap
import space.opensensor.designsystem.CardTone
import space.opensensor.designsystem.Eyebrow
import space.opensensor.designsystem.FitText
import space.opensensor.designsystem.FloatingActionSlot
import space.opensensor.designsystem.FloatingControl
import space.opensensor.designsystem.FloatingTextButton
import space.opensensor.designsystem.InfoButton
import space.opensensor.designsystem.InfoContent
import space.opensensor.designsystem.InfoLink
import space.opensensor.designsystem.pageSides
import space.opensensor.devices.resources.Res
import space.opensensor.devices.resources.devices_on_wifi
import space.opensensor.devices.resources.info_collect_background
import space.opensensor.devices.resources.info_collect_body
import space.opensensor.devices.resources.info_collect_foreground
import space.opensensor.devices.resources.info_connect_body1
import space.opensensor.devices.resources.info_connect_body2
import space.opensensor.devices.resources.info_connect_body3
import space.opensensor.devices.resources.info_connect_privacy
import space.opensensor.devices.resources.info_connect_title
import space.opensensor.devices.resources.scan_bluetooth_off
import space.opensensor.devices.resources.scan_button_scan
import space.opensensor.devices.resources.scan_button_stop
import space.opensensor.devices.resources.scan_collect_all
import space.opensensor.devices.resources.scan_collect_running
import space.opensensor.devices.resources.scan_failed
import space.opensensor.devices.resources.scan_known
import space.opensensor.devices.resources.scan_local_network_denied
import space.opensensor.devices.resources.scan_nearby
import space.opensensor.devices.resources.scan_new_sensors
import space.opensensor.devices.resources.scan_unnamed
import space.opensensor.permissions.RuntimeAccess
import space.opensensor.settings.DetailLevel
import space.opensensor.strings.resources.perm_open_settings
import space.opensensor.strings.resources.tab_my_devices
import space.opensensor.units.UnitFormatter
import space.opensensor.strings.resources.Res as SharedRes

/** What differs between the two apps on this screen. */
data class DevicesPlatform(
    /** Android runs Collect all in a background worker with a notification, iOS while the app is open. */
    val collectInBackground: Boolean,
    /** Android turns Bluetooth on from a system question in the app. iOS has no such way. */
    val turnsBluetoothOn: Boolean = true,
)

/**
 * My devices. One list of the links open now, the sensors nearby, the known sensors that are not
 * nearby and the sensors on the Wi-Fi this phone does not know yet. Stateless, the route owns the
 * controller and the permission dialogs.
 *
 * It is the one place to add a sensor. Once Bluetooth is allowed and the radio is on, the screen scans
 * while it is visible and stops when it leaves. Bluetooth is asked for only from a tap on Scan, on the
 * button of the [NearbyGuide] or on Sync for all sensors. Opening a sensor never asks, see [openThing]. [units] shows the archive day means in the owner's unit system.
 */
@Composable
fun MyDevicesScreen(
    state: DevicesUiState,
    level: DetailLevel,
    bluetooth: RuntimeAccess,
    platform: DevicesPlatform,
    onAction: (DevicesAction) -> Unit,
    modifier: Modifier = Modifier,
    topActions: @Composable RowScope.() -> Unit = {},
    onScanTap: (() -> Unit)? = null,
    onOpenLocalNetworkSettings: (() -> Unit)? = null,
    units: UnitFormatter = UnitFormatter.Metric,
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var explicitScan by remember { mutableStateOf(false) }
    LaunchedEffect(state.scanning) { if (!state.scanning) explicitScan = false }
    val looked = rememberLooked(state.scanning)
    val addedOrder = remember { StandingOrder() }
    val nearbyOrder = remember { StandingOrder() }
    val scroll = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val showStop = state.scanning && (onScanTap == null || explicitScan)

    val latestOnAction by rememberUpdatedState(onAction)
    LifecycleStartEffect(bluetooth.ready) {
        if (bluetooth.ready) latestOnAction(DevicesAction.StartScan)
        onStopOrDispose { latestOnAction(DevicesAction.StopScan) }
    }

    // Scan and the buttons of the two Bluetooth cases do the same.
    val scan = {
        explicitScan = true
        // A declined Bluetooth request still allows a local Wi-Fi browse.
        val start = { if (onScanTap == null) onAction(DevicesAction.StartScan) else onScanTap() }
        bluetooth.run(onDeclined = start, action = start)
    }

    val list = state.list
    val added = addedOrder.arrange(list.added())
    val notAdded = nearbyOrder.arrange(list.notAdded())
    val newOnes = notAdded.filter { !it.row.setUp }
    // How many entries the list has from the first new one to its end, with the sensors on the Wi-Fi and their heading.
    val fromNew by rememberUpdatedState(
        if (newOnes.isEmpty()) {
            0
        } else {
            val onWifi = if (list.wifiOnly.isEmpty()) 0 else list.wifiOnly.size + 1
            notAdded.size - notAdded.indexOf(newOnes.first()) + onWifi
        },
    )
    val newBelow by remember { derivedStateOf { fromNew > 0 && scroll.layoutInfo.totalItemsCount - fromNew > scroll.lastSeen() } }

    CompositionLocalProvider(LocalArchiveUnits provides units) {
        Scaffold(
            modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                LargeTopAppBar(
                    // One line, shrunk to fit, so "أجهزتي" never leaves its last letter behind (#144).
                    title = { FitText(stringResource(SharedRes.string.tab_my_devices), Modifier.semantics { heading() }) },
                    scrollBehavior = scrollBehavior,
                    actions = {
                        InfoButton(
                            InfoContent(
                                stringResource(Res.string.info_connect_title),
                                stringResource(Res.string.info_connect_body1),
                                stringResource(Res.string.info_connect_body2),
                                stringResource(Res.string.info_connect_body3),
                            ),
                            link = InfoLink(stringResource(Res.string.info_connect_privacy)) { onAction(DevicesAction.OpenPrivacy) },
                        )
                        topActions()
                    },
                )
            },
            // Scan floats over the list, which goes on beside it and scrolls its end clear of it (#146).
            bottomBar = {
                val onClick = {
                    if (showStop) {
                        explicitScan = false
                        onAction(DevicesAction.StopScan)
                    } else {
                        scan()
                    }
                }
                FloatingActionSlot {
                    // A new sensor stands last, so this leads to it when the page is longer than the screen.
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (newBelow) {
                            FloatingTextButton(
                                text = pluralStringResource(Res.plurals.scan_new_sensors, newOnes.size, newOnes.size),
                                onClick = { scope.launch { scroll.animateScrollToItem((scroll.layoutInfo.totalItemsCount - fromNew).coerceAtLeast(0)) } },
                                modifier = Modifier.testTag(NEW_BUTTON_TAG).semantics { liveRegion = LiveRegionMode.Polite },
                                primary = false,
                            )
                        }
                        FloatingTextButton(
                            text = stringResource(if (showStop) Res.string.scan_button_stop else Res.string.scan_button_scan),
                            onClick = onClick,
                            modifier = Modifier.testTag(SCAN_BUTTON_TAG),
                            primary = !showStop,
                            icon = { Icon(if (showStop) AppIcons.Stop else AppIcons.Radar, contentDescription = null) },
                        )
                    }
                }
            },
        ) { padding ->
            val guide = nearbyGuide(state, granted = bluetooth.granted, radioOn = bluetooth.radioOn, looked = looked)
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                state = scroll,
                contentPadding = PaddingValues(
                    start = pageSides(),
                    end = pageSides(),
                    top = padding.calculateTopPadding() + 8.dp,
                    bottom = padding.calculateBottomPadding() + 8.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(CardGap),
            ) {
                // Always there, so a search that starts or ends moves no row.
                item(key = "progress") {
                    Box(Modifier.fillMaxWidth().height(4.dp)) { if (state.scanning) LinearProgressIndicator(Modifier.fillMaxWidth()) }
                }
                // The guide says the same with a button.
                state.scanProblem?.takeUnless { it == ScanProblem.BLUETOOTH_OFF && guide == NearbyGuide.BLUETOOTH_OFF }?.let { problem ->
                    item(key = "problem") {
                        // Appears while the user waits on a scan, so screen readers hear it without moving focus.
                        BrandCard(
                            tone = CardTone.ALERT,
                            contentPadding = PaddingValues(16.dp),
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        ) {
                            Text(
                                stringResource(
                                    when (problem) {
                                        ScanProblem.BLUETOOTH_OFF -> Res.string.scan_bluetooth_off
                                        ScanProblem.LOCAL_NETWORK_DENIED -> Res.string.scan_local_network_denied
                                        ScanProblem.FAILED -> Res.string.scan_failed
                                    },
                                ),
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            if (problem == ScanProblem.LOCAL_NETWORK_DENIED && onOpenLocalNetworkSettings != null) {
                                TextButton(onClick = onOpenLocalNetworkSettings) {
                                    Text(stringResource(SharedRes.string.perm_open_settings))
                                }
                            }
                        }
                    }
                }

                // What only the person can change stands on top. The search says what it finds below the sensors of this phone,
                // so they stay where they are when it does.
                val onTop = guide == NearbyGuide.NOT_ALLOWED || guide == NearbyGuide.BLUETOOTH_OFF
                val guideItem = {
                    guide?.let {
                        item(key = "guide") {
                            if (it.onlySearch && added.isNotEmpty()) NearbyGuideLine(it) else NearbyGuideCard(it, platform.turnsBluetoothOn, onBluetooth = scan)
                        }
                    }
                }
                if (onTop) guideItem()

                if (added.isNotEmpty()) {
                    item(key = "known-header") { Eyebrow(stringResource(Res.string.scan_known), heading = true) }
                    items(added, key = { "k:" + it.id }) { sensor ->
                        OwnSensorCard(
                            row = sensor.row,
                            level = level,
                            onClick = { openThing(sensor.id, sensor.row.name, bluetooth, onAction) },
                            onSetup = { onAction(DevicesAction.FinishSetup(sensor.id)) },
                            link = sensor.link,
                        )
                    }
                }

                // Several sensors, one pass over all of them, Wi-Fi first, then Bluetooth, one link per thing.
                if (state.showCollectAll) {
                    item(key = "collect") {
                        CollectAllRow(
                            count = list.syncCount,
                            known = list.knownCount,
                            running = state.collecting,
                            inBackground = platform.collectInBackground,
                            onClick = {
                                // Bluetooth steps need the permission. Declining still runs the Wi-Fi steps.
                                bluetooth.run(onDeclined = { onAction(DevicesAction.CollectAll) }) { onAction(DevicesAction.CollectAll) }
                            },
                        )
                    }
                }

                if (!onTop) guideItem()
                if (notAdded.isNotEmpty()) {
                    item(key = "nearby-header") {
                        Spacer(Modifier.height(8.dp))
                        Eyebrow(stringResource(Res.string.scan_nearby), heading = true)
                    }
                    items(notAdded, key = { "n:" + it.id }) { sensor ->
                        NearbyRow(sensor.row, level, onClick = { onAction(DevicesAction.Add(sensor.id, sensor.row.name)) }, link = sensor.link)
                    }
                }

                if (list.wifiOnly.isNotEmpty()) {
                    item(key = "wifi-header") {
                        Spacer(Modifier.height(8.dp))
                        Eyebrow(stringResource(Res.string.devices_on_wifi), heading = true)
                    }
                    items(list.wifiOnly, key = { "w:" + it.name }) { sensor -> WifiOnlyRow(sensor, level) }
                }
            }
        }
    }
}

/** Test tag of the Scan button. */
internal const val SCAN_BUTTON_TAG = "devices-scan"

/** Test tag of the button that leads to a new sensor below the screen. */
internal const val NEW_BUTTON_TAG = "devices-new"

/** The last entry with its upper half in sight above the buttons. */
private fun LazyListState.lastSeen(): Int {
    val end = layoutInfo.viewportEndOffset - layoutInfo.afterContentPadding
    return layoutInfo.visibleItemsInfo.lastOrNull { it.offset + it.size / 2 <= end }?.index ?: -1
}

/**
 * Opens a thing from My devices. It never asks for Bluetooth, so a Deny is never asked again on
 * the next tap (#147). The thing opens on the phone archive and connects only over a link that is
 * ready now, Bluetooth when it is allowed and on, else Wi-Fi when the platform has one. Reconnect in
 * the thing header is the tap that asks for Bluetooth.
 */
internal fun openThing(id: String, name: String?, bluetooth: RuntimeAccess, onAction: (DevicesAction) -> Unit) {
    onAction(DevicesAction.Open(id, name, connect = bluetooth.ready))
}

/** Syncs [count] of the [known] sensors. It keeps the height of the words for all of them, so a sensor that connects moves no row below. */
@Composable
private fun CollectAllRow(count: Int, known: Int, running: Boolean, inBackground: Boolean, onClick: () -> Unit) {
    val title = pluralStringResource(Res.plurals.scan_collect_all, count, count)
    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        FilledTonalButton(
            onClick = onClick,
            enabled = !running,
            shape = FloatingControl.SmallShape,
            modifier = Modifier.weight(1f),
        ) {
            Icon(AppIcons.CloudSync, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Box(contentAlignment = Alignment.Center) {
                Text(pluralStringResource(Res.plurals.scan_collect_all, known, known), Modifier.alpha(0f).clearAndSetSemantics {})
                // Polite, so the switch to "Syncing" is read out after the tap.
                Text(
                    if (running) stringResource(Res.string.scan_collect_running) else title,
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
        InfoButton(
            InfoContent(
                title,
                stringResource(Res.string.info_collect_body),
                stringResource(if (inBackground) Res.string.info_collect_background else Res.string.info_collect_foreground),
            ),
        )
    }
}
