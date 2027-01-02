package space.opensensor.device

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import space.opensensor.data.protocol.CollectionState
import space.opensensor.data.protocol.ThingMobility
import space.opensensor.data.protocol.UploadState
import space.opensensor.designsystem.BodyText
import space.opensensor.designsystem.BrandCard
import space.opensensor.designsystem.CardGap
import space.opensensor.designsystem.CardHeader
import space.opensensor.designsystem.FitText
import space.opensensor.designsystem.InfoContent
import space.opensensor.designsystem.InfoNote
import space.opensensor.designsystem.OutlinePillButton
import space.opensensor.designsystem.PillButton
import space.opensensor.designsystem.ReconnectAction
import space.opensensor.designsystem.ThingTopBar
import space.opensensor.designsystem.WarningNote
import space.opensensor.designsystem.headingSemantics
import space.opensensor.designsystem.pageSides
import space.opensensor.device.resources.Res
import space.opensensor.device.resources.device_back
import space.opensensor.device.resources.device_not_ready
import space.opensensor.device.resources.place_not_for_this
import space.opensensor.device.resources.share_again
import space.opensensor.device.resources.share_also
import space.opensensor.device.resources.share_closed
import space.opensensor.device.resources.share_details
import space.opensensor.device.resources.share_internet_off
import space.opensensor.device.resources.share_list_note
import space.opensensor.device.resources.share_list_open
import space.opensensor.device.resources.share_look
import space.opensensor.device.resources.share_looking
import space.opensensor.device.resources.share_name_advice
import space.opensensor.device.resources.share_name_ask
import space.opensensor.device.resources.share_name_change
import space.opensensor.device.resources.share_name_failed
import space.opensensor.device.resources.share_name_field
import space.opensensor.device.resources.share_name_same
import space.opensensor.device.resources.share_needs_name
import space.opensensor.device.resources.share_no_answer
import space.opensensor.device.resources.share_off_note
import space.opensensor.device.resources.share_off_title
import space.opensensor.device.resources.share_on_title
import space.opensensor.device.resources.share_own_page
import space.opensensor.device.resources.share_own_storage
import space.opensensor.device.resources.share_public_title
import space.opensensor.device.resources.share_stop
import space.opensensor.device.resources.share_title
import space.opensensor.device.resources.share_waiting_title
import space.opensensor.device.resources.site_not_confirmed
import space.opensensor.device.resources.site_title
import space.opensensor.device.resources.upload_explain
import space.opensensor.device.resources.upload_gap_effect
import space.opensensor.device.resources.upload_hosted_guide
import space.opensensor.device.resources.upload_hosted_mobility_unknown
import space.opensensor.device.resources.upload_hosted_needs_update
import space.opensensor.device.resources.upload_key_advice
import space.opensensor.device.resources.upload_keys_on_ble
import space.opensensor.device.resources.upload_moving_note
import space.opensensor.device.resources.upload_read_failed
import space.opensensor.device.resources.upload_result_on
import space.opensensor.device.resources.upload_retry
import space.opensensor.device.resources.upload_stale
import space.opensensor.device.resources.upload_state_off
import space.opensensor.device.resources.upload_state_stopped
import space.opensensor.device.resources.upload_store_tests_note
import space.opensensor.model.SiteField
import space.opensensor.strings.resources.action_go_on
import space.opensensor.strings.resources.action_reconnect
import space.opensensor.strings.resources.action_try_again
import space.opensensor.strings.resources.upload_title
import space.opensensor.strings.resources.Res as SharedRes

/** The two pages behind the Cloud upload card. */
enum class UploadPage {
    /** *Share with everybody*, with nothing typed but a name. */
    SHARE,

    /** The storage of the owner, and the details of each upload. */
    STORAGE,
}

/** The board sends to a place of Walkthru.Earth. */
private val DeviceConfigUiState.sharesHere: Boolean get() = upload.hasTarget && UploadPreset.atWalkthru(upload.stored)

/** The board has a storage that is not ours, also one that lost its keys. */
internal val DeviceConfigUiState.hasOwnStorage: Boolean get() = upload.stored?.hasTarget == true && !UploadPreset.atWalkthru(upload.stored)

