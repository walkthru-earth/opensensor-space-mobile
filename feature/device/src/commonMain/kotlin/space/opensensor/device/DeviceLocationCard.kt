package space.opensensor.device

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleStartEffect
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import space.opensensor.data.protocol.ThingMobility
import space.opensensor.designsystem.AppIcons
import space.opensensor.designsystem.BrandCard
import space.opensensor.designsystem.CardHeader
import space.opensensor.designsystem.FitText
import space.opensensor.designsystem.GpsLine
import space.opensensor.designsystem.InfoButton
import space.opensensor.designsystem.InfoContent
import space.opensensor.designsystem.InfoNote
import space.opensensor.designsystem.OutlinePillButton
import space.opensensor.designsystem.PillButton
import space.opensensor.designsystem.SegmentedChoice
import space.opensensor.device.resources.Res
import space.opensensor.device.resources.device_back
import space.opensensor.device.resources.location_area_detail
import space.opensensor.device.resources.location_area_km2
import space.opensensor.device.resources.location_area_m2
import space.opensensor.device.resources.location_carried
import space.opensensor.device.resources.location_cell_change
import space.opensensor.device.resources.location_clear
import space.opensensor.device.resources.location_configure
import space.opensensor.device.resources.location_country
import space.opensensor.device.resources.location_country_error
import space.opensensor.device.resources.location_country_info
import space.opensensor.device.resources.location_failed
import space.opensensor.device.resources.location_fix_failed
import space.opensensor.device.resources.location_fresh_required
import space.opensensor.device.resources.location_info
import space.opensensor.device.resources.location_locating
import space.opensensor.device.resources.location_mobility_fixed
import space.opensensor.device.resources.location_mobility_info
import space.opensensor.device.resources.location_mobility_moving
import space.opensensor.device.resources.location_mobility_title
import space.opensensor.device.resources.location_moving_gnss
import space.opensensor.device.resources.location_moving_no_gnss
import space.opensensor.device.resources.location_not_confirmed
import space.opensensor.device.resources.location_permission
import space.opensensor.device.resources.location_permission_settings
import space.opensensor.device.resources.location_placement
import space.opensensor.device.resources.location_precision_info
import space.opensensor.device.resources.location_removed_unsaved
import space.opensensor.device.resources.location_save
import space.opensensor.device.resources.location_save_area
import space.opensensor.device.resources.location_saved
import space.opensensor.device.resources.location_set
import space.opensensor.device.resources.location_site_title
import space.opensensor.device.resources.location_stop
import space.opensensor.device.resources.location_title
import space.opensensor.device.resources.location_unsaved
import space.opensensor.device.resources.location_unset
import space.opensensor.device.resources.location_unsupported
import space.opensensor.device.resources.location_upload_unread
import space.opensensor.device.resources.location_use_gnss
import space.opensensor.device.resources.location_use_phone
import space.opensensor.device.resources.site_info
import space.opensensor.device.resources.site_info_title
import space.opensensor.device.resources.site_title
import space.opensensor.map.CellFocus
import space.opensensor.map.CellPicker
import space.opensensor.map.PickerLocateButton
import space.opensensor.model.SiteField
import space.opensensor.permissions.AccessDialogTexts
import space.opensensor.permissions.AccessDialogs
import space.opensensor.strings.resources.state_collapsed
import space.opensensor.strings.resources.state_expanded
import space.opensensor.strings.resources.Res as SharedRes

@Composable
internal fun DeviceLocationCard(state: DeviceConfigUiState, onAction: (DeviceConfigAction) -> Unit) {
    val siteShown = state.site.supported == true
    val title = stringResource(if (siteShown) Res.string.location_site_title else Res.string.location_title)
    BrandCard {
        CardHeader(title, info = InfoContent(title, stringResource(Res.string.location_info)))
        DeviceLocationForm(state, onAction)
        // A board without the owner site keys answers page 5 with an error. Its fields stay hidden.
        if (siteShown) {
            Spacer(Modifier.height(16.dp))
            SiteFold(state, onAction)
        } else if (state.site.supported == null && state.site.result == DeviceSiteResult.READ_FAILED) {
            // Page 5 or 6 could not be read, so support is still unknown. Say so and offer a new read.
            Spacer(Modifier.height(16.dp))
            SiteReadFailed(state, onAction)
        }
    }
}

