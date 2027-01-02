package space.opensensor.device

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import space.opensensor.data.DeviceMessage
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.protocol.CaChange
import space.opensensor.data.protocol.ConfigProblem
import space.opensensor.data.protocol.ThingMobility
import space.opensensor.data.protocol.UploadField
import space.opensensor.data.protocol.UploadTarget
import space.opensensor.data.sync.PlanField
import space.opensensor.designsystem.AppIcons
import space.opensensor.designsystem.CardGap
import space.opensensor.designsystem.ConnectionBanner
import space.opensensor.designsystem.ThingTopBar
import space.opensensor.designsystem.headingSemantics
import space.opensensor.designsystem.pageSides
import space.opensensor.designsystem.preferredLanguage
import space.opensensor.device.resources.Res
import space.opensensor.device.resources.board_action_button
import space.opensensor.device.resources.board_action_confirm
import space.opensensor.device.resources.bonds_confirm
import space.opensensor.device.resources.bonds_forget
import space.opensensor.device.resources.bonds_forget_button
import space.opensensor.device.resources.config_problem_field
import space.opensensor.device.resources.config_problem_line_break
import space.opensensor.device.resources.config_problem_pin
import space.opensensor.device.resources.config_problem_psk_long
import space.opensensor.device.resources.config_problem_psk_short
import space.opensensor.device.resources.config_problem_site
import space.opensensor.device.resources.config_problem_ssid_empty
import space.opensensor.device.resources.config_problem_ssid_long
import space.opensensor.device.resources.device_back
import space.opensensor.device.resources.lan_reconnect_ble
import space.opensensor.device.resources.location_moving_no_gps_confirm
import space.opensensor.device.resources.location_moving_upload_button
import space.opensensor.device.resources.location_moving_upload_confirm
import space.opensensor.device.resources.location_moving_upload_title
import space.opensensor.device.resources.msg_board_action_sent
import space.opensensor.device.resources.msg_sensor_busy
import space.opensensor.device.resources.msg_sensor_failed
import space.opensensor.device.resources.msg_sensor_not_confirmed
import space.opensensor.device.resources.msg_sensor_saved
import space.opensensor.device.resources.msg_sticker_invalid
import space.opensensor.device.resources.msg_wifi_still_joining
import space.opensensor.device.resources.pairing_none_button
import space.opensensor.device.resources.pairing_none_confirm
import space.opensensor.device.resources.pairing_none_title
import space.opensensor.device.resources.reboot_button
import space.opensensor.device.resources.reboot_confirm
import space.opensensor.device.resources.reboot_title
import space.opensensor.device.resources.rotate_button
import space.opensensor.device.resources.rotate_confirm
import space.opensensor.device.resources.rotate_title
import space.opensensor.device.resources.upload_forget
import space.opensensor.device.resources.upload_forget_button
import space.opensensor.device.resources.upload_forget_confirm
import space.opensensor.device.resources.upload_forget_confirm_hosted
import space.opensensor.device.resources.upload_on_button
import space.opensensor.device.resources.upload_on_consent
import space.opensensor.device.resources.upload_on_consent_hosted
import space.opensensor.device.resources.upload_on_consent_moving
import space.opensensor.device.resources.upload_on_consent_moving_asked
import space.opensensor.device.resources.upload_retry
import space.opensensor.device.resources.upload_store_file_binds
import space.opensensor.device.resources.upload_store_test_binds
import space.opensensor.device.resources.upload_store_tests_note
import space.opensensor.device.resources.upload_test
import space.opensensor.device.resources.upload_test_hosted_button
import space.opensensor.device.resources.upload_test_hosted_confirm
import space.opensensor.device.resources.upload_test_unknown_confirm
import space.opensensor.device.resources.upload_unknown_place
import space.opensensor.model.SiteField
import space.opensensor.permissions.RuntimeAccess
import space.opensensor.strings.load
import space.opensensor.strings.resources.action_cancel
import space.opensensor.strings.resources.device_refresh
import space.opensensor.strings.resources.device_screen_title
import space.opensensor.strings.resources.nav_disconnect
import space.opensensor.strings.text
import space.opensensor.strings.resources.Res as SharedRes

/**
 * Everything the shared Device section can ask for. [DeviceConfigController.onAction] runs all of
 * them except the two that need the platform first: [RequestLanAccess] (the OS local network
 * prompt) and [ScanSticker] (a camera barcode scanner). Device changing ones open a confirmation in
 * the controller, nothing reaches the device from here directly.
 */