/** The page that says what the upload of this sensor does now. The own storage also when the settings could not be read, as upload can be turned off there. */
internal val DeviceConfigUiState.pageOfUpload: UploadPage get() = if (hasOwnStorage || upload.supported != true) UploadPage.STORAGE else UploadPage.SHARE

/** The name that people see of this sensor, null while it has none. */
private val DeviceConfigUiState.publicName: String? get() = site.stored.provider?.takeIf { it.isNotBlank() }

/** What *Share with everybody* shows. */
internal enum class ShareView {
    /** Nothing is known yet, so nothing is said. */
    LOOKING,
    AWAY,
    NOT_READ,
    NEEDS_UPDATE,
    MOBILITY_UNKNOWN,

    /** Not set to Fixed, no location, or a storage of its own. */
    NOT_FOR_THIS,
    INTERNET_OFF,
    NO_ANSWER,
    CLOSED,

    /** The name comes before the page in the browser. */
    NAME,
    NAME_NOT_READ,

    /** A step on the way to a place ([PlaceBlock]). */
    WAY,

    /** The way to public trips alone ([TripsBlock]). */
    TRIPS,

    /** The board sends to the public place. */
    SHARES,
}

/** What is known of a sensor that [ShareView.SHARES]. [PUBLIC] only when this phone saw that a file went up there. */
internal enum class Shared { PUBLIC, ON, WAITING, OFF }

internal val DeviceConfigUiState.shareView: ShareView
    get() {
        val step = place.step
        val target = upload.stored
        return when {
            // Somebody who is further on the way is never sent back to the name.
            step == PlaceStep.OFFER && publicName == null && site.supported != false -> when {
                site.supported == true -> ShareView.NAME
                site.result == DeviceSiteResult.READ_FAILED -> ShareView.NAME_NOT_READ
                !ready -> ShareView.AWAY
                else -> ShareView.LOOKING
            }
            step != null && !(step == PlaceStep.ON && sharesHere) -> ShareView.WAY
            sharesHere -> ShareView.SHARES
            trips.step != null -> ShareView.TRIPS
            !ready -> ShareView.AWAY
            upload.supported != true || target == null -> if (upload.result == DeviceUploadResult.READ_FAILED) ShareView.NOT_READ else ShareView.LOOKING
            target.publicEndpoint == null -> ShareView.NEEDS_UPDATE
            location.page == null -> if (location.supported == false || location.result != null) ShareView.MOBILITY_UNKNOWN else ShareView.LOOKING
            location.mobility == null -> ShareView.MOBILITY_UNKNOWN
            !location.fixedInPlace || hasOwnStorage -> ShareView.NOT_FOR_THIS
            !place.allowed -> ShareView.INTERNET_OFF
            place.shut == DeskState.CLOSED -> ShareView.CLOSED
            place.shut != null -> ShareView.NO_ANSWER
            else -> ShareView.LOOKING
        }
    }

internal val DeviceConfigUiState.shared: Shared
    get() = when {
        !upload.switchOn -> Shared.OFF
        stores.used != null && stores.used == HostedPlace.of(upload.stored) -> Shared.PUBLIC
        // The last upload counts since the start of the sensor and can be one to another storage.
        upload.status?.let { it.lastOk == null && (it.taken ?: 0) == 0L } == true -> Shared.WAITING
        else -> Shared.ON
    }

/** The public list has this sensor or will have it. The list has no sensor of the store for tests, and none without its summary. */
internal val DeviceConfigUiState.comesOnTheList: Boolean
    get() = stores.used == HostedPlace.PRODUCTION && HostedPlace.of(upload.stored) == HostedPlace.PRODUCTION && upload.status?.collection == CollectionState.OK

/**
 * The Cloud upload card of Device settings. It says whether upload is on and leads to the two pages. Sharing comes first, and a
 * sensor with a storage of its owner has that page alone.
 */