/**
 * Whether the optional fields about the place stand open by themselves and cannot be folded away. What becomes public with
 * the files is always in sight before a yes to upload, so that is as soon as a field holds something, and also when a
 * storage is set up or on its way. Folded fields are empty, and an empty field is never published.
 */
internal val DeviceConfigUiState.siteStaysOpen: Boolean
    get() = upload.hasTarget || upload.form != null || place.step?.holdsStore == true || pointer is DeviceConfigPointer.Site || site.result != null ||
        SiteField.entries.any { !site.stored[it].isNullOrEmpty() || !site.draft[it].isNullOrEmpty() }

/** The optional fields about the place, folded while they are empty and nothing can become public. */
@Composable
private fun SiteFold(state: DeviceConfigUiState, onAction: (DeviceConfigAction) -> Unit) {
    val title = stringResource(Res.string.site_title)
    val stays = state.siteStaysOpen
    var opened by rememberSaveable { mutableStateOf(false) }
    // A field that is emptied while somebody types does not fold the form away under them.
    LaunchedEffect(stays) { if (stays) opened = true }
    val open = opened || stays
    // The icon mirrors with the page, so it turns the other way there to point down.
    val down = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -90f else 90f
    val spoken = stringResource(if (open) SharedRes.string.state_expanded else SharedRes.string.state_collapsed)
    CardHeader(
        title,
        // The whole line is the button, not the small arrow alone.
        modifier = if (stays) Modifier else Modifier.clickable(role = Role.Button) { opened = !opened }.semantics { stateDescription = spoken }.heightIn(min = 48.dp),
        info = InfoContent(stringResource(Res.string.site_info_title), stringResource(Res.string.site_info)),
        trailing = if (stays) null else ({ Icon(AppIcons.ChevronRight, contentDescription = null, modifier = Modifier.rotate(if (open) down else 0f)) }),
    )
    if (open) DeviceSiteForm(state, onAction)
}

/**
 * The sensor location, its Choose area button and the map that saves it. Shared by the Device
 * settings card and the setup wizard, so both send the same `location.*` keys. The map picks one
 * resolution 8 cell. Approximate phone location is asked for only from its locate button. Its cell
 * moves the map and is drafted when no cell is chosen yet, and only Save sends it. A line for a sensor
 * that somebody carries stands where the choice of Fixed and Moving does not.
 */
