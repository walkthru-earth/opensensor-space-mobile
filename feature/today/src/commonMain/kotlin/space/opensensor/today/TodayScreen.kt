package space.opensensor.today

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import org.jetbrains.compose.resources.stringResource
import space.opensensor.data.history.Metrics
import space.opensensor.designsystem.AppIcons
import space.opensensor.designsystem.BodyText
import space.opensensor.designsystem.CardGap
import space.opensensor.designsystem.ConnectionBanner
import space.opensensor.designsystem.FitText
import space.opensensor.designsystem.GpsLine
import space.opensensor.designsystem.MonoFamily
import space.opensensor.designsystem.ReconnectAction
import space.opensensor.designsystem.ThingTopBar
import space.opensensor.designsystem.headingSemantics
import space.opensensor.designsystem.pageSides
import space.opensensor.strings.load
import space.opensensor.strings.resources.action_back
import space.opensensor.strings.resources.action_cancel
import space.opensensor.strings.resources.action_reconnect
import space.opensensor.strings.resources.device_screen_title
import space.opensensor.strings.resources.device_unnamed
import space.opensensor.strings.resources.nav_disconnect
import space.opensensor.strings.text
import space.opensensor.today.resources.Res
import space.opensensor.today.resources.flush
import space.opensensor.today.resources.flush_button
import space.opensensor.today.resources.flush_confirm
import space.opensensor.today.resources.today_forget
import space.opensensor.today.resources.today_forget_body
import space.opensensor.today.resources.today_forget_bond_ios
import space.opensensor.today.resources.today_forget_button
import space.opensensor.today.resources.today_forget_goes_on
import space.opensensor.today.resources.today_forget_title
import space.opensensor.today.resources.today_forget_unnamed
import space.opensensor.today.resources.today_more
import space.opensensor.today.resources.today_thing_short
import space.opensensor.units.UnitFormatter
import space.opensensor.strings.resources.Res as SharedRes

/**
 * What Today hands back to its platform: navigation, and the two actions that may need an OS
 * permission first. The platform asks for Bluetooth before [Reconnect] and for notifications before
 * [SmartSync], then calls [TodayController.reconnect] or [TodayController.smartSync]. [Disconnect]
 * and [Forget] are the platform's to run because they also leave the screen.
 */
sealed interface TodayAction {
    data object OpenHistory : TodayAction
    data object OpenFiles : TodayAction
    data object OpenDevice : TodayAction

    /** Device settings at the Cloud upload card. */
    data object OpenUpload : TodayAction
    data object OpenDebug : TodayAction

    /** The sensor saves nothing until its setup is done. The wizard goes on with the steps left. */
    data object FinishSetup : TodayAction

    /** The back arrow. It leaves the Station page for My devices and keeps the link. */
    data object OpenDevices : TodayAction

    data object OpenBluetoothSettings : TodayAction
    data object Disconnect : TodayAction

    /** The user confirmed Forget. The platform forgets the sensor on this phone and leaves Today. */
    data object Forget : TodayAction
    data object Reconnect : TodayAction
    data object SmartSync : TodayAction

    /** Stops this phone's own run. A run that background work holds is never offered. */
    data object StopSync : TodayAction
}

/**
 * Today on both platforms. Collects the [controller], shows its confirmation dialogs and its
 * notices, and draws [TodayContent]. Finalize and Forget require confirmation. Device UTC is
 * automatic. [explainSystemBond] adds the iOS line that the system keeps the Bluetooth pairing.
 */
@Composable
fun TodayScreen(
    controller: TodayController,
    units: UnitFormatter,
    onAction: (TodayAction) -> Unit,
    modifier: Modifier = Modifier,
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
    explainSystemBond: Boolean = false,
) {
    val state by controller.state.collectAsState()
    val dialog by controller.dialog.collectAsState()

    LaunchedEffect(controller) {
        controller.notices.collect { notice -> snackbar.showSnackbar(notice.text().load()) }
    }

    // Page 1 is read for the GPS line only while this screen shows.
    LifecycleStartEffect(controller) {
        controller.show(true)
        onStopOrDispose { controller.show(false) }
    }

    TodayContent(
        state = state,
        units = units,
        snackbar = snackbar,
        modifier = modifier,
        onAction = onAction,
        onRequestFlush = controller::requestFlush,
        onRequestForget = controller::requestForget,
    )

    dialog?.let { open ->
        TodayDialogs(
            open,
            name = state.shownName,
            explainSystemBond = explainSystemBond,
            onConfirm = {
                controller.confirm()
                if (open == TodayDialog.Forget) onAction(TodayAction.Forget)
            },
            onDismiss = controller::dismiss,
        )
    }
}

/** What the sensor of [controller] measures now, the first card of its Station page, for a page that shows nothing else of it. */
@Composable
fun NowCard(controller: TodayController, units: UnitFormatter, modifier: Modifier = Modifier) {
    val state by controller.state.collectAsState()
    CompositionLocalProvider(LocalTodayUnits provides units) { state.presenter.Hero(state, modifier) }
}

