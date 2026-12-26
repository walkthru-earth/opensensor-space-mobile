package space.opensensor.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.DateRangePickerState
import androidx.compose.material3.DisplayMode
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import space.opensensor.designsystem.BodyText
import space.opensensor.designsystem.BrandCard
import space.opensensor.designsystem.CardGap
import space.opensensor.designsystem.Eyebrow
import space.opensensor.designsystem.FitText
import space.opensensor.designsystem.FloatingControl
import space.opensensor.designsystem.InfoButton
import space.opensensor.designsystem.InfoContent
import space.opensensor.designsystem.MinTouchTarget
import space.opensensor.designsystem.ScreenPadding
import space.opensensor.designsystem.cardSemantics
import space.opensensor.designsystem.listSeparator
import space.opensensor.designsystem.rangeText
import space.opensensor.designsystem.spokenList
import space.opensensor.permissions.AccessKind
import space.opensensor.permissions.AccessStatus
import space.opensensor.settings.DetailLevel
import space.opensensor.settings.resources.Res
import space.opensensor.settings.resources.info_settings_body1
import space.opensensor.settings.resources.info_settings_body2
import space.opensensor.settings.resources.level_detailed
import space.opensensor.settings.resources.level_developer
import space.opensensor.settings.resources.level_simple
import space.opensensor.settings.resources.settings_about_body
import space.opensensor.settings.resources.settings_detail_level
import space.opensensor.settings.resources.settings_fonts
import space.opensensor.settings.resources.settings_group_about
import space.opensensor.settings.resources.settings_group_data
import space.opensensor.settings.resources.settings_group_display
import space.opensensor.settings.resources.settings_group_permissions
import space.opensensor.settings.resources.settings_language_system
import space.opensensor.settings.resources.settings_level_detailed
import space.opensensor.settings.resources.settings_level_developer
import space.opensensor.settings.resources.settings_level_simple
import space.opensensor.settings.resources.settings_notices
import space.opensensor.settings.resources.settings_privacy_policy
import space.opensensor.settings.resources.settings_public_sensors
import space.opensensor.settings.resources.settings_public_sensors_body
import space.opensensor.settings.resources.settings_storage
import space.opensensor.settings.resources.settings_storage_body
import space.opensensor.settings.resources.settings_theme
import space.opensensor.settings.resources.settings_title
import space.opensensor.settings.resources.settings_units
import space.opensensor.settings.resources.settings_units_auto
import space.opensensor.settings.resources.storage_apply
import space.opensensor.settings.resources.storage_cancel
import space.opensensor.settings.resources.storage_clear
import space.opensensor.settings.resources.storage_clear_named
import space.opensensor.settings.resources.storage_history_cache
import space.opensensor.settings.resources.storage_map_cache
import space.opensensor.settings.resources.storage_megabytes
import space.opensensor.settings.resources.storage_not_cleared
import space.opensensor.settings.resources.storage_old_files
import space.opensensor.settings.resources.storage_old_files_all_dates
import space.opensensor.settings.resources.storage_old_files_confirm_body
import space.opensensor.settings.resources.storage_old_files_confirm_title
import space.opensensor.settings.resources.storage_old_files_count
import space.opensensor.settings.resources.storage_old_files_failed
import space.opensensor.settings.resources.storage_old_files_find
import space.opensensor.settings.resources.storage_old_files_find_named
import space.opensensor.settings.resources.storage_old_files_finding
import space.opensensor.settings.resources.storage_old_files_history_later
import space.opensensor.settings.resources.storage_old_files_info1
import space.opensensor.settings.resources.storage_old_files_info2
import space.opensensor.settings.resources.storage_old_files_info3
import space.opensensor.settings.resources.storage_old_files_kept
import space.opensensor.settings.resources.storage_old_files_may_return
import space.opensensor.settings.resources.storage_old_files_none
import space.opensensor.settings.resources.storage_old_files_not_removed
import space.opensensor.settings.resources.storage_old_files_pick_dates
import space.opensensor.settings.resources.storage_old_files_remove
import space.opensensor.settings.resources.storage_old_files_remove_failed
import space.opensensor.settings.resources.storage_old_files_remove_named
import space.opensensor.settings.resources.storage_old_files_removed
import space.opensensor.settings.resources.storage_old_files_removed_none
import space.opensensor.settings.resources.storage_old_files_summary
import space.opensensor.settings.resources.storage_old_files_unreadable
import space.opensensor.settings.resources.storage_removed_files
import space.opensensor.settings.resources.storage_removed_files_again
import space.opensensor.settings.resources.storage_removed_files_confirm_body
import space.opensensor.settings.resources.storage_removed_files_confirm_title
import space.opensensor.settings.resources.storage_sensor_files
import space.opensensor.settings.resources.storage_temporary
import space.opensensor.settings.resources.theme_dark
import space.opensensor.settings.resources.theme_light
import space.opensensor.settings.resources.theme_system
import space.opensensor.settings.resources.units_auto
import space.opensensor.settings.resources.units_imperial
import space.opensensor.settings.resources.units_metric
import space.opensensor.strings.resources.info_privacy
import space.opensensor.strings.resources.setting_not_saved
import space.opensensor.units.UnitSystem
import space.opensensor.strings.resources.Res as SharedRes