sealed interface DeviceConfigAction {
    data class LocationCountry(val country: String) : DeviceConfigAction
    data class LocationCell(val cell: String, val resolution: Int) : DeviceConfigAction
    data object SaveLocation : DeviceConfigAction
    data object ClearLocation : DeviceConfigAction

    /** Sends `thing.mobility` alone, then reads page 1 back. Only a tap on the other choice sends it. */
    data class SetMobility(val mobility: ThingMobility) : DeviceConfigAction

    /** Drafts one owner site value. Nothing is sent until [SaveSite]. */
    data class SiteValue(val field: SiteField, val value: String) : DeviceConfigAction

    /** Sends the changed site values in their own `SET_CONFIG`, then reads pages 5 and 6 back. */
    data object SaveSite : DeviceConfigAction

    /** Sends the drafted name that people see, and no other site value. */
    data object SavePublicName : DeviceConfigAction

    /** Reads the owner site again after a failed read. */
    data object RetrySite : DeviceConfigAction
    data object Refresh : DeviceConfigAction
    data class SavePairing(val choice: PairingChoice) : DeviceConfigAction
    data object RequestReboot : DeviceConfigAction
    data class SetWifiOn(val on: Boolean) : DeviceConfigAction
    data object ScanWifi : DeviceConfigAction
    data object ClearWifiScan : DeviceConfigAction

    /** The sheet for the password of a network opened or closed, see [WifiFollower]. */
    data class WifiTyping(val open: Boolean) : DeviceConfigAction

    /** Prints the network name only, [WifiJoin] redacts the passphrase. */
    data class JoinWifi(val join: WifiJoin) : DeviceConfigAction
    data object RequestLanAccess : DeviceConfigAction
    data class SetLanOn(val on: Boolean) : DeviceConfigAction
    data object FetchToken : DeviceConfigAction
    data object RequestRotateToken : DeviceConfigAction
    data object ReconnectOverBluetooth : DeviceConfigAction
    data object RequestForgetBonds : DeviceConfigAction
    data object ScanSticker : DeviceConfigAction

    /**
     * Starts one phone fix through [fix], after the platform granted the coarse permission. The
     * controller owns the job and its timeout, so the picker only draws [PhoneFixState].
     */
    data class Locate(val fix: suspend (resolution: Int) -> String?) : DeviceConfigAction

    /** Stops a running phone fix and forgets the last one. Closing the picker sends it too. */
    data object StopLocating : DeviceConfigAction

    /** The coarse location permission was declined, which reads as a failed fix. */
    data object LocationDeclined : DeviceConfigAction

    /** Drafts one declared board value. Nothing is sent until the caller saves. */
    data class BoardValue(val key: String, val value: String) : DeviceConfigAction

    /** Opens the confirmation of a declared board action. */
    data class BoardAction(val action: PlanField) : DeviceConfigAction

    /** Sends the changed values of one settings section, then reads page 7 back. */
    data class SaveBoard(val fields: List<PlanField>) : DeviceConfigAction
    data class SaveSensor(val sticker: String, val source: String) : DeviceConfigAction

    /** Reads the upload pages again after a failed read. */
    data object UploadRetryRead : DeviceConfigAction

    /** Opens a page behind the Cloud upload card, null goes back to the settings. */
    data class OpenUploadPage(val page: UploadPage?) : DeviceConfigAction

    /** A page behind the Cloud upload card came on the screen or left it ([FollowUpload]). */
    data class UploadShown(val shown: Boolean) : DeviceConfigAction

    /** Opens the page where the person says yes to a hosted place. [open] hands the link to the browser and keeps it nowhere. */
    class PlaceOpenPage(val language: PlaceLanguage, val open: (link: String) -> Boolean) : DeviceConfigAction

    /** Goes on with the place, with the key that is here or a request for one. */
    data object PlaceGoOn : DeviceConfigAction

    /** Opens the page with the notice for a sensor that moves, as [PlaceOpenPage] does. */
    class TripsOpenPage(val language: PlaceLanguage, val open: (link: String) -> Boolean) : DeviceConfigAction

    /** Asks from when on trips count. */
    data object TripsGoOn : DeviceConfigAction

    /** Sets the sensor to Moving, after that time. */
    data object TripsMove : DeviceConfigAction
    data object TripsLeave : DeviceConfigAction

    /** Shows the way to a place for a fixed sensor in place of the one to trips, and back. */
    data object TripsStayFixed : DeviceConfigAction
    data object PlaceBackToTrips : DeviceConfigAction

    /** The GPS line came on the screen or left it. */
    data class GpsShown(val shown: Boolean) : DeviceConfigAction