/**
 * The open confirmation, one at a time. Cancel and Not now send nothing. Titles are screen reader
 * headings, `heading = true` on [BodyText] only sets title line breaking.
 */
@Composable
internal fun TodayDialogs(
    dialog: TodayDialog,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    name: String? = null,
    explainSystemBond: Boolean = false,
) {
    when (dialog) {
        TodayDialog.Flush -> AlertDialog(
            onDismissRequest = onDismiss,
            icon = { Icon(AppIcons.Storage, contentDescription = null) },
            title = { BodyText(stringResource(Res.string.flush), modifier = Modifier.headingSemantics(), heading = true) },
            text = { BodyText(stringResource(Res.string.flush_confirm)) },
            confirmButton = { TextButton(onClick = onConfirm) { FitText(stringResource(Res.string.flush_button)) } },
            dismissButton = { TextButton(onClick = onDismiss) { FitText(stringResource(SharedRes.string.action_cancel)) } },
        )
        TodayDialog.Forget -> AlertDialog(
            onDismissRequest = onDismiss,
            title = {
                BodyText(
                    stringResource(Res.string.today_forget_title, name ?: stringResource(Res.string.today_forget_unnamed)),
                    modifier = Modifier.headingSemantics(),
                    heading = true,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    BodyText(stringResource(Res.string.today_forget_body))
                    BodyText(stringResource(Res.string.today_forget_goes_on))
                    if (explainSystemBond) BodyText(stringResource(Res.string.today_forget_bond_ios))
                }
            },
            confirmButton = { TextButton(onClick = onConfirm) { FitText(stringResource(Res.string.today_forget_button)) } },
            dismissButton = { TextButton(onClick = onDismiss) { FitText(stringResource(SharedRes.string.action_cancel)) } },
        )
    }
}

/** More options in the thing header. Forget lives here, on the sensor's own page (#117). */
@Composable
private fun MoreMenu(onForget: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(AppIcons.MoreVert, contentDescription = stringResource(Res.string.today_more)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(Res.string.today_forget)) },
                onClick = {
                    open = false
                    onForget()
                },
            )
        }
    }
}

/**
 * Today, stateless. Simple shows the hero reading, today so far, the sync state in words with one
 * primary action, and the clock. Detailed adds the other measurements, board, storage, batch
 * estimate and the device card. Developer adds identifiers and link internals. The card list is
 * [todayCards], the same on both platforms.
 */