/** The Settings title, also the tab label on iOS. */
@Composable
fun settingsTitle(): String = stringResource(Res.string.settings_title)

/**
 * The Settings screen for both apps. The detail level, the units, the
 * one switch for Discover network use (AGENTS.md boundary) and About. Everything else the user can
 * change lives on the device and is edited from the device's own screens.
 *
 * [appVersion] is the host's version name. [automaticUnits] is what Automatic resolves to on this
 * phone now (METRIC or IMPERIAL). Device UTC is automatic on every connection.
 * [libraryList] returns the library list the host app's build generated, shown under *About and help*,
 * *Third-party notices* (build-logic LibraryNotices.kt). [privacyPolicy] is where *Privacy policy*
 * under *About and help* leads. Both hosts keep the default, the configured value. [infoButton] lets the host
 * reuse its own info affordance. [language] is how this platform changes the app language, null
 * hides the row. [permissions] are the states of the Permissions row, empty hides it, and
 * [onOpenPermissions] opens the phone's settings.
 */
@Composable
fun SettingsScreen(
    controller: SettingsController,
    appVersion: String,
    automaticUnits: UnitSystem,
    libraryList: suspend () -> String,
    modifier: Modifier = Modifier,
    privacyPolicy: PrivacyPolicy = PrivacyPolicy.Configured,
    infoButton: @Composable (title: String, body: List<String>, modifier: Modifier) -> Unit = { t, b, m -> InfoButton(InfoContent(t, b), m) },
    language: LanguageControl? = null,
    permissions: Map<AccessKind, AccessStatus> = emptyMap(),
    onOpenPermissions: () -> Unit = {},
) {
    SettingsContent(controller, appVersion, automaticUnits, libraryList, modifier, privacyPolicy, infoButton, language, permissions, onOpenPermissions, SUPPORT_EMAIL)
}