    /** Opens the upload target form. Nothing is sent until [UploadSave]. */
    data object UploadOpen : DeviceConfigAction
    data class UploadPresetChosen(val preset: UploadPreset) : DeviceConfigAction

    /** Which of the two stores of Walkthru.Earth the form and the button use. Nothing is sent. */
    data class StoreChosen(val place: HostedPlace) : DeviceConfigAction

    /** Drafts one non secret upload value as typed. */
    data class UploadValue(val field: UploadField, val value: String) : DeviceConfigAction
    data class UploadCa(val change: CaChange) : DeviceConfigAction

    /** Leaves the form, and discards a draft this phone left open on the board. */
    data object UploadClose : DeviceConfigAction

    /** Sends the target, the typed keys included. [UploadSecrets] prints no value. */
    data class UploadSave(val secrets: UploadSecrets) : DeviceConfigAction

    /** `up.on`. On opens the consent first. */
    data class UploadOn(val on: Boolean) : DeviceConfigAction

    /** Opens the confirmation of `up.forget`. */
    data object UploadForget : DeviceConfigAction
    data object UploadTest : DeviceConfigAction
    data object UploadRetry : DeviceConfigAction

    /** The person saw how many files the store refuses. Sends nothing. */
    data object UploadRefusedSeen : DeviceConfigAction

    /** Commits `up.create_only=off` after a test found the store refuses the header. */
    data object UploadCreateOnlyOff : DeviceConfigAction

    /** Leads to the detail the board needs for its Collection. Sends nothing. */
    data class FixCollection(val gap: CollectionGap) : DeviceConfigAction

    /** Opens the page *Give away*. Nothing is sent before its button and the yes to its one question. */
    data object GiveAwayOpen : DeviceConfigAction
    data object GiveAwayClose : DeviceConfigAction

    /** The button on that page. It only asks. */
    data object GiveAwayAsk : DeviceConfigAction
    data object GiveAwayDismiss : DeviceConfigAction

    /** The yes, after which the sensor is cleared. */
    data object GiveAwayConfirm : DeviceConfigAction
    data object GiveAwayAgain : DeviceConfigAction

    /** The list scrolled to the Site card, see [FollowPointer]. */
    data object PointerReached : DeviceConfigAction

    /** The field the owner was sent to took the focus. */
    data object PointerDone : DeviceConfigAction
}

/**
 * Runs one [action] through the controller. Returns false for [DeviceConfigAction.RequestLanAccess]
 * and [DeviceConfigAction.ScanSticker], which the platform handles itself.
 */