@Composable
fun DeviceLocationForm(state: DeviceConfigUiState, onAction: (DeviceConfigAction) -> Unit) {
    val loc = state.location
    val draft = loc.draft
    // Survives rotation. Only whether the map is open, never a place or a cell.
    var open by rememberSaveable { mutableStateOf(false) }
    FollowGps(onAction)
    Column {
        val canSet = state.canEdit && !state.snapshot.syncRunning && !loc.working
        loc.mobilityOffered(state.level.detailed)?.let { mobility -> MobilityChoice(mobility, enabled = canSet, onAction) }
        if (loc.mobility == ThingMobility.MOVING) {
            // A moving Thing takes no configured cell. Its own receiver places each row, or nothing does.
            Text(stringResource(if (loc.movingWithoutGnss) Res.string.location_moving_no_gnss else Res.string.location_moving_gnss))
        } else {
            Text(stringResource(areaWords(loc) ?: Res.string.location_unset))
            // The cell id is for people who read H3. Simple shows the words only.
            if (state.level.detailed && draft.cell.isNotEmpty()) Text(draft.cell)
            if (loc.supported == false) {
                Text(stringResource(Res.string.location_unsupported))
                FirmwareGuideLink()
            }
            PillButton(stringResource(Res.string.location_configure), onClick = { open = true }, enabled = state.canEdit && loc.supported == true && !loc.working)
            if (loc.carriedOffered(state.level.detailed)) {
                TextButton(onClick = { onAction(DeviceConfigAction.SetMobility(ThingMobility.MOVING)) }, enabled = canSet, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(Res.string.location_carried))
                }
            }
        }
        state.gps?.takeIf { state.ready }?.let { GpsLine(it, Modifier.padding(top = 8.dp)) }
        loc.result?.let { result ->
            Text(
                stringResource(
                    when (result) {
                        DeviceLocationResult.SAVED -> Res.string.location_saved
                        DeviceLocationResult.FAILED -> Res.string.location_failed
                        DeviceLocationResult.NOT_CONFIRMED -> Res.string.location_not_confirmed
                        DeviceLocationResult.UPLOAD_UNREAD -> Res.string.location_upload_unread
                    }
                )
            )
        }
    }
    if (open) LocationPickerDialog(state, onAction, onClose = { open = false })
}

/** Keeps the GPS line up to date while the form is on the screen. Scrolled away or in the background nothing is read. */
@Composable
private fun FollowGps(onAction: (DeviceConfigAction) -> Unit) {
    val latestOnAction by rememberUpdatedState(onAction)
    LifecycleStartEffect(Unit) {
        latestOnAction(DeviceConfigAction.GpsShown(true))
        onStopOrDispose { latestOnAction(DeviceConfigAction.GpsShown(false)) }
    }
}

/** Fixed or moving, sent at once as `thing.mobility` on a tap (#263). Signal blue marks only the stored one. */
@Composable
private fun MobilityChoice(stored: ThingMobility, enabled: Boolean, onAction: (DeviceConfigAction) -> Unit) {
    val title = stringResource(Res.string.location_mobility_title)
    CardHeader(title, info = InfoContent(title, stringResource(Res.string.location_mobility_info)))
    SegmentedChoice(
        MOBILITIES,
        selected = stored,
        onSelect = { if (it != stored) onAction(DeviceConfigAction.SetMobility(it)) },
        modifier = Modifier.padding(bottom = 8.dp),
        enabled = enabled,
    ) {
        stringResource(
            when (it) {
                ThingMobility.FIXED -> Res.string.location_mobility_fixed
                ThingMobility.MOVING -> Res.string.location_mobility_moving
            }
        )
    }
}

private val MOBILITIES = listOf(ThingMobility.FIXED, ThingMobility.MOVING)

/**
 * The full screen area map. A tap on a cell drafts it, Save sends it. The phone fix becomes a
 * [CellFocus] that moves the camera. The controller drafts its cell when none is chosen yet, and
 * looks up the country of a drafted cell offline when the country is empty.
 */