/** [SettingsScreen] with the support address as a value, so a test can show both cases. */
@Composable
internal fun SettingsContent(
    controller: SettingsController,
    appVersion: String,
    automaticUnits: UnitSystem,
    libraryList: suspend () -> String,
    modifier: Modifier,
    privacyPolicy: PrivacyPolicy,
    infoButton: @Composable (title: String, body: List<String>, modifier: Modifier) -> Unit,
    language: LanguageControl?,
    permissions: Map<AccessKind, AccessStatus>,
    onOpenPermissions: () -> Unit,
    supportEmail: String,
) {
    val stored by controller.prefs.collectAsState()
    val notSaved by controller.notSaved.collectAsState()
    val colors = MaterialTheme.colorScheme
    val title = settingsTitle()
    val infoBody = listOfNotNull(
        stringResource(Res.string.info_settings_body1),
        stringResource(Res.string.info_settings_body2),
    )
    Column(modifier.fillMaxSize().background(colors.background)) {
        TopAppBar(
            colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.background),
            title = { FitText(title, Modifier.semantics { heading() }) },
            actions = { infoButton(title, infoBody, Modifier) },
        )
        // Nothing until the store is read once, so no control shows a default it might not hold.
        val prefs = stored ?: return@Column
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = ScreenPadding)
                .padding(top = 8.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(CardGap),
        ) {
            GroupTitle(stringResource(Res.string.settings_group_display))
            if (language != null) {
                BrandCard {
                    LanguageRow(language)
                    if (notSaved == SettingChoice.LANGUAGE) NotSaved()
                    if (language is LanguageControl.SystemPage) Caption(stringResource(Res.string.settings_language_system), top = 0.dp)
                }
            }
            BrandCard {
                Choice(
                    label = stringResource(Res.string.settings_theme),
                    options = ThemeChoice.entries,
                    selected = prefs.theme,
                    optionLabel = { stringResource(themeLabel(it)) },
                    onSelect = controller::setTheme,
                )
                if (notSaved == SettingChoice.THEME) NotSaved()
            }
            BrandCard {
                Choice(
                    label = stringResource(Res.string.settings_units),
                    options = UnitSystem.entries,
                    selected = prefs.unitSystem,
                    optionLabel = { stringResource(unitLabel(it)) },
                    onSelect = controller::setUnitSystem,
                )
                if (notSaved == SettingChoice.UNITS) NotSaved()
                if (prefs.unitSystem == UnitSystem.AUTO) {
                    Caption(stringResource(Res.string.settings_units_auto, stringResource(unitLabel(automaticUnits))))
                }
            }
            BrandCard {
                Choice(
                    label = stringResource(Res.string.settings_detail_level),
                    options = DetailLevel.entries,
                    selected = prefs.detailLevel,
                    optionLabel = { stringResource(levelLabel(it)) },
                    onSelect = controller::setDetailLevel,
                )
                if (notSaved == SettingChoice.DETAIL_LEVEL) NotSaved()
                Caption(stringResource(levelCaption(prefs.detailLevel)))
            }
            GroupTitle(stringResource(Res.string.settings_group_data))
            BrandCard {
                PublicSensorsRow(prefs.showPublicSensors, controller::setShowPublicSensors)
                if (notSaved == SettingChoice.PUBLIC_SENSORS) NotSaved()
                Caption(stringResource(Res.string.settings_public_sensors_body), top = 0.dp)
            }
            if (controller.hasStorage) StorageCard(controller, infoButton)
            if (permissions.isNotEmpty()) {
                GroupTitle(stringResource(Res.string.settings_group_permissions))
                BrandCard { PermissionsRow(permissions, onOpenPermissions) }
            }
            GroupTitle(stringResource(Res.string.settings_group_about))
            About(appVersion, libraryList, privacyPolicy, supportEmail)
        }
    }
}

/** The heading over a group of cards. */
@Composable
private fun GroupTitle(text: String) {
    FitText(text, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 4.dp).semantics { heading() })
}

/** A titled single choice row. Signal blue marks only the selected segment. */
@Composable
private fun <T> Choice(label: String, options: List<T>, selected: T, optionLabel: @Composable (T) -> String, onSelect: (T) -> Unit) {
    Eyebrow(label, heading = true)
    Spacer(Modifier.height(8.dp))
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { i, option ->
            SegmentedButton(
                selected = option == selected,
                onClick = { onSelect(option) },
                shape = FloatingControl.segmentShape(i, options.size),
                colors = FloatingControl.segmentedColors(),
                label = { FitText(optionLabel(option)) },
            )
        }
    }
}

/** The whole row toggles and reads as one switch with its state, with a touch target of at least [MinTouchTarget]. */
@Composable
private fun PublicSensorsRow(on: Boolean, onChange: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = MinTouchTarget)
            .toggleable(value = on, onValueChange = onChange, role = Role.Switch),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FitText(stringResource(Res.string.settings_public_sensors), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        Switch(
            checked = on,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedTrackColor = FloatingControl.Selected,
                checkedThumbColor = FloatingControl.OnSelected,
                checkedBorderColor = FloatingControl.Selected,
                uncheckedTrackColor = colors.surface,
                uncheckedThumbColor = colors.outline,
                uncheckedBorderColor = colors.outline,
            ),
        )
    }
}