fun DeviceConfigController.onAction(action: DeviceConfigAction): Boolean {
    when (action) {
        is DeviceConfigAction.LocationCountry -> selectLocationCountry(action.country)
        is DeviceConfigAction.LocationCell -> acceptLocationCell(action.cell, action.resolution)
        DeviceConfigAction.SaveLocation -> saveLocation()
        DeviceConfigAction.ClearLocation -> clearLocation()
        is DeviceConfigAction.Locate -> locate(action.fix)
        DeviceConfigAction.StopLocating -> stopLocating()
        DeviceConfigAction.LocationDeclined -> locationDeclined()
        is DeviceConfigAction.SetMobility -> saveMobility(action.mobility)
        is DeviceConfigAction.SiteValue -> editSite(action.field, action.value)
        DeviceConfigAction.SaveSite -> saveSite()
        DeviceConfigAction.SavePublicName -> savePublicName()
        is DeviceConfigAction.OpenUploadPage -> openUploadPage(action.page)
        DeviceConfigAction.RetrySite -> retrySite()
        DeviceConfigAction.Refresh -> refresh()
        is DeviceConfigAction.SavePairing -> savePairing(action.choice)
        DeviceConfigAction.RequestReboot -> requestReboot()
        is DeviceConfigAction.SetWifiOn -> setWifiOn(action.on)
        DeviceConfigAction.ScanWifi -> scanWifi()
        DeviceConfigAction.ClearWifiScan -> clearWifiScan()
        is DeviceConfigAction.JoinWifi -> joinWifi(action.join)
        is DeviceConfigAction.WifiTyping -> typeWifi(action.open)
        is DeviceConfigAction.SetLanOn -> setLanOn(action.on)
        DeviceConfigAction.FetchToken -> fetchToken()
        DeviceConfigAction.RequestRotateToken -> requestRotateToken()
        DeviceConfigAction.ReconnectOverBluetooth -> reconnectOverBluetooth()
        DeviceConfigAction.RequestForgetBonds -> requestForgetBonds()
        is DeviceConfigAction.SaveSensor -> saveSensor(action.sticker, action.source)
        is DeviceConfigAction.BoardValue -> editBoard(action.key, action.value)
        is DeviceConfigAction.BoardAction -> requestBoardAction(action.action)
        is DeviceConfigAction.SaveBoard -> saveBoard(action.fields)
        DeviceConfigAction.UploadRetryRead -> retryUploadRead()
        is DeviceConfigAction.UploadShown -> showUpload(action.shown)
        is DeviceConfigAction.PlaceOpenPage -> openPlacePage(action.language, action.open)
        DeviceConfigAction.PlaceGoOn -> goOnWithPlace()
        is DeviceConfigAction.TripsOpenPage -> openTripsPage(action.language, action.open)
        DeviceConfigAction.TripsGoOn -> goOnWithTrips()
        DeviceConfigAction.TripsMove -> startTrips()
        DeviceConfigAction.TripsLeave -> leaveTrips()
        DeviceConfigAction.TripsStayFixed -> fixedInsteadOfTrips()
        DeviceConfigAction.PlaceBackToTrips -> backToTrips()
        is DeviceConfigAction.GpsShown -> showGps(action.shown)
        DeviceConfigAction.UploadOpen -> openUploadForm()
        is DeviceConfigAction.UploadPresetChosen -> chooseUploadPreset(action.preset)
        is DeviceConfigAction.StoreChosen -> chooseStore(action.place)
        is DeviceConfigAction.UploadValue -> editUpload(action.field, action.value)
        is DeviceConfigAction.UploadCa -> editUploadCa(action.change)
        DeviceConfigAction.UploadClose -> closeUploadForm()
        is DeviceConfigAction.UploadSave -> saveUpload(action.secrets)
        is DeviceConfigAction.UploadOn -> setUploadOn(action.on)
        DeviceConfigAction.UploadForget -> requestForgetUpload()
        DeviceConfigAction.UploadTest -> testUpload()
        DeviceConfigAction.UploadRetry -> retryUpload()
        DeviceConfigAction.UploadRefusedSeen -> confirmRefused()
        DeviceConfigAction.UploadCreateOnlyOff -> turnOffUploadCreateOnly()
        is DeviceConfigAction.FixCollection -> fixCollection(action.gap)
        DeviceConfigAction.GiveAwayOpen -> openGiveAway()
        DeviceConfigAction.GiveAwayClose -> closeGiveAway()
        DeviceConfigAction.GiveAwayAsk -> askGiveAway()
        DeviceConfigAction.GiveAwayDismiss -> dismissGiveAway()
        DeviceConfigAction.GiveAwayConfirm -> confirmGiveAway()
        DeviceConfigAction.GiveAwayAgain -> giveAwayAgain()
        DeviceConfigAction.PointerReached -> pointerReached()
        DeviceConfigAction.PointerDone -> pointerDone()
        DeviceConfigAction.RequestLanAccess, DeviceConfigAction.ScanSticker -> return false
    }
    return true
}

/**
 * The Device settings cards in the order the board template's `firmware.settings` lists them, see
 * [DeviceSection.of] for the level gates. A protocol v1 device gets one note instead. A board section
 * is a [GenericFieldsForm] of its declared keys with Save. [onScan] for the sensor sticker is offered
 * only when [canScan], manual entry still works.
 */