@Composable
private fun LocationPickerDialog(state: DeviceConfigUiState, onAction: (DeviceConfigAction) -> Unit, onClose: () -> Unit) {
    val loc = state.location
    val draft = loc.draft
    val title = stringResource(Res.string.location_title)
    val request = rememberDeviceLocationRequest()
    val latestOnAction by rememberUpdatedState(onAction)
    // The controller runs the fix (#315). The picker only draws its state.
    val fix = state.phoneFix
    val locating = fix.locating
    // The board's own fresh GNSS cell comes first. The map opens on it, and the owner still confirms it.
    var focus by remember { mutableStateOf(loc.gnssCell?.takeIf { draft.cell.isEmpty() }?.let { CellFocus(it, 1) }) }
    // Each fix that found a cell moves the map once. The controller drafts it when no cell is chosen yet.
    LaunchedEffect(fix.serial) {
        fix.cell?.let { cell -> focus = CellFocus(cell, (focus?.serial ?: 0) + 1) }
    }
    val close = {
        latestOnAction(DeviceConfigAction.StopLocating)
        onClose()
    }
    AccessDialogs(
        request.access,
        AccessDialogTexts(
            rationaleTitle = title,
            rationaleBody = stringResource(Res.string.location_permission),
            settingsTitle = title,
            settingsBody = stringResource(Res.string.location_permission_settings),
        )
    )
    Dialog(onDismissRequest = { if (!loc.working) close() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        LocationPickerPage(
            state = state,
            onAction = onAction,
            onLocate = {
                if (locating) {
                    onAction(DeviceConfigAction.StopLocating)
                } else {
                    request.access.run(onDeclined = { latestOnAction(DeviceConfigAction.LocationDeclined) }) {
                        latestOnAction(DeviceConfigAction.Locate(request.cell))
                    }
                }
            },
            onUseGnss = { cell ->
                onAction(DeviceConfigAction.LocationCell(cell, DeviceLocationDraft.RESOLUTION))
                focus = CellFocus(cell, (focus?.serial ?: 0) + 1)
            },
            onClose = close,
        ) { modifier, controls ->
            CellPicker(
                selected = draft.cell.ifEmpty { null },
                onSelect = { cell -> onAction(DeviceConfigAction.LocationCell(cell, DeviceLocationDraft.RESOLUTION)) },
                modifier = modifier,
                focus = focus,
                enabled = state.canPickArea,
                controls = controls,
            )
        }
    }
}

private val DeviceConfigUiState.canPickArea: Boolean get() = canEdit && !location.working

/** What the phone and the sensor know of the area. Null for no area on either. */
private fun areaWords(loc: DeviceLocationState): StringResource? = when {
    loc.draft.cell.isEmpty() -> if (loc.storedCell.isEmpty()) null else Res.string.location_removed_unsaved
    loc.unsaved -> Res.string.location_unsaved
    else -> Res.string.location_set
}

/**
 * The page around the area map. What to do next, what is saved and the one large Save stand below the [map], where the thumb
 * is. While no area is chosen the phone location is a button with words, and after that the small button on the map.
 */
@Composable
internal fun LocationPickerPage(
    state: DeviceConfigUiState,
    onAction: (DeviceConfigAction) -> Unit,
    onLocate: () -> Unit,
    onUseGnss: (String) -> Unit,
    onClose: () -> Unit,
    map: @Composable (Modifier, controls: @Composable ColumnScope.() -> Unit) -> Unit,
) {
    val loc = state.location
    val draft = loc.draft
    val title = stringResource(Res.string.location_title)
    val locating = state.phoneFix.locating
    val canPick = state.canPickArea
    val chosen = draft.cell.isNotEmpty()
    val canSave = canPick && !state.snapshot.syncRunning && !locating && !draft.needsFix && countryValid(draft.country) && (chosen || loc.storedCell.isNotEmpty())
    // While a slow fix runs the same button stops it. Nothing is kept from a stopped fix.
    val locateWords = stringResource(if (locating) Res.string.location_stop else Res.string.location_use_phone)
    val tapLocate = { if (locating || canPick) onLocate() }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose, enabled = !loc.working) {
                    Icon(AppIcons.ArrowBack, contentDescription = stringResource(Res.string.device_back))
                }
                FitText(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).semantics { heading() })
                InfoButton(InfoContent(title, listOf(stringResource(Res.string.location_info), stringResource(Res.string.location_precision_info))))
            }
            BoxWithConstraints(Modifier.weight(1f)) {
                // The words scroll in what is left of this at a large font, so the map keeps its part and Save stays in sight.
                val most = maxHeight * PANEL_PART
                Column(Modifier.fillMaxSize()) {
                    map(Modifier.weight(1f)) {
                        if (chosen) PickerLocateButton(onClick = tapLocate, contentDescription = locateWords, busy = locating)
                    }
                    Column(Modifier.fillMaxWidth().heightIn(max = most).padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            AreaStatus(state, onAction)
                            if (loc.cellChanges) InfoNote(stringResource(Res.string.location_cell_change))
                            loc.gnssCell?.takeIf { it != draft.cell }?.let { gnss ->
                                OutlinePillButton(stringResource(Res.string.location_use_gnss), onClick = { onUseGnss(gnss) }, enabled = canPick && !locating)
                            }
                            if (state.level.detailed) CountryField(state, onAction)
                        }
                        Spacer(Modifier.height(8.dp))
                        // It does not scroll away with the words, since it is the way on while Save waits.
                        if (!chosen) OutlinePillButton(locateWords, onClick = tapLocate, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp), enabled = locating || canPick)
                        PillButton(
                            // With no area left on the map the button takes the saved one off the sensor.
                            stringResource(if (chosen || loc.storedCell.isEmpty()) Res.string.location_save_area else Res.string.location_save),
                            onClick = {
                                onAction(DeviceConfigAction.SaveLocation)
                                onClose()
                            },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = canSave,
                            arrow = false,
                        )
                    }
                }
            }
        }
    }
}