/** Usage per storage class, clear actions for the two rebuildable caches (#61), and the old format cleanup. */
@Composable
private fun StorageCard(controller: SettingsController, infoButton: @Composable (title: String, body: List<String>, modifier: Modifier) -> Unit) {
    val usage by controller.storageUsage.collectAsState()
    val clearing by controller.clearing.collectAsState()
    val notCleared by controller.notCleared.collectAsState()
    // Measured each time the card shows, so a sync or a clear elsewhere is reflected.
    val savedSensors by controller.savedSensorsOpen.collectAsState()
    LaunchedEffect(controller, savedSensors) { controller.refreshStorage() }
    BrandCard {
        Eyebrow(stringResource(Res.string.settings_storage), heading = true)
        val sizes = usage ?: return@BrandCard
        StorageRow(stringResource(Res.string.storage_sensor_files), sizes.sensorFilesBytes)
        StorageRow(stringResource(Res.string.storage_history_cache), sizes.historyCacheBytes, !clearing, controller::clearHistoryCache)
        if (notCleared == StorageClear.HISTORY_CACHE) Problem(stringResource(Res.string.storage_not_cleared))
        StorageRow(stringResource(Res.string.storage_map_cache), sizes.mapCacheBytes, !clearing, controller::clearMapCache)
        if (notCleared == StorageClear.MAP_CACHE) Problem(stringResource(Res.string.storage_not_cleared))
        StorageRow(stringResource(Res.string.storage_temporary), sizes.temporaryBytes)
        if (savedSensors) {
            OldFilesRow(controller, !clearing, infoButton)
            RemovedFilesRow(controller, !clearing)
            if (notCleared == StorageClear.REMOVED_FILES) NotSaved()
        }
        Caption(stringResource(Res.string.settings_storage_body), top = 4.dp)
    }
}

/**
 * The phone only cleanup of old format sensor files. Find runs a dry run over the chosen UTC dates,
 * Remove asks once and then removes what the dry run counted. Nothing reaches the device.
 */
@Composable
private fun OldFilesRow(
    controller: SettingsController,
    enabled: Boolean,
    infoButton: @Composable (title: String, body: List<String>, modifier: Modifier) -> Unit,
) {
    val state by controller.oldFiles.collectAsState()
    val chosen by controller.oldFilesDates.collectAsState()
    val archiveDays by controller.archiveDays.collectAsState()
    var confirm by rememberSaveable { mutableStateOf(false) }
    var pickDates by rememberSaveable { mutableStateOf(false) }
    val label = stringResource(Res.string.storage_old_files)
    val info = listOf(
        stringResource(Res.string.storage_old_files_info1),
        stringResource(Res.string.storage_old_files_info2),
        stringResource(Res.string.storage_old_files_info3),
    )
    val found = (state as? OldFilesState.Found)?.plan?.takeIf { it.files > 0 }
    val pickDatesLabel = stringResource(Res.string.storage_old_files_pick_dates)
    val dates = chosen?.text()
    val findLabel = stringResource(Res.string.storage_old_files_find_named)
    val removeLabel = stringResource(Res.string.storage_old_files_remove_named)
    ActionRow { text ->
        // The name and its status lines read as one sentence, a target of at least MinTouchTarget. The
        // info button keeps its own focus stop.
        Column(text.heightIn(min = MinTouchTarget).cardSemantics(), verticalArrangement = Arrangement.Center) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                FitText(label, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyLarge)
                infoButton(label, info, Modifier)
            }
            for (line in oldFilesStatus(state)) {
                BodyText(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (found != null) {
            TextButton(onClick = { confirm = true }, enabled = enabled, modifier = Modifier.semantics { contentDescription = removeLabel }) {
                FitText(stringResource(Res.string.storage_old_files_remove))
            }
        } else {
            // Without chosen dates Find asks for them first.
            TextButton(onClick = { if (chosen == null) pickDates = true else controller.findOldFiles() }, enabled = enabled && !state.busy, modifier = Modifier.semantics { contentDescription = findLabel }) {
                FitText(stringResource(Res.string.storage_old_files_find))
            }
        }
    }
    // Read as the dates it shows, then what it does. The visible words come first, so Voice Control
    // and Voice Access find it by them.
    val datesName = spokenList(listOfNotNull(dates, pickDatesLabel), listSeparator())
    TextButton(
        onClick = { pickDates = true },
        enabled = enabled && !state.busy,
        modifier = Modifier.semantics { contentDescription = datesName },
    ) {
        FitText(dates ?: pickDatesLabel)
    }
    if (confirm && found != null) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { BodyText(stringResource(Res.string.storage_old_files_confirm_title), heading = true) },
            // The dates of the count itself, so the question names what goes.
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    BodyText(found.dates.text(), style = LocalTextStyle.current.copy(fontWeight = FontWeight.SemiBold))
                    BodyText(stringResource(Res.string.storage_old_files_confirm_body, fileCount(found.files), megabytes(found.bytes)))
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    controller.removeOldFiles()
                }) { FitText(stringResource(Res.string.storage_old_files_remove)) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { FitText(stringResource(Res.string.storage_cancel)) } },
        )
    }
    if (pickDates) {
        OldFilesDates((chosen as? OldFilesChoice.Days)?.range, pickableDays(archiveDays), onDismiss = { pickDates = false }, onChoose = {
            pickDates = false
            controller.setOldFilesDates(it)
        })
    }
}