fun LazyListScope.deviceSettingsItems(
    state: DeviceConfigUiState,
    lanAccess: LanAccess,
    scan: StickerScan?,
    canScan: Boolean,
    onAction: (DeviceConfigAction) -> Unit,
) {
    val sections = state.sections.associateBy { it.key }
    for (key in deviceSettingsKeys(state)) {
        item(key = key) {
            when (val section = sections[key]) {
                null -> if (key == V1_CARD_KEY) ProtocolV1Card() else GiveAwayCard(onOpen = { onAction(DeviceConfigAction.GiveAwayOpen) })
                DeviceSection.Location -> DeviceLocationCard(state, onAction)
                DeviceSection.Wifi -> {
                    WifiCard(
                        state = state,
                        onToggleWifi = { onAction(DeviceConfigAction.SetWifiOn(it)) },
                        onScan = { onAction(DeviceConfigAction.ScanWifi) },
                        onClearScan = { onAction(DeviceConfigAction.ClearWifiScan) },
                        onJoin = { onAction(DeviceConfigAction.JoinWifi(it)) },
                        onTyping = { onAction(DeviceConfigAction.WifiTyping(it)) },
                    )
                }
                DeviceSection.Pairing -> {
                    PairingCard(
                        state,
                        onSave = { onAction(DeviceConfigAction.SavePairing(it)) },
                        onReboot = { onAction(DeviceConfigAction.RequestReboot) },
                    )
                }
                DeviceSection.Lan -> {
                    LanCard(
                        state = state,
                        access = lanAccess,
                        onRequestAccess = { onAction(DeviceConfigAction.RequestLanAccess) },
                        onToggleLan = { onAction(DeviceConfigAction.SetLanOn(it)) },
                        onFetchToken = { onAction(DeviceConfigAction.FetchToken) },
                        onRotateToken = { onAction(DeviceConfigAction.RequestRotateToken) },
                        onReconnectBle = { onAction(DeviceConfigAction.ReconnectOverBluetooth) },
                    )
                }
                DeviceSection.Bonds -> BondsCard(state, onForgetAll = { onAction(DeviceConfigAction.RequestForgetBonds) })
                DeviceSection.Sensor -> {
                    SensorIdentityCard(
                        state = state,
                        scan = scan,
                        onScan = if (canScan) ({ onAction(DeviceConfigAction.ScanSticker) }) else null,
                        onSave = { sticker, source -> onAction(DeviceConfigAction.SaveSensor(sticker, source)) },
                    )
                }
                is DeviceSection.Board -> BoardSettingsCard(state, section, onAction)
                DeviceSection.Upload -> UploadEntryCard(state, onAction)
            }
        }
    }
}

/** The keys of the cards that [deviceSettingsItems] draws, in their order. [cardIndex] finds a card by them. */
internal fun deviceSettingsKeys(state: DeviceConfigUiState): List<String> = when {
    state.isV2 -> state.sections.map { it.key } + GIVE_AWAY_CARD_KEY
    state.snapshot.info != null -> listOf(V1_CARD_KEY)
    else -> emptyList()
}

private const val V1_CARD_KEY = "v1"
private const val GIVE_AWAY_CARD_KEY = "giveaway"

private val DeviceSection.key: String
    get() = when (this) {
        DeviceSection.Location -> LOCATION_CARD_KEY
        DeviceSection.Wifi -> "wifi"
        DeviceSection.Pairing -> "pairing"
        DeviceSection.Lan -> "lan"
        DeviceSection.Bonds -> "bonds"
        DeviceSection.Sensor -> "sensor"
        is DeviceSection.Board -> "board-${id.id}"
        DeviceSection.Upload -> UPLOAD_CARD_KEY
    }

/** Keeps a page behind the Cloud upload card up to date while it is on the screen. In the background nothing is read. */
@Composable
internal fun FollowUpload(onAction: (DeviceConfigAction) -> Unit) {
    val latestOnAction by rememberUpdatedState(onAction)
    LifecycleStartEffect(Unit) {
        latestOnAction(DeviceConfigAction.UploadShown(true))
        onStopOrDispose { latestOnAction(DeviceConfigAction.UploadShown(false)) }
    }
}

/** Goes on reading the Wi-Fi state while the sensor is not connected, for the page of setup where Next waits for it. */
@Composable
fun FollowWifi(controller: DeviceConfigController) {
    LifecycleStartEffect(controller) {
        controller.watchWifi(true)
        onStopOrDispose { controller.watchWifi(false) }
    }
}

/**
 * The controller's open confirmation and its notices, for a platform screen that draws its own list.
 * The snackbar's Bluetooth reconnect runs [reconnectOverBluetooth].
 */
@Composable
fun DeviceConfigEffects(
    controller: DeviceConfigController,
    snackbar: SnackbarHostState,
    reconnectOverBluetooth: () -> Unit = controller::reconnectOverBluetooth,
) {
    // The whole screen and not the card, as a card that scrolls away did not leave the app.
    LifecycleResumeEffect(controller) {
        controller.placeInFront(true)
        onPauseOrDispose { controller.placeInFront(false) }
    }
    val dialog by controller.dialog.collectAsState()
    val reconnect by rememberUpdatedState(reconnectOverBluetooth)
    LaunchedEffect(controller) {
        controller.notices.collect { notice ->
            if ((notice as? DeviceConfigNotice.Device)?.message == DeviceMessage.SecretNeedsBluetooth) {
                val result = snackbar.showSnackbar(deviceConfigNoticeText(notice), actionLabel = getString(Res.string.lan_reconnect_ble))
                if (result == SnackbarResult.ActionPerformed) reconnect()
            } else {
                snackbar.showSnackbar(deviceConfigNoticeText(notice))
            }
        }
    }
    val state by controller.state.collectAsState()
    dialog?.let { DeviceConfigDialogs(it, state.upload.stored, onConfirm = { controller.confirm(it) }, onUploadAnyway = controller::uploadAnyway, onDismiss = controller::dismiss) }
}