/** The most of the page that the words below the map take. */
private const val PANEL_PART = 0.6f

/** One status line, read out as a cell is picked or a fix lands or fails, with the size of the area and the way to take it back. */
@Composable
private fun AreaStatus(state: DeviceConfigUiState, onAction: (DeviceConfigAction) -> Unit) {
    val loc = state.location
    val draft = loc.draft
    val status = when {
        state.phoneFix.locating -> Res.string.location_locating
        state.phoneFix.failed -> Res.string.location_fix_failed
        draft.needsFix -> Res.string.location_fresh_required
        else -> areaWords(loc) ?: Res.string.location_placement
    }
    // Clear goes under the words when both do not fit side by side, so no word breaks at a large font.
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
        Column {
            Text(stringResource(status), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            // The cell size in words. Detailed adds the H3 resolution and the cell id.
            val area = areaText(draft.resolution, state.level.detailed)
            val areaLine = if (!state.level.detailed && draft.country.isNotEmpty()) "$area · ${draft.country}" else area
            Text(areaLine, style = MaterialTheme.typography.labelMedium)
            if (state.level.detailed && draft.cell.isNotEmpty()) Text(draft.cell, style = MaterialTheme.typography.labelMedium)
        }
        if (draft.cell.isNotEmpty()) {
            TextButton(enabled = state.canPickArea && !state.phoneFix.locating, onClick = { onAction(DeviceConfigAction.ClearLocation) }) {
                Text(stringResource(Res.string.location_clear))
            }
        }
    }
}

/** The country code, at Detailed. Simple shows the one that was found after the area. */
@Composable
private fun CountryField(state: DeviceConfigUiState, onAction: (DeviceConfigAction) -> Unit) {
    val draft = state.location.draft
    OutlinedTextField(
        value = draft.country,
        onValueChange = { if (it.length <= 2) onAction(DeviceConfigAction.LocationCountry(it)) },
        label = { Text(stringResource(Res.string.location_country)) },
        // The hint turns into the reason when the code cannot be saved, and is read out then.
        isError = !countryValid(draft.country),
        supportingText = {
            Text(
                stringResource(if (countryValid(draft.country)) Res.string.location_country_info else Res.string.location_country_error),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        enabled = !state.location.working,
    )
}

/** The area of one cell at [resolution] in words, with the H3 resolution added at [detailed]. */
@Composable
private fun areaText(resolution: Int, detailed: Boolean): String {
    val area = LocationArea.label(resolution)
    val size = stringResource(
        when (area.unit) {
            LocationArea.Unit.KM2 -> Res.string.location_area_km2
            LocationArea.Unit.M2 -> Res.string.location_area_m2
        },
        area.value,
    )
    return if (detailed) stringResource(Res.string.location_area_detail, size, resolution) else size
}