/**
 * The files removed from this phone that sync skips, shown only when there are some. Download again
 * asks once, then forgets them, so the next sync downloads them when a sensor still has them.
 */
@Composable
private fun RemovedFilesRow(controller: SettingsController, enabled: Boolean) {
    val removed by controller.removedFiles.collectAsState()
    var confirm by rememberSaveable { mutableStateOf(false) }
    if (removed <= 0) return
    val title = stringResource(Res.string.storage_removed_files)
    ActionRow { text ->
        Column(text.heightIn(min = MinTouchTarget).cardSemantics(), verticalArrangement = Arrangement.Center) {
            FitText(title, style = MaterialTheme.typography.bodyLarge)
            FitText(fileCount(removed), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // The visible words first, then what they act on.
        val againLabel = stringResource(Res.string.storage_removed_files_again)
        val again = spokenList(listOf(againLabel, title), listSeparator())
        TextButton(onClick = { confirm = true }, enabled = enabled, modifier = Modifier.semantics { contentDescription = again }) {
            FitText(againLabel)
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { BodyText(stringResource(Res.string.storage_removed_files_confirm_title), heading = true) },
            text = { BodyText(stringResource(Res.string.storage_removed_files_confirm_body, fileCount(removed))) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    controller.downloadRemovedAgain()
                }) { FitText(stringResource(Res.string.storage_removed_files_again)) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { FitText(stringResource(Res.string.storage_cancel)) } },
        )
    }
}

/** The status lines under Old format files. A partial removal says what stayed and why. */
@Composable
private fun oldFilesStatus(state: OldFilesState): List<String> = when (state) {
    OldFilesState.Idle -> emptyList()
    OldFilesState.Finding -> listOf(stringResource(Res.string.storage_old_files_finding))
    is OldFilesState.Found -> buildList {
        when {
            state.plan.files > 0 -> add(stringResource(Res.string.storage_old_files_summary, fileCount(state.plan.files), megabytes(state.plan.bytes)))
            // Unreadable files may be old too, so the card never says none were found.
            state.plan.skipped == 0 -> add(stringResource(Res.string.storage_old_files_none))
        }
        if (state.plan.skipped > 0) add(stringResource(Res.string.storage_old_files_unreadable, fileCount(state.plan.skipped)))
    }
    is OldFilesState.Removing -> listOf(stringResource(Res.string.storage_old_files_summary, fileCount(state.plan.files), megabytes(state.plan.bytes)))
    is OldFilesState.Removed -> removedStatus(state.result)
    OldFilesState.Failed -> listOf(stringResource(Res.string.storage_old_files_failed))
    OldFilesState.RemoveFailed -> listOf(stringResource(Res.string.storage_old_files_remove_failed))
}

@Composable
private fun removedStatus(result: OldFilesResult): List<String> = removedLines(result).map { line ->
    when (line) {
        RemovedLine.Removed -> stringResource(Res.string.storage_old_files_removed, fileCount(result.removed), megabytes(result.bytes))
        RemovedLine.NoneRemoved -> stringResource(Res.string.storage_old_files_removed_none)
        RemovedLine.NotRemoved -> stringResource(Res.string.storage_old_files_not_removed, fileCount(result.failed))
        RemovedLine.Kept -> stringResource(Res.string.storage_old_files_kept, fileCount(result.kept))
        RemovedLine.MayReturn -> pluralStringResource(Res.plurals.storage_old_files_may_return, result.mayReturn, result.mayReturn)
        RemovedLine.HistoryLater -> stringResource(Res.string.storage_old_files_history_later)
    }
}

/** The status lines after a removal, in order. */
internal enum class RemovedLine { Removed, NoneRemoved, NotRemoved, Kept, MayReturn, HistoryLater }

/** What went, what stayed and why. */
internal fun removedLines(result: OldFilesResult): List<RemovedLine> = buildList {
    if (result.removed > 0) {
        add(RemovedLine.Removed)
    } else if (result.mayReturn == 0) {
        add(RemovedLine.NoneRemoved)
    }
    if (result.mayReturn > 0) add(RemovedLine.MayReturn)
    if (result.failed > 0) add(RemovedLine.NotRemoved)
    if (result.kept > 0) add(RemovedLine.Kept)
    if (result.rebuildFailed) add(RemovedLine.HistoryLater)
}

@Composable
private fun fileCount(n: Int): String = pluralStringResource(Res.plurals.storage_old_files_count, n, n)

/** The whole range the calendar has selected, null while an end is missing. */
private fun DateRangePickerState.range(): OldFilesRange? {
    val from = selectedStartDateMillis?.floorDiv(DAY_MS) ?: return null
    val to = selectedEndDateMillis?.floorDiv(DAY_MS) ?: return null
    return if (from <= to) OldFilesRange(from, to) else null
}

/** The chosen dates in words, the range or all dates. */
@Composable
private fun OldFilesChoice.text(): String = when (this) {
    OldFilesChoice.EveryDate -> stringResource(Res.string.storage_old_files_all_dates)
    is OldFilesChoice.Days -> rangeText(isoDate(range.fromEpochDay), isoDate(range.toEpochDay))
}

/**
 * A UTC date range picker over [days], or over any day when null. Apply gives a whole valid range and
 * is off without one. Only All dates gives [OldFilesChoice.EveryDate], and leaving gives nothing.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OldFilesDates(range: OldFilesRange?, days: LongRange?, onDismiss: () -> Unit, onChoose: (OldFilesChoice) -> Unit) {
    val shown = range?.takeIf { days == null || (it.fromEpochDay in days && it.toEpochDay in days) }
    val selectable = days?.let {
        val years = yearOf(it.first)..yearOf(it.last)
        object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis.floorDiv(DAY_MS) in it

            override fun isSelectableYear(year: Int) = year in years
        }
    }
    val state = if (days != null && selectable != null) {
        rememberLatinDateRangePickerState(
            startMillis = shown?.let { it.fromEpochDay * DAY_MS },
            endMillis = shown?.let { it.toEpochDay * DAY_MS },
            displayedMonthMillis = (shown?.fromEpochDay ?: days.last) * DAY_MS,
            yearRange = yearOf(days.first)..yearOf(days.last),
            selectableDates = selectable,
        )
    } else {
        rememberLatinDateRangePickerState(
            startMillis = shown?.let { it.fromEpochDay * DAY_MS },
            endMillis = shown?.let { it.toEpochDay * DAY_MS },
        )
    }
    val formatter = remember { latinDatePickerFormatter() }
    val title = @Composable { FitText(stringResource(Res.string.storage_old_files_pick_dates), Modifier.padding(start = 24.dp, top = 16.dp)) }
    val typing = state.displayMode == DisplayMode.Input
    val format = TypedDateFormat.of(localDatePattern())
    val draft = rememberDateRangeDraft(state, format, typing)
    val chosen = if (typing) typedDates(format, draft.start, draft.end, state::offers).range else state.range()
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(enabled = chosen != null, onClick = { chosen?.let { onChoose(OldFilesChoice.Days(it)) } }) { FitText(stringResource(Res.string.storage_apply)) }
        },
        dismissButton = {
            // Android's date picker dialog lays the content of one slot on top of each other.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { onChoose(OldFilesChoice.EveryDate) }) { FitText(stringResource(Res.string.storage_old_files_all_dates)) }
                TextButton(onClick = onDismiss) { FitText(stringResource(Res.string.storage_cancel)) }
            }
        },
    ) {
        if (typing) {
            DateRangeEntry(state, draft, format, formatter, title)
        } else {
            DateRangePicker(state, dateFormatter = formatter, title = title, headline = {
                DateRangeHeadline(state.selectedStartDateMillis, state.selectedEndDateMillis, state, formatter, Modifier.padding(start = 24.dp, end = 12.dp, bottom = 12.dp))
            })
        }
    }
}

internal const val DAY_MS = 86_400_000L

/** A text beside its button, or above it at large text, where the button would leave the text too little width. */
@Composable
private fun ActionRow(content: @Composable (text: Modifier) -> Unit) {
    if (LocalDensity.current.fontScale >= STACKED_FONT_SCALE) {
        Column(Modifier.fillMaxWidth()) { content(Modifier.fillMaxWidth()) }
    } else {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { content(Modifier.weight(1f)) }
    }
}

/** From this font scale a row stacks. */
private const val STACKED_FONT_SCALE = 1.5f

@Composable
private fun StorageRow(label: String, bytes: Long, enabled: Boolean = true, onClear: (() -> Unit)? = null) {
    ActionRow { text ->
        // "Sensor files, 12.3 MB" as one focus stop of at least MinTouchTarget. The clear button stays its own.
        Column(text.heightIn(min = MinTouchTarget).cardSemantics(), verticalArrangement = Arrangement.Center) {
            FitText(label, style = MaterialTheme.typography.bodyLarge)
            FitText(
                stringResource(Res.string.storage_megabytes, megabytes(bytes)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (onClear != null) {
            val description = stringResource(Res.string.storage_clear_named, label)
            TextButton(onClick = onClear, enabled = enabled, modifier = Modifier.semantics { contentDescription = description }) {
                FitText(stringResource(Res.string.storage_clear))
            }
        }
    }
}

@Composable
private fun About(appVersion: String, libraryList: suspend () -> String, privacyPolicy: PrivacyPolicy, supportEmail: String) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.padding(horizontal = 4.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (supportEmail.isNotBlank()) HelpRow(supportEmail, appVersion)
        BodyText(stringResource(Res.string.settings_about_body, appVersion), style = MaterialTheme.typography.bodySmall, color = muted)
        BodyText(stringResource(SharedRes.string.info_privacy), style = MaterialTheme.typography.bodySmall, color = muted)
        BodyText(stringResource(Res.string.settings_fonts), style = MaterialTheme.typography.bodySmall, color = muted)
        val uriHandler = LocalUriHandler.current
        var policy by rememberSaveable { mutableStateOf(false) }
        TextButton(
            onClick = {
                when (privacyPolicy) {
                    PrivacyPolicy.Bundled -> policy = true
                    is PrivacyPolicy.Published -> runCatching { uriHandler.openUri(privacyPolicy.url) }.onFailure { policy = true }
                }
            },
            modifier = Modifier.heightIn(min = MinTouchTarget),
        ) {
            FitText(stringResource(Res.string.settings_privacy_policy))
        }
        if (policy) PrivacyPolicySheet(published = privacyPolicy is PrivacyPolicy.Published, onDismiss = { policy = false })
        var notices by rememberSaveable { mutableStateOf(false) }
        TextButton(onClick = { notices = true }, modifier = Modifier.heightIn(min = MinTouchTarget)) {
            FitText(stringResource(Res.string.settings_notices))
        }
        if (notices) NoticesSheet(libraryList, onDismiss = { notices = false })
    }
}

/** Under a control that shows its stored value again after a failed save. */
@Composable
private fun NotSaved() = Problem(stringResource(SharedRes.string.setting_not_saved))

/** One line under what failed, read out when it appears. */
@Composable
private fun Problem(text: String) {
    BodyText(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.padding(vertical = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun Caption(text: String, top: Dp = 8.dp) {
    BodyText(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = top),
    )
}

internal fun levelLabel(level: DetailLevel): StringResource = when (level) {
    DetailLevel.SIMPLE -> Res.string.level_simple
    DetailLevel.DETAILED -> Res.string.level_detailed
    DetailLevel.DEVELOPER -> Res.string.level_developer
}

internal fun levelCaption(level: DetailLevel): StringResource = when (level) {
    DetailLevel.SIMPLE -> Res.string.settings_level_simple
    DetailLevel.DETAILED -> Res.string.settings_level_detailed
    DetailLevel.DEVELOPER -> Res.string.settings_level_developer
}

private fun themeLabel(theme: ThemeChoice): StringResource = when (theme) {
    ThemeChoice.SYSTEM -> Res.string.theme_system
    ThemeChoice.LIGHT -> Res.string.theme_light
    ThemeChoice.DARK -> Res.string.theme_dark
}

internal fun unitLabel(system: UnitSystem): StringResource = when (system) {
    UnitSystem.AUTO -> Res.string.units_auto
    UnitSystem.METRIC -> Res.string.units_metric
    UnitSystem.IMPERIAL -> Res.string.units_imperial
}