/**
 * The words the owner says yes to before upload turns on at [target], and for a place of Walkthru.Earth the
 * paragraph in them about files of a moving sensor, which its gateway takes only after a yes to that.
 */
internal fun consentText(target: UploadTarget): Pair<StringResource, StringResource?> = when {
    UploadPreset.atGateway(target) -> Res.string.upload_on_consent_hosted to Res.string.upload_on_consent_moving_asked
    UploadPreset.atWalkthru(target) -> Res.string.upload_on_consent_hosted to Res.string.upload_on_consent_moving
    else -> Res.string.upload_on_consent to null
}

/** The words of one [DeviceConfigDialog.UploadConsent]. [before] is a paragraph ahead of [body], [moving] the one inside it, [after] a later one, and [binds] the last one with the name of [place]. */
internal data class ConsentWords(
    val title: StringResource,
    val body: StringResource,
    val button: StringResource,
    val moving: StringResource? = null,
    val before: StringResource? = null,
    val after: StringResource? = null,
    val binds: StringResource? = null,
    val place: HostedPlace? = null,
)

internal fun consentWords(question: DeviceConfigDialog.UploadConsent): ConsentWords {
    val (body, moving) = consentText(question.target)
    val hosted = UploadPreset.atWalkthru(question.target)
    val place = HostedPlace.of(question.target)
    val after = Res.string.upload_store_tests_note.takeIf { place == HostedPlace.DEVELOPMENT }
    // A good test writes files as well, so it ties the sensor to the store like the first file does.
    val binds = (if (question.start == UploadStart.TEST) Res.string.upload_store_test_binds else Res.string.upload_store_file_binds).takeIf { place != null }
    val before = if (hosted || question.target.placeKnown) null else Res.string.upload_unknown_place
    return when (question.start) {
        UploadStart.ON -> ConsentWords(Res.string.upload_on_button, body, Res.string.upload_on_button, moving, before, after, binds, place)
        UploadStart.TEST -> ConsentWords(Res.string.upload_test, if (hosted) Res.string.upload_test_hosted_confirm else Res.string.upload_test_unknown_confirm, Res.string.upload_test_hosted_button, before = before, after = after, binds = binds, place = place)
        // A retry sends the files that wait, as a turn on does.
        UploadStart.RETRY -> ConsentWords(Res.string.upload_retry, body, Res.string.upload_on_button, moving, before, after, binds, place)
    }
}

/**
 * The open confirmation, one at a time. Cancel and a tap outside send nothing. An upload question brings the
 * target it is about. [stored] is the target on the card, for the words about forgetting it.
 */
@Composable
fun DeviceConfigDialogs(dialog: DeviceConfigDialog, stored: UploadTarget?, onConfirm: () -> Unit, onUploadAnyway: () -> Unit, onDismiss: () -> Unit) {
    if (dialog is DeviceConfigDialog.UploadGap) {
        CollectionGapDialog(dialog.gap, onFix = onConfirm, onUploadAnyway = onUploadAnyway, onDismiss = onDismiss)
        return
    }
    if (dialog is DeviceConfigDialog.PublishTrips) {
        TripNoticeDialog(dialog, onPublish = onConfirm, onKeepPrivate = onDismiss)
        return
    }
    val consent = (dialog as? DeviceConfigDialog.UploadConsent)?.let(::consentWords)
    val (title, body, button) = when (dialog) {
        DeviceConfigDialog.Reboot -> Triple(Res.string.reboot_title, Res.string.reboot_confirm, Res.string.reboot_button)
        DeviceConfigDialog.RotateToken -> Triple(Res.string.rotate_title, Res.string.rotate_confirm, Res.string.rotate_button)
        DeviceConfigDialog.ForgetBonds -> Triple(Res.string.bonds_forget, Res.string.bonds_confirm, Res.string.bonds_forget_button)
        DeviceConfigDialog.PairingNone -> Triple(Res.string.pairing_none_title, Res.string.pairing_none_confirm, Res.string.pairing_none_button)
        is DeviceConfigDialog.UploadConsent -> consentWords(dialog).let { Triple(it.title, it.body, it.button) }
        is DeviceConfigDialog.MovingWhileUploading -> Triple(Res.string.location_moving_upload_title, Res.string.location_moving_upload_confirm, Res.string.location_moving_upload_button)
        DeviceConfigDialog.MovingWithoutGps -> Triple(Res.string.location_moving_upload_title, Res.string.location_moving_no_gps_confirm, Res.string.location_moving_upload_button)
        DeviceConfigDialog.ForgetUpload -> Triple(Res.string.upload_forget, if (UploadPreset.atWalkthru(stored)) Res.string.upload_forget_confirm_hosted else Res.string.upload_forget_confirm, Res.string.upload_forget_button)
        is DeviceConfigDialog.UploadGap, is DeviceConfigDialog.PublishTrips -> return
        is DeviceConfigDialog.BoardAction -> Triple(null, Res.string.board_action_confirm, Res.string.board_action_button)
    }
    // A board action is named by its template label, else its key.
    val heading = title?.let { stringResource(it) }
        ?: (dialog as DeviceConfigDialog.BoardAction).action.let { it.label?.get(preferredLanguage()) ?: it.field.key }
    val words = consent?.moving?.let { stringResource(body, stringResource(it)) } ?: stringResource(body)
    val binds = consent?.binds?.let { words -> consent.place?.let { stringResource(words, stringResource(storeName(it))) } }
    val text = listOfNotNull(consent?.before?.let { stringResource(it) }, words, consent?.after?.let { stringResource(it) }, binds).joinToString("\n\n")
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = if (dialog == DeviceConfigDialog.Reboot) ({ Icon(AppIcons.RestartAlt, contentDescription = null) }) else null,
        title = { Text(heading, Modifier.semantics { heading() }) },
        // The consent is long, and at large text it is taller than a phone.
        text = { Text(text, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(button)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(SharedRes.string.action_cancel)) } },
    )
}