@Composable
fun TodayContent(
    state: TodayUiState,
    units: UnitFormatter,
    onAction: (TodayAction) -> Unit,
    onRequestFlush: () -> Unit,
    modifier: Modifier = Modifier,
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
    onRequestForget: () -> Unit = {},
) {
    val snapshot = state.snapshot
    val level = state.level
    val capabilities = state.capabilities
    val reading = state.reading
    val receivedAt = snapshot.liveAtEpochMs
    // Hoisted so the scroll position belongs to the screen. A clock refresh must never reset it.
    val listState = rememberLazyListState()

    CompositionLocalProvider(LocalTodayUnits provides units) {
        Scaffold(
            modifier = modifier,
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                // The Station page is the hub of one sensor. History, Files, Device settings and Debug
                // are plain pushes over it, so Back always returns here. There is no section tab row.
                ThingTopBar(
                    onBack = { onAction(TodayAction.OpenDevices) },
                    backLabel = stringResource(SharedRes.string.action_back),
                    title = {
                        // The device name titles the page (TalkBack headings list, VoiceOver rotor).
                        // Fits to one line, then wraps only between words, so "OS-7500" never splits (#143).
                        FitText(
                            state.shownName ?: stringResource(SharedRes.string.device_unnamed),
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.headingSemantics(),
                        )
                    },
                    // The pipe is a detail. Simple never names Bluetooth or Wi-Fi.
                    transport = snapshot.transport.takeIf { level.detailed },
                    subtitle = {
                        // The name on the sensor's own screen and in the Bluetooth list of the phone.
                        snapshot.name?.takeIf { it != state.shownName }?.let {
                            FitText(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (level.developer) {
                            snapshot.info?.thing?.let {
                                FitText(
                                    stringResource(Res.string.today_thing_short, it.take(8)),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = MonoFamily,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(onClick = { onAction(TodayAction.OpenDevice) }) { Icon(AppIcons.Settings, contentDescription = stringResource(SharedRes.string.device_screen_title)) }
                        // Reconnect and Disconnect live only here, in the thing header.
                        if (snapshot.thing.offersReconnect) {
                            ReconnectAction(stringResource(SharedRes.string.action_reconnect), onClick = { onAction(TodayAction.Reconnect) })
                        } else {
                            IconButton(onClick = { onAction(TodayAction.Disconnect) }) { Icon(AppIcons.LinkOff, contentDescription = stringResource(SharedRes.string.nav_disconnect)) }
                        }
                        MoreMenu(onForget = onRequestForget)
                    },
                )
            },
            snackbarHost = { SnackbarHost(snackbar) },
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
                // The banner lives outside the list, so no list index shifts when it comes and goes.
                val thing = snapshot.thing
                // The hero says already that nothing is connected. A link that failed still says why.
                val saidAway = state.showsKept && state.notConnected
                if (thing.showsBanner && !saidAway) {
                    Box(Modifier.pageSides().padding(vertical = 4.dp)) {
                        ConnectionBanner(
                            snapshot.connection,
                            reconnecting = snapshot.reconnecting,
                            technical = level.developer,
                            pairingRepair = snapshot.needsPairingRepair,
                            onOpenBluetoothSettings = { onAction(TodayAction.OpenBluetoothSettings) },
                            heldInBackground = thing.heldInBackground,
                        )
                    }
                }
                // The sensor's own notice (STATUS `nt`), the one its screen shows, at every level.
                state.notice?.let { notice ->
                    Box(Modifier.pageSides().padding(vertical = 4.dp)) {
                        NoticeBanner(notice, onOpenUpload = { onAction(TodayAction.OpenUpload) }, onFinishSetup = { onAction(TodayAction.FinishSetup) })
                    }
                }
                // A fixed sensor stands at the area its owner chose, so only a moving one is told what to do.
                state.gps?.let { GpsLine(it, Modifier.pageSides().padding(vertical = 4.dp), hint = it.moving) }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = pageSides(), end = pageSides(), top = 8.dp, bottom = padding.calculateBottomPadding() + 24.dp),
                    verticalArrangement = Arrangement.spacedBy(CardGap),
                ) {
                    state.cards.forEach { card ->
                        item(key = card.key) {
                            when (card) {
                                // The number leads to the day it is from. The card below says so in words.
                                TodayCard.NOW -> Box(Modifier.opensHistory(onAction)) {
                                    val kept = state.kept?.takeIf { state.showsKept }
                                    if (kept != null) KeptReadingCard(kept, state.notConnected, level) else state.presenter.Hero(state, Modifier)
                                }
                                TodayCard.TODAY_SO_FAR -> TodaySoFarCard(
                                    modifier = Modifier.opensHistory(onAction),
                                    today = snapshot.todaySoFar,
                                    clockMissing = snapshot.status?.utcSynced == false,
                                    level = level,
                                    onHistory = { onAction(TodayAction.OpenHistory) },
                                )
                                TodayCard.ENVIRONMENT -> EnvironmentCard(state.liveSupport, capabilities, reading, receivedAt, hero = false)
                                TodayCard.SMART_SYNC -> SmartSyncCard(
                                    sync = snapshot.sync,
                                    archive = snapshot.archive,
                                    enabled = snapshot.thing.canCommand,
                                    level = level,
                                    onSync = { onAction(TodayAction.SmartSync) },
                                    onStop = { onAction(TodayAction.StopSync) }.takeIf { snapshot.sync.running && !snapshot.heldInBackground },
                                    listing = snapshot.listing,
                                    newFiles = snapshot.newFiles,
                                    away = state.away,
                                    listedAtMs = snapshot.listedAtMs,
                                )
                                TodayCard.CLOCK -> ClockCard(status = snapshot.status, live = reading)
                                TodayCard.READINGS -> ReadingsCard(reading, receivedAt, level)
                                TodayCard.PARTICLES -> ParticlesCard(reading)
                                TodayCard.METRICS -> MetricsCard(state)
                                TodayCard.SENSORS -> OtherSensorsCard(state)
                                TodayCard.BOARD -> BoardCard(
                                    support = state.liveSupport,
                                    live = reading,
                                    capabilities = capabilities,
                                    power = state.power,
                                    showTemperature = state.presenter.boardTemperature(state),
                                    level = level,
                                )
                                TodayCard.STORAGE -> StorageCard(
                                    status = snapshot.status,
                                    receivedAtEpochMs = snapshot.statusAtEpochMs,
                                    level = level,
                                    enabled = snapshot.thing.canCommand,
                                    onFlush = onRequestFlush,
                                )
                                TodayCard.DEVICE_INFO -> DeviceInfoCard(
                                    name = snapshot.name,
                                    info = snapshot.info,
                                    connection = snapshot.connection,
                                    transport = snapshot.transport,
                                    level = level,
                                    pairingRepair = snapshot.needsPairingRepair,
                                    leftOut = state.capabilities.thing?.template?.let { remember(it) { Metrics.leftOut(it) } },
                                )
                            }
                        }
                    }
                    // History and Files read the phone archive, so they need no link. Debug joins them at Developer.
                    item(key = STATION_LINKS_KEY) { StationLinksCard(level, onAction, away = snapshot.thing.offersReconnect) }
                }
            }
        }
    }
}

/** The whole card opens History. A screen reader has the row below it instead, so the card stays one text after the other. */
private fun Modifier.opensHistory(onAction: (TodayAction) -> Unit): Modifier =
    pointerInput(onAction) { detectTapGestures { onAction(TodayAction.OpenHistory) } }

/** The list key of the rows at the end of the Station page, after every [TodayCard]. */
internal const val STATION_LINKS_KEY = "station_links"
