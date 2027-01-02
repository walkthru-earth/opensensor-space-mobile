package space.opensensor.setup

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import space.opensensor.data.sync.PlanStepKind
import space.opensensor.data.sync.SetupPlan
import space.opensensor.designsystem.AppIcons
import space.opensensor.designsystem.BodyText
import space.opensensor.designsystem.BrandCard
import space.opensensor.designsystem.CardGap
import space.opensensor.designsystem.CardHeader
import space.opensensor.designsystem.FitText
import space.opensensor.designsystem.InfoContent
import space.opensensor.designsystem.InfoNote
import space.opensensor.designsystem.PillButton
import space.opensensor.designsystem.WarningNote
import space.opensensor.designsystem.pageSides
import space.opensensor.designsystem.preferredLanguage
import space.opensensor.device.DeviceConfigAction
import space.opensensor.device.DeviceConfigController
import space.opensensor.device.DeviceConfigEffects
import space.opensensor.device.DeviceConfigUiState
import space.opensensor.device.DeviceLocationForm
import space.opensensor.device.DeviceLocationResult
import space.opensensor.device.FirmwareGuideLink
import space.opensensor.device.FollowWifi
import space.opensensor.device.GenericFieldsForm
import space.opensensor.device.ReconnectOverBluetooth
import space.opensensor.device.WifiCard
import space.opensensor.device.canEditBoard
import space.opensensor.model.StepId
import space.opensensor.permissions.RuntimeAccess
import space.opensensor.setup.resources.Res
import space.opensensor.setup.resources.setup_ack_failed
import space.opensensor.setup.resources.setup_back
import space.opensensor.setup.resources.setup_done_body
import space.opensensor.setup.resources.setup_done_not_saving
import space.opensensor.setup.resources.setup_done_open
import space.opensensor.setup.resources.setup_done_title
import space.opensensor.setup.resources.setup_fail_bluetooth
import space.opensensor.setup.resources.setup_fail_pairing
import space.opensensor.setup.resources.setup_fail_unreachable
import space.opensensor.setup.resources.setup_fail_update
import space.opensensor.setup.resources.setup_later
import space.opensensor.setup.resources.setup_leave
import space.opensensor.setup.resources.setup_leave_body
import space.opensensor.setup.resources.setup_leave_body_again
import space.opensensor.setup.resources.setup_leave_body_settings
import space.opensensor.setup.resources.setup_leave_title
import space.opensensor.setup.resources.setup_left_more
import space.opensensor.setup.resources.setup_left_place
import space.opensensor.setup.resources.setup_left_place_wifi
import space.opensensor.setup.resources.setup_left_wifi
import space.opensensor.setup.resources.setup_location_needed
import space.opensensor.setup.resources.setup_location_why
import space.opensensor.setup.resources.setup_name_label
import space.opensensor.setup.resources.setup_next
import space.opensensor.setup.resources.setup_now_title
import space.opensensor.setup.resources.setup_pin_ready
import space.opensensor.setup.resources.setup_skip
import space.opensensor.setup.resources.setup_stay
import space.opensensor.setup.resources.setup_title
import space.opensensor.setup.resources.setup_unsupported
import space.opensensor.setup.resources.setup_waiting
import space.opensensor.setup.resources.setup_wifi_title
import space.opensensor.setup.resources.setup_without_wifi
import space.opensensor.strings.resources.action_go_on
import space.opensensor.strings.resources.action_try_again
import space.opensensor.strings.resources.device_screen_title
import space.opensensor.strings.resources.history_of
import space.opensensor.strings.resources.msg_pairing_timed_out
import space.opensensor.strings.resources.not_saving_yet
import space.opensensor.strings.resources.sensor_name_note
import space.opensensor.strings.resources.sensor_name_title
import space.opensensor.strings.resources.sensor_name_too_long
import space.opensensor.strings.resources.setting_not_saved
import space.opensensor.strings.resources.word_location
import space.opensensor.strings.resources.Res as SharedRes