/** A notice in words. None carries a passkey, passphrase or token. */
suspend fun deviceConfigNoticeText(notice: DeviceConfigNotice): String = when (notice) {
    is DeviceConfigNotice.Problem -> getString(
        when (notice.problem) {
            ConfigProblem.PIN_FORMAT -> Res.string.config_problem_pin
            ConfigProblem.SSID_EMPTY -> Res.string.config_problem_ssid_empty
            ConfigProblem.SSID_TOO_LONG -> Res.string.config_problem_ssid_long
            ConfigProblem.PSK_TOO_SHORT -> Res.string.config_problem_psk_short
            ConfigProblem.PSK_TOO_LONG -> Res.string.config_problem_psk_long
            ConfigProblem.STICKER_FORMAT -> Res.string.msg_sticker_invalid
            ConfigProblem.LINE_BREAK -> Res.string.config_problem_line_break
            ConfigProblem.SITE_VALUE -> Res.string.config_problem_site
            ConfigProblem.FIELD_VALUE -> Res.string.config_problem_field
        },
    )
    DeviceConfigNotice.StickerInvalid -> getString(Res.string.msg_sticker_invalid)
    DeviceConfigNotice.SensorBusy -> getString(Res.string.msg_sensor_busy)
    DeviceConfigNotice.SensorSaved -> getString(Res.string.msg_sensor_saved)
    DeviceConfigNotice.SensorNotConfirmed -> getString(Res.string.msg_sensor_not_confirmed)
    DeviceConfigNotice.SensorFailed -> getString(Res.string.msg_sensor_failed)
    is DeviceConfigNotice.Device -> notice.message.text().load()
    is DeviceConfigNotice.Words -> notice.text.load()
    DeviceConfigNotice.BoardActionSent -> getString(Res.string.msg_board_action_sent)
    DeviceConfigNotice.WifiStillJoining -> getString(Res.string.msg_wifi_still_joining)
}

/**
 * The Device section as its own page, for iOS: back, title, refresh, the cards and the snackbar.
 * Android draws the same cards inside its Device screen with the device header and Auto-sync.
 * [lanAccess] reflects the platform's local network permission, [onPlatformAction] gets the two
 * actions the controller leaves to the platform. [lead] is the platform's first card, the iOS
 * Auto-sync switch. Reconnect stands in the first card while the sensor is away, and [onDisconnect] in the top bar at any
 * other time, so also while it connects. A strip then says that it does. [needsRepair] is the platform's word for a broken pairing. With
 * [bluetooth] both reconnect taps ask for Bluetooth first, see [ReconnectTaps]. [naming] is the name card, which comes first and
 * needs no link. [onForget] takes the sensor off this phone and leaves the page, for the end of *Give away*.
 */