@Composable
internal fun UploadEntryCard(state: DeviceConfigUiState, onAction: (DeviceConfigAction) -> Unit, modifier: Modifier = Modifier) {
    val upload = state.upload
    val read = upload.supported == true
    BrandCard(modifier = modifier.testTag("upload-card")) {
        UploadCardHeader()
        when {
            !read && upload.shown -> WarningNote(stringResource(Res.string.upload_read_failed))
            upload.stored?.hasTarget == true -> {
                val words = when {
                    !upload.switchOn -> if (state.sharesHere) Res.string.share_off_title else Res.string.upload_state_off
                    upload.status?.state == UploadState.STOPPED -> Res.string.upload_state_stopped
                    state.sharesHere -> Res.string.share_on_title
                    else -> Res.string.upload_result_on
                }
                BodyText(stringResource(words))
            }
        }
        // The page says more, such as whether there is a yes for its trips.
        if (state.location.mobility == ThingMobility.MOVING && upload.mayBeOn && (state.mayUploadATrack || state.movingAtGateway)) WarningNote(stringResource(Res.string.upload_moving_note))
        Spacer(Modifier.height(10.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val storage = { onAction(DeviceConfigAction.OpenUploadPage(UploadPage.STORAGE)) }
            when {
                !read && state.place.step == null && state.trips.step == null -> OutlinePillButton(stringResource(Res.string.share_details), storage)
                state.hasOwnStorage -> OutlinePillButton(stringResource(Res.string.share_own_page), storage)
                else -> {
                    PillButton(stringResource(if (state.sharesHere) Res.string.share_look else Res.string.share_title), onClick = { onAction(DeviceConfigAction.OpenUploadPage(UploadPage.SHARE)) }, arrow = false)
                    if (!state.sharesHere) OutlinePillButton(stringResource(Res.string.share_own_storage), storage)
                }
            }
        }
    }
}

@Composable
internal fun UploadCardHeader() {
    val title = stringResource(SharedRes.string.upload_title)
    CardHeader(
        title,
        info = InfoContent(title, stringResource(Res.string.upload_explain), stringResource(Res.string.upload_gap_effect), stringResource(Res.string.upload_key_advice), stringResource(Res.string.upload_keys_on_ble)),
    )
}

/**
 * The open page of [DeviceConfigUiState.uploadPage], in place of the settings and over the same controller, so a key on its way
 * is never lost. Back leads from the storage to the page it was opened from.
 */
@Composable
fun UploadPageScreen(state: DeviceConfigUiState, onAction: (DeviceConfigAction) -> Unit, onReconnect: () -> Unit, modifier: Modifier = Modifier, snackbar: SnackbarHostState = remember { SnackbarHostState() }) {
    val page = state.uploadPage ?: return
    var overShare by rememberSaveable { mutableStateOf(page == UploadPage.SHARE) }
    val back = { onAction(DeviceConfigAction.OpenUploadPage(UploadPage.SHARE.takeIf { page == UploadPage.STORAGE && overShare })) }
    NavigationBackHandler(state = rememberNavigationEventState(NavigationEventInfo.None), isBackEnabled = true, onBackCompleted = back)
    val title = when {
        page == UploadPage.SHARE -> Res.string.share_title
        state.sharesHere || state.upload.supported != true -> Res.string.share_details
        else -> Res.string.share_own_page
    }
    Scaffold(
        // The page ends above the keyboard, so the field in use scrolls into sight.
        modifier = modifier.imePadding(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            ThingTopBar(
                onBack = back,
                backLabel = stringResource(Res.string.device_back),
                title = { Text(stringResource(title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.headingSemantics()) },
                actions = { if (state.snapshot.thing.offersReconnect) ReconnectAction(stringResource(SharedRes.string.action_reconnect), onClick = onReconnect) },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = pageSides(), end = pageSides(), top = padding.calculateTopPadding() + 8.dp, bottom = padding.calculateBottomPadding() + 24.dp),
            verticalArrangement = Arrangement.spacedBy(CardGap),
        ) {
            item(key = page.name) {
                FollowUpload(onAction)
                if (page == UploadPage.SHARE) ShareCard(state, onAction) else CloudUploadCard(state, onAction)
            }
        }
    }
}

/** The whole way to a public sensor. The name, the page in the browser, the wait for the first file, and the link to the public list. */
@Composable
internal fun ShareCard(state: DeviceConfigUiState, onAction: (DeviceConfigAction) -> Unit, modifier: Modifier = Modifier) {
    val view = state.shareView
    var renames by rememberSaveable { mutableStateOf(false) }
    val name = state.publicName
    LaunchedEffect(name) { renames = false }
    BrandCard(modifier = modifier.testTag("share-card")) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when (view) {
                ShareView.LOOKING -> {
                    Said(Res.string.share_looking)
                    LinearProgressIndicator()
                }
                ShareView.AWAY -> Said(Res.string.device_not_ready)
                ShareView.NOT_READ -> {
                    WarningNote(stringResource(Res.string.upload_read_failed))
                    OutlinePillButton(stringResource(SharedRes.string.action_try_again), onClick = { onAction(DeviceConfigAction.UploadRetryRead) }, enabled = !state.upload.working)
                }
                ShareView.NEEDS_UPDATE -> {
                    Said(Res.string.upload_hosted_needs_update)
                    FirmwareGuideLink()
                }
                ShareView.MOBILITY_UNKNOWN -> Said(Res.string.upload_hosted_mobility_unknown)
                ShareView.NOT_FOR_THIS -> Said(Res.string.place_not_for_this)
                ShareView.INTERNET_OFF -> Said(Res.string.share_internet_off)
                ShareView.NO_ANSWER -> Said(Res.string.share_no_answer)
                ShareView.CLOSED -> {
                    Said(Res.string.share_closed)
                    // A maintainer can still give a key, which the owner enters on the page of the storage.
                    val uriHandler = LocalUriHandler.current
                    TextButton(onClick = { runCatching { uriHandler.openUri(state.store.guide) } }) { Text(stringResource(Res.string.upload_hosted_guide)) }
                }
                ShareView.NAME -> NameForm(state, onAction)
                ShareView.NAME_NOT_READ -> SiteReadFailed(state, onAction)
                ShareView.WAY -> if (state.place.step == PlaceStep.OFFER && name != null) NameLines(state, name, renames, { renames = true }, onAction)
                ShareView.TRIPS -> Unit
                ShareView.SHARES -> {
                    SharedLines(state, onAction)
                    if (name != null) {
                        NameLines(state, name, renames, { renames = true }, onAction)
                    } else if (state.site.supported == true) {
                        WarningNote(stringResource(Res.string.share_needs_name))
                        NameForm(state, onAction)
                    }
                }
            }
        }
        // The name comes before the page in the browser. The list of the two stores stays, as a person at the Developer level picks one first.
        val asks = view != ShareView.WAY || renames
        if (state.place.step == PlaceStep.OFFER && asks) StorePicker(state, onAction) else PlaceBlock(state, onAction)
        TripsBlock(state, onAction)
        Spacer(Modifier.height(8.dp))
        when {
            state.sharesHere -> TextButton(onClick = { onAction(DeviceConfigAction.OpenUploadPage(UploadPage.STORAGE)) }) { FitText(stringResource(Res.string.share_details)) }
            state.upload.supported == true -> TextButton(onClick = { onAction(DeviceConfigAction.OpenUploadPage(UploadPage.STORAGE)) }) { FitText(stringResource(Res.string.share_own_storage)) }
        }
    }
}