/**
 * The setup wizard, full screen with no bottom bar. It walks the sensor's [SetupPlan], read from its
 * board template and its page 1 setup record by [config], the Device settings controller of the
 * picked sensor, so every page sends exactly what the settings cards send. [now] draws what the sensor at an address
 * measures, the card of its Station page, on the page before the first step. [bluetooth] is asked for
 * only from Try again. [onConfigAction] runs a card action the way the platform's Device settings
 * does. Setup never asks for local network. Next and Skip set the step's bit in the device's setup
 * record through [DeviceConfigController.ackSetup], and the page moves on only once the board kept it.
 */
@Composable
fun SetupScreen(
    controller: SetupController,
    config: DeviceConfigController?,
    bluetooth: RuntimeAccess?,
    onConfigAction: (DeviceConfigAction) -> Unit,
    onClose: () -> Unit,
    onOpenSensor: (String) -> Unit,
    modifier: Modifier = Modifier,
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
    now: @Composable (String) -> Unit = {},
) {
    val s by controller.state.collectAsState()
    val latestOnClose by rememberUpdatedState(onClose)
    val latestOnOpenSensor by rememberUpdatedState(onOpenSensor)
    LaunchedEffect(s.closed) {
        if (!s.closed) return@LaunchedEffect
        s.selected?.takeIf { s.toSensor }?.let { latestOnOpenSensor(it.id) } ?: latestOnClose()
    }
    val ack: suspend (Collection<StepId>) -> Boolean = { ids ->
        // The Wi-Fi page looks for networks and reads the state of a join by itself, so a tap can meet a short command.
        withTimeoutOrNull(FREE_MS) { config?.state?.first { !it.ready || !it.snapshot.busy } }
        config?.ackSetup(ids) ?: false
    }
    val leave = { controller.leave(ack) { SetupForms.of(config?.state?.value) } }
    // System back, the Android gesture or the iOS edge swipe, does what the toolbar arrow does. After
    // pairing it asks before leaving. It wins over the shell's NavDisplay, the newest handler runs first.
    NavigationBackHandler(
        state = rememberNavigationEventState(NavigationEventInfo.None),
        isBackEnabled = !s.closed,
        onBackCompleted = leave,
    )
    // The snackbar's Bluetooth reconnect goes through the platform route too, which asks for Bluetooth.
    if (config != null) DeviceConfigEffects(config, snackbar) { onConfigAction(DeviceConfigAction.ReconnectOverBluetooth) }
    if (config != null && s.step?.id == StepId.WIFI) FollowWifi(config)
    val configState = config?.state?.collectAsState()?.value
    // The plan follows the board's confirmed page 1 and its template, never an unsaved draft. Page 1
    // can be read before pairing ends, so pairing hands the plan over again.
    val plan = configState?.setupPlan
    LaunchedEffect(plan, s.paired) { controller.onPlan(plan) }
    // Without its template a board gets no setup record, and then it goes on saving nothing. The last page says which it is.
    val saves = (plan ?: s.plan)?.boardSetUp == true
    if (s.askClose) {
        AlertDialog(
            onDismissRequest = controller::dismissClose,
            title = { Text(stringResource(Res.string.setup_leave_title)) },
            text = { BodyText(stringResource(leaveText(s.plan))) },
            confirmButton = { TextButton(onClick = { controller.finish() }) { Text(stringResource(Res.string.setup_leave)) } },
            dismissButton = { TextButton(onClick = controller::dismissClose) { Text(stringResource(Res.string.setup_stay)) } },
        )
    }
    Scaffold(
        // The page ends above the keyboard, so the field in use scrolls into sight.
        modifier = modifier.imePadding(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                navigationIcon = {
                    IconButton(onClick = leave) {
                        Icon(AppIcons.ArrowBack, contentDescription = stringResource(Res.string.setup_back))
                    }
                },
                title = {
                    FitText(pageTitle(s, saves), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                },
            )
        },
        bottomBar = { SetupNav(s, configState, controller, config, ack) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            // Both bars are solid, so the list ends at them. Behind one, the field in use would count as seen and stay hidden.
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = pageSides(), end = pageSides(), top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(CardGap),
        ) {
            when (val page = s.page) {
                SetupPage.Connect -> item(key = "connect") { ConnectCard(s, controller, bluetooth) }
                SetupPage.Loading -> item(key = "loading") { LoadingCard(configState, onConfigAction) }
                SetupPage.Air -> {
                    item(key = "now") { s.selected?.let { now(it.id) } }
                    item(key = "left") { BodyText(stringResource(leftText(s.left))) }
                }
                is SetupPage.Step -> {
                    s.place?.takeIf { it.second > 1 }?.let { (at, all) ->
                        item(key = "place") {
                            Text(stringResource(SharedRes.string.history_of, at, all), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    stepItems(page.id, s, configState, onConfigAction)
                }
                SetupPage.Done -> {
                    item(key = "done") { BodyText(stringResource(if (saves) Res.string.setup_done_body else Res.string.setup_done_not_saving)) }
                    item(key = "name") { NameCard(s, controller) }
                }
            }
        }
    }
}

/** A board step's template label in the app language, else the page's own title. */
@Composable
private fun pageTitle(s: SetupUiState, saves: Boolean): String = s.title(preferredLanguage()) ?: stringResource(pageTitleRes(s, saves))

private fun pageTitleRes(s: SetupUiState, saves: Boolean): StringResource = when (val page = s.page) {
    SetupPage.Connect, SetupPage.Loading -> Res.string.setup_title
    SetupPage.Air -> Res.string.setup_now_title
    SetupPage.Done -> if (saves) Res.string.setup_done_title else SharedRes.string.not_saving_yet
    is SetupPage.Step -> when {
        s.step?.kind == PlanStepKind.UNSUPPORTED -> Res.string.setup_title
        s.step?.kind == PlanStepKind.GENERIC -> SharedRes.string.device_screen_title
        else -> when (page.id) {
            StepId.LOCATION, StepId.MOBILITY -> SharedRes.string.word_location
            StepId.WIFI -> Res.string.setup_wifi_title
            else -> Res.string.setup_title
        }
    }
}

/** The page of one plan step, the same card or form Device settings shows for it. */
private fun LazyListScope.stepItems(
    id: StepId,
    s: SetupUiState,
    config: DeviceConfigUiState?,
    onConfigAction: (DeviceConfigAction) -> Unit,
) {
    val step = s.step
    when {
        step?.kind == PlanStepKind.UNSUPPORTED -> item(key = "unsupported") { WarningNote(stringResource(Res.string.setup_unsupported)) }
        step?.kind == PlanStepKind.GENERIC -> configItem(config) { state -> GenericFieldsForm(state, step.fields, onConfigAction) }
        s.drawsAreaMap -> {
            configItem(config) { state -> DeviceLocationForm(state, onConfigAction) }
            val unsaved = config?.location?.unsaved == true
            val missing = step?.required == true && !step.satisfied
            if (unsaved || missing) item(key = "location-needed") { InfoNote(stringResource(if (missing) Res.string.setup_location_why else Res.string.setup_location_needed)) }
        }
        id == StepId.WIFI -> readyItem(config) { state -> WifiForm(state, onConfigAction) }
        // A catalog step this screen draws nothing for. Next still sets its bit.
        else -> Unit
    }
}

/**
 * Pairing done, the plan not read yet. Page 1 is read once the link is ready. When that read failed
 * it offers a new one, which sends nothing to the board.
 */
@Composable
private fun LoadingCard(config: DeviceConfigUiState?, onConfigAction: (DeviceConfigAction) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        InfoNote(stringResource(Res.string.setup_waiting))
        if (config?.location?.result == DeviceLocationResult.FAILED && config.location.working.not()) {
            TextButton(onClick = { onConfigAction(DeviceConfigAction.Refresh) }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(SharedRes.string.action_try_again))
            }
        }
    }
}

/**
 * The sensor tapped on My devices while it pairs, and why it did not when that failed. Try again asks for
 * Bluetooth when it was taken away since, the same FIND_SENSORS trigger as on My devices.
 */
@Composable
private fun ConnectCard(s: SetupUiState, controller: SetupController, bluetooth: RuntimeAccess?) {
    BrandCard {
        FitText(s.sensorName ?: s.selected?.id.orEmpty(), style = MaterialTheme.typography.headlineSmall)
        val failure = s.failure
        if (failure == null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                BodyText(stringResource(Res.string.setup_waiting), Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite })
            }
        } else {
            Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) { WarningNote(stringResource(failureText(failure))) }
            if (failure == SetupFailure.UPDATE_FIRMWARE) FirmwareGuideLink()
        }
        // Before the pairing, as its window covers the page and closes by itself. A failure before any pairing needs no PIN.
        if (failure == null || failure == SetupFailure.PAIRING || failure == SetupFailure.UNREACHABLE) BodyText(stringResource(Res.string.setup_pin_ready))
        if (failure != null) {
            PillButton(
                stringResource(SharedRes.string.action_try_again),
                onClick = { if (bluetooth == null) controller.retry() else bluetooth.run { controller.retry() } },
            )
        }
    }
}