@Composable
fun DeviceConfigScreen(
    controller: DeviceConfigController,
    lanAccess: LanAccess,
    onBack: () -> Unit,
    onPlatformAction: (DeviceConfigAction) -> Unit,
    modifier: Modifier = Modifier,
    scan: StickerScan? = null,
    canScan: Boolean = false,
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
    lead: (@Composable () -> Unit)? = null,
    bluetooth: RuntimeAccess? = null,
    naming: SensorNameController? = null,
    atUpload: Boolean = false,
    onForget: (() -> Unit)? = null,
    onDisconnect: (() -> Unit)? = null,
    needsRepair: (ConnectionState) -> Boolean = { false },
) {
    val state by controller.state.collectAsState()
    val thing = state.snapshot.thing
    val called = naming?.state?.collectAsState()?.value
    val taps = ReconnectTaps(bluetooth, controller::reconnect, controller::reconnectOverBluetooth)
    DeviceConfigEffects(controller, snackbar, taps::overBluetooth)
    val onAction: (DeviceConfigAction) -> Unit = { action ->
        if (action == DeviceConfigAction.ReconnectOverBluetooth) {
            taps.overBluetooth()
        } else if (!controller.onAction(action)) {
            onPlatformAction(action)
        }
    }
    // Before the page that covers this one, so the list stands where it was after it.
    val listState = rememberLazyListState()
    if (atUpload) OpenAtUpload(state, listState, onAction)
    if (state.giveAway.open) {
        GiveAwayPage(state, called?.saved ?: state.snapshot.name, onAction, onReconnect = taps::reconnect, onForget = onForget, modifier = modifier, snackbar = snackbar)
        return
    }
    if (state.uploadPage != null) return UploadPageScreen(state, onAction, onReconnect = taps::reconnect, modifier, snackbar)
    FollowPointer(state, listState, onAction)
    Scaffold(
        // The page ends above the keyboard, so the field in use scrolls into sight.
        modifier = modifier.imePadding(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            ThingTopBar(
                onBack = onBack,
                backLabel = stringResource(Res.string.device_back),
                title = { Text(stringResource(SharedRes.string.device_screen_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.headingSemantics()) },
                // The pipe is a detail. Simple never names Bluetooth or Wi-Fi.
                transport = state.snapshot.transport.takeIf { state.level.detailed },
                subtitle = (called?.saved ?: state.snapshot.name)?.let { name -> { Text(name, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } },
                actions = {
                    IconButton(onClick = { onAction(DeviceConfigAction.Refresh) }, enabled = state.ready && state.isV2) {
                        Icon(AppIcons.Refresh, contentDescription = stringResource(SharedRes.string.device_refresh))
                    }
                    if (onDisconnect != null && !thing.offersReconnect) {
                        IconButton(onClick = onDisconnect) { Icon(AppIcons.LinkOff, contentDescription = stringResource(SharedRes.string.nav_disconnect)) }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
            if (thing.saysMoreThanAway) {
                ConnectionBanner(
                    state = thing.connection,
                    reconnecting = null,
                    technical = state.level.developer,
                    pairingRepair = needsRepair(thing.connection),
                    onOpenBluetoothSettings = {},
                    modifier = Modifier.pageSides().padding(vertical = 4.dp),
                    heldInBackground = thing.heldInBackground,
                )
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = pageSides(), end = pageSides(), top = 8.dp, bottom = padding.calculateBottomPadding() + 24.dp),
                verticalArrangement = Arrangement.spacedBy(CardGap),
            ) {
                if (thing.offersReconnect) {
                    item(key = "not_ready") { ConnectFirstCard(taps::reconnect) }
                }
                if (naming != null && called != null) {
                    item(key = "name") { SensorNameCard(called, state.snapshot.name, onEdit = naming::edit, onSave = naming::save) }
                }
                if (lead != null) item(key = "lead") { lead() }
                deviceSettingsItems(state, lanAccess, scan, canScan, onAction)
            }
        }
    }
}

/**
 * The page's two reconnect taps. With [bluetooth] each asks for Bluetooth first, from the tap, as
 * Today's Reconnect does. A refused [reconnect] still runs, so it can use Wi-Fi. A refused
 * [overBluetooth] does nothing, it needs Bluetooth. Without [bluetooth] both run as they are.
 */
internal class ReconnectTaps(
    private val bluetooth: RuntimeAccess?,
    private val onReconnect: () -> Unit,
    private val onReconnectOverBluetooth: () -> Unit,
) {
    fun reconnect() {
        if (bluetooth == null) onReconnect() else bluetooth.run(onDeclined = onReconnect, action = onReconnect)
    }

    fun overBluetooth() {
        if (bluetooth == null) onReconnectOverBluetooth() else bluetooth.run(action = onReconnectOverBluetooth)
    }
}