/** One sentence that a screen reader says when it comes, as it can follow another one with no tap. */
@Composable
private fun Said(words: StringResource) = BodyText(stringResource(words), Modifier.semantics { liveRegion = LiveRegionMode.Polite })

/** Asks for the name that people see. It goes to the board alone, and the page in the browser is not there before the board said that it has it. */
@Composable
private fun NameForm(state: DeviceConfigUiState, onAction: (DeviceConfigAction) -> Unit) {
    val site = state.site
    val typed = site.draft.provider.orEmpty()
    BodyText(stringResource(Res.string.share_name_ask), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
    SiteTextField(SiteField.PROVIDER, typed, site.problems[SiteField.PROVIDER], enabled = state.canEdit && !site.working, pointed = false, onAction, label = Res.string.share_name_field)
    InfoNote(stringResource(Res.string.share_name_advice))
    InfoNote(stringResource(Res.string.share_name_same, stringResource(Res.string.site_title), stringResource(labelOf(SiteField.PROVIDER))))
    if (site.working) LinearProgressIndicator()
    PillButton(
        stringResource(SharedRes.string.action_go_on),
        onClick = { onAction(DeviceConfigAction.SavePublicName) },
        arrow = false,
        enabled = state.canEdit && !state.snapshot.syncRunning && typed.isNotBlank() && site.canSave(SiteField.PROVIDER),
    )
    when (site.result) {
        DeviceSiteResult.FAILED -> WarningNote(stringResource(Res.string.share_name_failed))
        DeviceSiteResult.NOT_CONFIRMED -> WarningNote(stringResource(Res.string.site_not_confirmed))
        DeviceSiteResult.SAVED, DeviceSiteResult.READ_FAILED, null -> Unit
    }
}

/** The name people see and what else the owner typed that is public with it. */
@Composable
private fun NameLines(state: DeviceConfigUiState, name: String, renames: Boolean, onRename: () -> Unit, onAction: (DeviceConfigAction) -> Unit) {
    if (renames) {
        NameForm(state, onAction)
    } else {
        Fact(stringResource(Res.string.share_name_field), name)
        TextButton(onClick = onRename, enabled = state.canEdit) { FitText(stringResource(Res.string.share_name_change)) }
    }
    val more = SiteField.entries.filter { it != SiteField.PROVIDER }.mapNotNull { field -> state.site.stored[field]?.takeIf { it.isNotBlank() }?.let { field to it } }
    if (more.isEmpty()) return
    InfoNote(stringResource(Res.string.share_also))
    more.forEach { (field, value) -> Fact(stringResource(labelOf(field)), value) }
}

/** What a sensor at the public place does now. Nothing is said that the board or this phone did not see. */
@Composable
private fun SharedLines(state: DeviceConfigUiState, onAction: (DeviceConfigAction) -> Unit) {
    val upload = state.upload
    val shared = state.shared
    val busy = upload.working || upload.testing
    val title = when (shared) {
        Shared.PUBLIC -> Res.string.share_public_title
        Shared.ON -> Res.string.share_on_title
        Shared.WAITING -> Res.string.share_waiting_title
        Shared.OFF -> Res.string.share_off_title
    }
    BodyText(stringResource(title), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleLarge, heading = true)
    if (upload.stale) {
        WarningNote(stringResource(Res.string.upload_stale))
        OutlinePillButton(stringResource(SharedRes.string.action_try_again), onClick = { onAction(DeviceConfigAction.UploadRetryRead) }, enabled = state.ready && !busy)
    }
    if (shared == Shared.OFF) {
        BodyText(stringResource(Res.string.share_off_note))
    } else {
        UploadStatusLine(upload)
        upload.status?.let { UploadProblemLines(it, UploadPreset.atGateway(upload.stored), HostedPlace.of(upload.stored) == HostedPlace.DEVELOPMENT, state.level.developer) }
        upload.status?.lastOk?.takeIf { shared != Shared.WAITING }?.let { LastUploadLine(it) }
    }
    MovingNote(state)
    StoredAtOtherStoreNote(state)
    if (HostedPlace.of(upload.stored) == HostedPlace.DEVELOPMENT && state.place.step == null) WarningNote(stringResource(Res.string.upload_store_tests_note))
    val uriHandler = LocalUriHandler.current
    val thing = state.snapshot.info?.thing
    val link = thing != null && state.comesOnTheList
    if (link && shared == Shared.PUBLIC) InfoNote(stringResource(Res.string.share_list_note, thing.take(NEUTRAL_NAME)))
    UploadResultLine(upload)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (link) PillButton(stringResource(Res.string.share_list_open), onClick = { runCatching { uriHandler.openUri(HostedPlace.PRODUCTION.inList(thing)) } }, arrow = false)
        if (shared == Shared.OFF) {
            OutlinePillButton(
                stringResource(Res.string.share_again),
                onClick = { onAction(DeviceConfigAction.UploadOn(true)) },
                enabled = state.canEdit && !busy && !upload.stale && !state.unplacedAtGateway && state.storedAtOtherStore == null,
            )
        } else {
            if (upload.status?.state == UploadState.STOPPED) {
                OutlinePillButton(
                    stringResource(Res.string.upload_retry),
                    onClick = { onAction(DeviceConfigAction.UploadRetry) },
                    enabled = state.canEdit && !busy && !upload.stale && !state.unplacedAtGateway && state.storedAtOtherStore == null,
                )
            }
            // It goes out in any case, also while a test runs or the card is stale.
            OutlinePillButton(stringResource(Res.string.share_stop), onClick = { onAction(DeviceConfigAction.UploadOn(false)) }, enabled = state.canEdit && !upload.working)
        }
    }
}

/** The public list calls a sensor by this many characters of its ID until it has an entry with a name. */
private const val NEUTRAL_NAME = 8