/** Why the sensor saves nothing yet. It names the two steps of most boards, and no step that is not [left]. */
internal fun leftText(left: List<StepId>): StringResource = when (left.toSet()) {
    setOf(StepId.LOCATION, StepId.WIFI) -> Res.string.setup_left_place_wifi
    setOf(StepId.LOCATION) -> Res.string.setup_left_place
    setOf(StepId.WIFI) -> Res.string.setup_left_wifi
    else -> Res.string.setup_left_more
}

/**
 * What is left after Leave. A board that has what it needs asks for no setup, so a tap on it opens its page
 * and the steps left are in Device settings. Before its page 1 is read nothing is known to be left.
 */
internal fun leaveText(plan: SetupPlan?): StringResource = when (plan?.boardSetUp) {
    null -> Res.string.setup_leave_body
    true -> Res.string.setup_leave_body_settings
    false -> Res.string.setup_leave_body_again
}

private fun failureText(failure: SetupFailure): StringResource = when (failure) {
    SetupFailure.UPDATE_FIRMWARE -> Res.string.setup_fail_update
    SetupFailure.PAIRING -> Res.string.setup_fail_pairing
    SetupFailure.PAIRING_TIME -> SharedRes.string.msg_pairing_timed_out
    SetupFailure.UNREACHABLE -> Res.string.setup_fail_unreachable
    SetupFailure.BLUETOOTH -> Res.string.setup_fail_bluetooth
}

/** The one field of the last page. The name stays on the phone. */
@Composable
private fun NameCard(s: SetupUiState, controller: SetupController) {
    val title = stringResource(SharedRes.string.sensor_name_title)
    BrandCard {
        CardHeader(title, info = InfoContent(title, stringResource(SharedRes.string.sensor_name_note)))
        OutlinedTextField(
            value = s.nickname,
            onValueChange = controller::setNickname,
            label = { Text(stringResource(Res.string.setup_name_label)) },
            placeholder = s.sensorName?.let { name -> { Text(name) } },
            singleLine = true,
            isError = !s.nicknameValid,
            supportingText = if (s.nicknameValid) {
                null
            } else {
                (
                    {
                        Text(stringResource(SharedRes.string.sensor_name_too_long), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    }
                    )
            },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** A form that needs the sensor's config. Until the link is ready it says so. */
private fun LazyListScope.configItem(state: DeviceConfigUiState?, content: @Composable (DeviceConfigUiState) -> Unit) {
    readyItem(state) { ready -> BrandCard { content(ready) } }
}

/** A card that draws its own frame, once the link is ready. */
private fun LazyListScope.readyItem(state: DeviceConfigUiState?, content: @Composable (DeviceConfigUiState) -> Unit) {
    item(key = "config") {
        if (state == null || !state.ready) InfoNote(stringResource(Res.string.setup_waiting)) else content(state)
    }
}

/**
 * Join over Bluetooth, the same card as Device settings, which looks for networks by itself here. Wi-Fi sync stays on by itself. A setup
 * whose link runs on Wi-Fi gets a way back to Bluetooth, since the passphrase goes over Bluetooth only.
 */
@Composable
private fun WifiForm(state: DeviceConfigUiState, onAction: (DeviceConfigAction) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        WifiCard(
            state = state,
            onToggleWifi = { onAction(DeviceConfigAction.SetWifiOn(it)) },
            onScan = { onAction(DeviceConfigAction.ScanWifi) },
            onClearScan = { onAction(DeviceConfigAction.ClearWifiScan) },
            onJoin = { onAction(DeviceConfigAction.JoinWifi(it)) },
            onTyping = { onAction(DeviceConfigAction.WifiTyping(it)) },
            findsByItself = true,
        )
        ReconnectOverBluetooth(state, onReconnectBle = { onAction(DeviceConfigAction.ReconnectOverBluetooth) })
    }
}

/** How long Next and Skip wait for a command that runs, longer than a search for networks. */
private const val FREE_MS = 10_000L

/**
 * Back, Skip and Next. Later and Go on before the first step, and Open sensor on the last page. Next on a page with
 * unsaved values is the explicit save. A board step sends its declared keys, and the page moves on once the board
 * confirms them and keeps the step's bit. The location page is the exception. Only the area map's
 * Save sends an area, so the page holds while the drafted area or country is unsaved. Skip sends only
 * the bit, and is off while a save runs. A bit the sensor did not confirm says so above the buttons,
 * and Retry sends only the bit again. On the Wi-Fi page Next waits for the join and Skip says that it goes on
 * without Wi-Fi ([waitsForWifi]). Next and Retry ask [mayAdvance] before they send and [mayMoveOn]
 * before the page moves on. An unsupported required step offers Leave, setup stays pending until the
 * app is updated.
 */
@Composable
private fun SetupNav(
    s: SetupUiState,
    config: DeviceConfigUiState?,
    controller: SetupController,
    device: DeviceConfigController?,
    ack: suspend (Collection<StepId>) -> Boolean,
) {
    if (s.page == SetupPage.Connect) return
    val step = s.step
    val boardFields = step?.takeIf { it.kind == PlanStepKind.GENERIC }?.fields.orEmpty()
    val savesBoard = config != null && config.board.changes(boardFields).isNotEmpty()
    val forms = SetupForms.of(config)
    val liveForms = { SetupForms.of(device?.state?.value) }
    val mayLeave = mayAdvance(s, forms)
    val needsWifi = waitsForWifi(s, forms)
    // A bar with its own ground, or the words of a long page show through Back, Skip and a Next that waits.
    Column(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).navigationBarsPadding().pageSides().padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (s.notSaved) {
            Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) { WarningNote(stringResource(SharedRes.string.setting_not_saved)) }
        }
        if (s.ackFailed) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }) {
                    WarningNote(stringResource(Res.string.setup_ack_failed))
                }
                TextButton(onClick = { controller.retryAck(ack, liveForms) }, enabled = mayLeave, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(SharedRes.string.action_try_again))
                }
            }
        }
        val buttons: @Composable RowScope.() -> Unit = buttons@{
            if (s.canGoBack) {
                TextButton(onClick = controller::back, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(Res.string.setup_back)) }
            }
            Spacer(Modifier.weight(1f))
            if (s.page == SetupPage.Air) {
                TextButton(onClick = controller::later, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(Res.string.setup_later)) }
                PillButton(stringResource(SharedRes.string.action_go_on), onClick = controller::goOn)
                return@buttons
            }
            if (step?.skippable == true) {
                TextButton(onClick = { controller.skip(ack, liveForms) }, enabled = s.canSkip && !forms.working, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(if (needsWifi) Res.string.setup_without_wifi else Res.string.setup_skip))
                }
            }
            if (step?.kind == PlanStepKind.UNSUPPORTED) {
                PillButton(stringResource(Res.string.setup_leave), onClick = { controller.finish() })
                return@buttons
            }
            PillButton(
                stringResource(if (s.page == SetupPage.Done) Res.string.setup_done_open else Res.string.setup_next),
                onClick = {
                    if (savesBoard) {
                        controller.next(save = { device?.saveBoardAndWait(boardFields) == true }, ack = ack, forms = liveForms)
                    } else {
                        controller.next(ack = ack, forms = liveForms)
                    }
                },
                // Next also sends, so it waits for the link and for a form it saves to be savable.
                enabled = mayLeave && !needsWifi && config?.snapshot?.busy != true && (!savesBoard || config?.canEditBoard == true),
            )
        }
        // "Go on without Wi-Fi" leaves no room for Next on a small phone, so Next takes the next line there. The other pages
        // keep one line, as a field above the keyboard needs the height.
        if (needsWifi) {
            FlowRow(Modifier.fillMaxWidth(), itemVerticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) { buttons() }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), content = buttons)
        }
    }
}
