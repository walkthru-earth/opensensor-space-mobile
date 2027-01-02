package space.opensensor.files

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.StateFlow
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import space.opensensor.data.ManifestState
import space.opensensor.data.SyncProgress
import space.opensensor.data.ble.TransportKind
import space.opensensor.data.sync.FileSyncState
import space.opensensor.data.sync.ManifestEntry
import space.opensensor.data.sync.SyncPlan
import space.opensensor.designsystem.AppIcons
import space.opensensor.designsystem.BodyText
import space.opensensor.designsystem.BrandCard
import space.opensensor.designsystem.CardGap
import space.opensensor.designsystem.CardTone
import space.opensensor.designsystem.Eyebrow
import space.opensensor.designsystem.FitText
import space.opensensor.designsystem.FloatingActionSlot
import space.opensensor.designsystem.FloatingTextButton
import space.opensensor.designsystem.MascotGuide
import space.opensensor.designsystem.MonoFamily
import space.opensensor.designsystem.OutlinePillButton
import space.opensensor.designsystem.PeacockExpression
import space.opensensor.designsystem.PeacockIcon
import space.opensensor.designsystem.ScreenPadding
import space.opensensor.designsystem.ThingTopBar
import space.opensensor.designsystem.appLocale
import space.opensensor.designsystem.drawnParts
import space.opensensor.designsystem.headingSemantics
import space.opensensor.designsystem.listSeparator
import space.opensensor.designsystem.mono
import space.opensensor.designsystem.readsPlain
import space.opensensor.designsystem.rememberNowMillis
import space.opensensor.designsystem.spokenList
import space.opensensor.designsystem.touchTarget
import space.opensensor.files.resources.Res
import space.opensensor.files.resources.file_invalid
import space.opensensor.files.resources.file_metrics_named
import space.opensensor.files.resources.file_mismatch
import space.opensensor.files.resources.file_not_synced
import space.opensensor.files.resources.file_partial
import space.opensensor.files.resources.file_removed
import space.opensensor.files.resources.file_share_named
import space.opensensor.files.resources.file_sync_named
import space.opensensor.files.resources.file_syncing
import space.opensensor.files.resources.file_time_further
import space.opensensor.files.resources.files_all_synced_body
import space.opensensor.files.resources.files_bytes_of
import space.opensensor.files.resources.files_dev_summary
import space.opensensor.files.resources.files_empty_title
import space.opensensor.files.resources.files_export_failed
import space.opensensor.files.resources.files_export_no_space
import space.opensensor.files.resources.files_export_skipped
import space.opensensor.files.resources.files_frame_mismatch
import space.opensensor.files.resources.files_group_benchmarks
import space.opensensor.files.resources.files_group_boot
import space.opensensor.files.resources.files_group_count
import space.opensensor.files.resources.files_group_legacy
import space.opensensor.files.resources.files_group_root
import space.opensensor.files.resources.files_group_thing
import space.opensensor.files.resources.files_group_unrecognised
import space.opensensor.files.resources.files_group_unsynced
import space.opensensor.files.resources.files_group_utc_day
import space.opensensor.files.resources.files_group_utc_folders
import space.opensensor.files.resources.files_in_archive
import space.opensensor.files.resources.files_last_sync
import space.opensensor.files.resources.files_list_failed_detail
import space.opensensor.files.resources.files_list_failed_simple
import space.opensensor.files.resources.files_listed
import space.opensensor.files.resources.files_maybe_track_body
import space.opensensor.files.resources.files_maybe_track_title
import space.opensensor.files.resources.files_more
import space.opensensor.files.resources.files_no_daily
import space.opensensor.files.resources.files_none_detailed
import space.opensensor.files.resources.files_none_simple
import space.opensensor.files.resources.files_none_simple_recording
import space.opensensor.files.resources.files_of_total
import space.opensensor.files.resources.files_recovered
import space.opensensor.files.resources.files_refresh
import space.opensensor.files.resources.files_refresh_failed
import space.opensensor.files.resources.files_refresh_failed_simple
import space.opensensor.files.resources.files_refreshing
import space.opensensor.files.resources.files_resumed
import space.opensensor.files.resources.files_save_zip
import space.opensensor.files.resources.files_share_all
import space.opensensor.files.resources.files_share_daily
import space.opensensor.files.resources.files_share_zip
import space.opensensor.files.resources.files_stop
import space.opensensor.files.resources.files_sync_all
import space.opensensor.files.resources.files_syncing
import space.opensensor.files.resources.files_tap_refresh
import space.opensensor.files.resources.files_title
import space.opensensor.files.resources.files_track_body
import space.opensensor.files.resources.files_track_title
import space.opensensor.settings.DetailLevel
import space.opensensor.strings.rememberAgoFormatter
import space.opensensor.strings.resources.action_back
import space.opensensor.strings.resources.action_cancel
import space.opensensor.strings.resources.action_try_again
import space.opensensor.strings.resources.perm_continue
import space.opensensor.strings.resources.scan_files
import space.opensensor.strings.resources.sync_action
import space.opensensor.strings.resources.sync_all_here
import space.opensensor.strings.resources.sync_listing
import space.opensensor.strings.resources.sync_some_failed
import space.opensensor.strings.resources.Res as SharedRes

/** What a connected sensor adds to the screen, its listing and the sync. Android only for now. */
data class DeviceFiles(
    val ready: Boolean,
    val manifest: ManifestState,
    val plan: SyncPlan?,
    val sync: SyncProgress,
    /** `DeviceStatus.savesRows` of this sensor, false while its status is not known. */
    val savesRows: Boolean = false,
)

/** The line for a sensor with no file. It promises a file only while the sensor says it saves its rows. */
internal fun noFilesText(detailed: Boolean, savesRows: Boolean): StringResource = when {
    detailed -> Res.string.files_none_detailed
    savesRows -> Res.string.files_none_simple_recording
    else -> Res.string.files_none_simple
}

/** Requests the screen sends to the device session. */
sealed interface DeviceFilesAction {
    data object Refresh : DeviceFilesAction
    data object SyncAll : DeviceFilesAction
    data class SyncOne(val name: String) : DeviceFilesAction
    data object CancelSync : DeviceFilesAction
}

/** The extra rows a platform puts in the overflow menu. [close] dismisses the menu. */
typealias MenuItems = @Composable ColumnScope.(close: () -> Unit) -> Unit

/**
 * The Files screen for Android and iOS (docs/screens.md, Files). Without a [device] it lists the phone
 * archive, grouped by local day, with the inspector and every export. With one it shows the sensor's
 * listing, each file's sync state, and the sync controls. Platform pieces (the link banner, the
 * chart, background sync) come in through the slots. [onBack] returns to the Station page.
 */
@Composable
fun FilesScreen(
    controller: FilesController,
    level: DetailLevel,
    onOpenFileMetrics: (thing: String, name: String) -> Unit,
    device: DeviceFiles? = null,
    onDeviceAction: (DeviceFilesAction) -> Unit = {},
    onBack: (() -> Unit)? = null,
    /** Wraps a sync start, Android asks for the notification permission there. */
    guard: (() -> Unit) -> Unit = { it() },
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
    /** The active byte pipe, shown as a chip from the Detailed level. */
    transport: TransportKind? = null,
    banner: (@Composable () -> Unit)? = null,
    chart: (@Composable () -> Unit)? = null,
    /** Shown while no sensor is connected and there is no listing, before the archive groups. */
    idleHint: String? = null,
    menuLead: MenuItems? = null,
    menuTail: MenuItems? = null,
    /** Live transfer bytes collected only by the progress card. Without it, [device] supplies the snapshot. */
    progress: StateFlow<SyncProgress>? = null,
    /** What the page calls the one sensor whose files it lists. */
    sensor: String? = null,
    /** What to call each Thing in a list of several sensors, by Thing UUID. */
    sensors: Map<String, String> = emptyMap(),
) {
    val state by controller.state.collectAsState()
    val presenter = rememberScreenPresenter(controller)
    val zone = rememberSystemTimeZone()

    LaunchedEffect(controller) {
        controller.messages.collect { m ->
            snackbar.showSnackbar(
                when (m) {
                    FilesMessage.NoDaily -> getString(Res.string.files_no_daily)
                    FilesMessage.ExportFailed -> getString(Res.string.files_export_failed)
                    FilesMessage.NoSpace -> getString(Res.string.files_export_no_space)
                    is FilesMessage.Skipped -> getPluralString(Res.plurals.files_export_skipped, m.count, m.count)
                },
                duration = m.duration,
            )
        }
    }

    val plan = device?.plan
    val manifest = device?.manifest ?: ManifestState.Idle
    val listing = manifest.last
    val ready = device?.ready == true
    val sync = device?.sync ?: SyncProgress()
    val groups = remember(plan, listing, state.records, state.owner, zone) {
        if (listing != null && plan != null) {
            FileGrouping.group(plan.entries.map { it to state.owner }, zone)
        } else {
            FileGrouping.group(FilesController.archiveItems(state.shown), zone)
        }
    }
    // One sensor alone needs no name on each day.
    val whose = sensors.takeIf { it.size > 1 }.orEmpty()
    // Below Detailed there is no Refresh, so Sync always stands there to ask the sensor again.
    val asks = ready && !level.detailed && !manifest.isLoading
    var menu by remember { mutableStateOf(false) }

    state.trackQuestion?.let { TrackDialog(it, controller::answerTrack) }

    Scaffold(
        topBar = {
            ThingTopBar(
                title = { Text(stringResource(Res.string.files_title), modifier = Modifier.headingSemantics()) },
                onBack = onBack,
                backLabel = stringResource(SharedRes.string.action_back),
                // The pipe is a detail. Simple never names Bluetooth or Wi-Fi.
                transport = transport.takeIf { level.detailed },
                subtitle = {
                    sensor?.let { FitText(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    Text(
                        stringResource(Res.string.files_in_archive, state.shown.size, formatBytes(state.archivedBytes)),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                actions = {
                    // Sync reads the list by itself, so reading it alone is a detail.
                    if (device != null && level.detailed) {
                        IconButton(onClick = { onDeviceAction(DeviceFilesAction.Refresh) }, enabled = ready && !manifest.isLoading) {
                            Icon(AppIcons.Refresh, contentDescription = stringResource(Res.string.files_refresh))
                        }
                    }
                    if (presenter != null || menuLead != null || menuTail != null) {
                        IconButton(onClick = { menu = true }) { Icon(AppIcons.MoreVert, contentDescription = stringResource(Res.string.files_more)) }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            val close = { menu = false }
                            val hasFiles = state.shown.isNotEmpty() && !state.exporting
                            if (menuLead != null) {
                                menuLead(close)
                                HorizontalDivider()
                            }
                            if (presenter != null) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(Res.string.files_share_zip)) },
                                    leadingIcon = { Icon(AppIcons.IosShare, contentDescription = null) },
                                    enabled = hasFiles,
                                    onClick = { close(); controller.shareZip(presenter) },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(Res.string.files_save_zip)) },
                                    leadingIcon = { Icon(AppIcons.Download, contentDescription = null) },
                                    enabled = hasFiles,
                                    onClick = { close(); controller.saveZip(presenter) },
                                )
                                DropdownMenuItem(
                                    text = { Text(pluralStringResource(Res.plurals.files_share_all, state.shown.size, state.shown.size)) },
                                    enabled = hasFiles,
                                    onClick = { close(); controller.shareAll(presenter) },
                                )
                                if (state.dailyAvailable) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(Res.string.files_share_daily)) },
                                        leadingIcon = { Icon(AppIcons.IosShare, contentDescription = null) },
                                        enabled = hasFiles,
                                        onClick = { close(); controller.shareDaily(presenter) },
                                    )
                                }
                            }
                            menuTail?.invoke(this, close)
                        }
                    }
                },
            )
        },
        bottomBar = {
            when {
                sync.running -> FloatingActionSlot {
                    FloatingTextButton(
                        text = stringResource(Res.string.files_stop),
                        onClick = { onDeviceAction(DeviceFilesAction.CancelSync) },
                        primary = false,
                        icon = { Icon(AppIcons.Stop, contentDescription = null) },
                    )
                }
                plan != null && plan.missingCount > 0 && ready -> FloatingActionSlot {
                    FloatingTextButton(
                        text = pluralStringResource(Res.plurals.files_sync_all, plan.missingCount, plan.missingCount, formatBytes(plan.missingBytes)),
                        onClick = { guard { onDeviceAction(DeviceFilesAction.SyncAll) } },
                        icon = { Icon(AppIcons.Download, contentDescription = null) },
                    )
                }
                asks -> FloatingActionSlot {
                    FloatingTextButton(
                        text = stringResource(SharedRes.string.sync_action),
                        onClick = { guard { onDeviceAction(DeviceFilesAction.SyncAll) } },
                        icon = { Icon(AppIcons.Download, contentDescription = null) },
                    )
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = ScreenPadding, end = ScreenPadding, top = padding.calculateTopPadding() + 4.dp, bottom = padding.calculateBottomPadding() + 24.dp),
            verticalArrangement = Arrangement.spacedBy(CardGap),
        ) {
            if (banner != null) item(key = "banner") { banner() }
            if (sync.running || sync.failures.isNotEmpty()) {
                item(key = "sync") {
                    if (progress == null) SyncProgressCard(sync, level) else SyncProgressCard(progress, level)
                }
            }
            if (chart != null && level.detailed) item(key = "file-chart") { chart() }
            // The last successful listing stays on screen through a refresh and through its failure
            // (ManifestState keeps `last`), Loading and Error only add a line above it.
            when {
                // A connected sensor is not asked by itself, as a long list takes Bluetooth about 20 seconds.
                manifest is ManifestState.Idle && ready -> if (!sync.running && level.detailed) item(key = "hint") { Hint(stringResource(Res.string.files_tap_refresh)) }
                manifest is ManifestState.Idle -> idleHint?.let { item(key = "hint") { Hint(it) } }
                // The card of a running sync already says that the list is read.
                manifest.isLoading && listing == null && !sync.running -> item(key = "listing") {
                    // Read as one polite announcement while the sensor lists its files.
                    Row(
                        Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(stringResource(SharedRes.string.sync_listing), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                manifest is ManifestState.Error && listing == null -> item(key = "list-failed") {
                    ListFailedCard(manifest.message, level, ready, onDeviceAction)
                }
            }
            if (listing == null && groups.isEmpty() && idleHint == null && !ready && manifest is ManifestState.Idle) {
                item(key = "archive-empty") {
                    MascotGuide(title = stringResource(Res.string.files_empty_title), body = stringResource(filesCopy.emptyBody))
                }
            }
            if (listing != null) {
                item(key = "summary") {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                        val count = listing.shownCount(plan)
                        val quantity = count.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                        Text(
                            if (level.developer) {
                                pluralStringResource(Res.plurals.files_dev_summary, quantity, count, listing.end.partials, formatBytes(listing.end.sdUsedKib * 1024), formatBytes(listing.end.sdKib * 1024))
                            } else {
                                pluralStringResource(SharedRes.plurals.scan_files, quantity, count)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(12.dp))
                        if (manifest.isLoading) {
                            Row(
                                Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp)
                                FitText(stringResource(Res.string.files_refreshing), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        } else {
                            FitText(
                                stringResource(Res.string.files_listed, ago(listing.atEpochMs)),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    manifest.error?.let { reason ->
                        // Keep immutable known files visible, but this snapshot may omit newer files.
                        Text(
                            if (level.developer) stringResource(Res.string.files_refresh_failed, reason) else stringResource(Res.string.files_refresh_failed_simple),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (level.developer && listing.files.size.toLong() != listing.end.count) {
                        val count = listing.end.count
                        Text(
                            pluralStringResource(Res.plurals.files_frame_mismatch, count.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), count, listing.files.size),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                if (manifest.confirmsAllSynced(plan)) {
                    item(key = "all-synced") {
                        MascotGuide(title = stringResource(SharedRes.string.sync_all_here), body = stringResource(Res.string.files_all_synced_body), expression = PeacockExpression.HAPPY)
                    }
                }
                if (listing.files.size == (plan?.unread?.size ?: 0)) item(key = "none") { Hint(stringResource(noFilesText(level.detailed, device?.savesRows == true))) }
            }
            groups.forEach { group ->
                item(key = "g:" + group.key) { GroupHeader(group, level, whose) }
                items(group.entries, key = { it.key }) { item ->
                    val entry = item.entry
                    val record = if (listing != null) controller.archived(entry.name) else state.records.firstOrNull { it.thing == item.thing && it.name == entry.name }
                    FileRow(
                        entry = entry,
                        localTime = fileTime(item),
                        showName = level.developer || item.localTime == null,
                        showDetail = level.developer,
                        canSync = level.detailed && ready && !sync.running,
                        onSync = { guard { onDeviceAction(DeviceFilesAction.SyncOne(entry.name)) } },
                        onShare = presenter?.let { { record?.let { r -> controller.shareFile(r, it) } } },
                        onInspect = if (level.detailed && record != null) {
                            { onOpenFileMetrics(record.thing, record.name) }
                        } else {
                            null
                        },
                    )
                }
            }
        }
    }
}

/** The local start of the file's slot, with the number of a further file, so two files of one slot read apart. */
@Composable
internal fun fileTime(item: FileItem): String? = item.localTime?.let { time ->
    item.furtherFile?.let { stringResource(Res.string.file_time_further, time, it) } ?: time
}

/** The screen title, for a platform control that opens [FilesScreen]. */
@Composable
fun filesTitle(): String = stringResource(Res.string.files_title)

@Composable
private fun Hint(text: String) {
    Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        PeacockIcon(PeacockExpression.CONFUSED, Modifier.size(48.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
    }
}

/** How long ago [epochMs] was, refreshed every second. */
@Composable
private fun ago(epochMs: Long): String = rememberAgoFormatter()(rememberNowMillis() - epochMs)

@Composable
private fun GroupHeader(group: PartitionGroup, level: DetailLevel, whose: Map<String, String>) {
    Column(Modifier.padding(top = 8.dp)) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
            Text(groupTitle(group.title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(end = 12.dp).semantics { heading() })
            Text(
                stringResource(Res.string.files_group_count, group.synced, group.entries.size, formatBytes(group.bytes)),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // A day is of one sensor. Files without a time can be of several.
        group.entries.mapNotNull { whose[it.thing] }.distinct().forEach { name ->
            drawnParts(name).let { BodyText(it, Modifier.readsPlain(it), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        if (level.developer) {
            groupDetail(group.detail)?.let {
                // Words around the IDs, so the line runs in the direction of the page and not as one code.
                Text(it, style = MaterialTheme.typography.labelSmall, fontFamily = MonoFamily, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun SyncProgressCard(progress: StateFlow<SyncProgress>, level: DetailLevel) {
    val sync by progress.collectAsState()
    SyncProgressCard(sync, level)
}

@Composable
private fun SyncProgressCard(sync: SyncProgress, level: DetailLevel) {
    BrandCard(tone = CardTone.HERO) {
        val on = MaterialTheme.colorScheme.onPrimaryContainer
        Row(verticalAlignment = Alignment.CenterVertically) {
            PeacockIcon(
                if (sync.running) PeacockExpression.WORKING else PeacockExpression.CONCERNED,
                Modifier.size(48.dp),
            )
            Spacer(Modifier.width(12.dp))
            Eyebrow(stringResource(if (sync.running) Res.string.files_syncing else Res.string.files_last_sync), modifier = Modifier.weight(1f), color = on, heading = true)
            Spacer(Modifier.width(8.dp))
            if (sync.running) {
                if (level.detailed && !sync.listing) Text(formatRate(sync.bytesPerSecond), style = MaterialTheme.typography.labelMedium, color = on)
            } else {
                sync.finishedAtEpochMs?.let { done -> Text(ago(done), style = MaterialTheme.typography.labelMedium, color = on) }
            }
        }
        Spacer(Modifier.height(6.dp))
        if (sync.listing) {
            Text(
                stringResource(SharedRes.string.sync_listing),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.titleMedium,
                color = on,
            )
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(Modifier.fillMaxWidth())
            return@BrandCard
        }
        // "3 of 12 files" as one element, announced politely while the sync runs.
        Row(
            Modifier.semantics(mergeDescendants = true) { if (sync.running) liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.Bottom,
        ) {
            Text("${sync.filesDone}", style = MaterialTheme.typography.displayMedium, color = on)
            Text(" " + pluralStringResource(Res.plurals.files_of_total, sync.filesTotal, sync.filesTotal), style = MaterialTheme.typography.titleMedium, color = on, modifier = Modifier.padding(bottom = 8.dp))
        }
        Spacer(Modifier.height(8.dp))
        LinearProgressIndicator(progress = { sync.fraction }, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(6.dp))
        val recovered = if (level.developer && sync.windowsRecovered > 0) " · " + pluralStringResource(Res.plurals.files_recovered, sync.windowsRecovered, sync.windowsRecovered) else ""
        Text(stringResource(Res.string.files_bytes_of, formatBytes(sync.bytesDone), formatBytes(sync.bytesTotal)) + recovered, style = MaterialTheme.typography.bodySmall, color = on)
        sync.current?.takeIf { level.detailed }?.let { cur ->
            Spacer(Modifier.height(8.dp))
            if (level.developer) Text(cur.name.substringAfterLast('/'), style = MaterialTheme.typography.bodySmall.mono(), maxLines = 1, overflow = TextOverflow.Ellipsis, color = on)
            LinearProgressIndicator(progress = { cur.fraction }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
            val resumed = if (level.developer && cur.resumedFrom > 0) " · " + stringResource(Res.string.files_resumed, formatBytes(cur.resumedFrom)) else ""
            Text(stringResource(Res.string.files_bytes_of, formatBytes(cur.bytesDone), formatBytes(cur.bytesTotal)) + resumed, style = MaterialTheme.typography.labelSmall, color = on)
        }
        if (!sync.running && sync.failures.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(pluralStringResource(SharedRes.plurals.sync_some_failed, sync.failures.size, sync.failures.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }
}

/**
 * The card shown when the sensor could not list its files, announced once, with Try again right
 * under the message, which sends [DeviceFilesAction.Refresh]. Try again shows only while the sensor
 * link is [ready], without a link the header already says to connect.
 */
@Composable
internal fun ListFailedCard(message: String, level: DetailLevel, ready: Boolean, onDeviceAction: (DeviceFilesAction) -> Unit) {
    BrandCard(tone = CardTone.ALERT, contentPadding = PaddingValues(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PeacockIcon(PeacockExpression.CONCERNED, Modifier.size(48.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BodyText(
                    if (level.developer) stringResource(Res.string.files_list_failed_detail, message) else stringResource(Res.string.files_list_failed_simple),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
                if (ready) OutlinePillButton(stringResource(SharedRes.string.action_try_again), onClick = { onDeviceAction(DeviceFilesAction.Refresh) })
            }
        }
    }
}

@Composable
internal fun FileRow(entry: ManifestEntry, localTime: String?, showName: Boolean, showDetail: Boolean, canSync: Boolean, onSync: () -> Unit, onShare: (() -> Unit)?, onInspect: (() -> Unit)?) {
    val scheme = MaterialTheme.colorScheme
    val (icon, tint, label) = when (entry.state) {
        FileSyncState.SYNCED -> Triple(AppIcons.CheckCircle, scheme.secondary, stringResource(filesCopy.kept))
        FileSyncState.SYNCING -> Triple(null, scheme.primary, stringResource(Res.string.file_syncing, formatBytes(entry.partialBytes), formatBytes(entry.bytes)))
        FileSyncState.PARTIAL -> Triple(AppIcons.Download, scheme.tertiary, stringResource(Res.string.file_partial, formatBytes(entry.partialBytes)))
        FileSyncState.NOT_SYNCED -> Triple(AppIcons.CloudOff, scheme.onSurfaceVariant, stringResource(Res.string.file_not_synced))
        FileSyncState.MISMATCH -> Triple(AppIcons.Error, scheme.error, stringResource(Res.string.file_mismatch))
        FileSyncState.INVALID_NAME -> Triple(AppIcons.Error, scheme.error, stringResource(Res.string.file_invalid))
        FileSyncState.REMOVED -> Triple(AppIcons.CloudOff, scheme.onSurfaceVariant, stringResource(Res.string.file_removed))
    }
    // Each action is its own 48 dp button that names the file it acts on, the row itself does nothing on tap.
    val which = localTime ?: entry.name.substringAfterLast('/')
    val syncable = canSync && entry.state in SYNCABLE
    BrandCard(
        tone = if (entry.state == FileSyncState.SYNCING) CardTone.SOFT else CardTone.PLAIN,
        contentPadding = PaddingValues(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon == null) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            } else {
                // The state is spoken from the text line below, the icon only repeats it.
                Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                if (showName) {
                    // One long word. It keeps its size and ends in an ellipsis, a fitted label would halve it first.
                    // The end stays cut, because on iOS Compose 1.13 draws TextOverflow.MiddleEllipsis as an ellipsis at the end.
                    Text(entry.name.substringAfterLast('/'), style = MaterialTheme.typography.bodyMedium.mono(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                } else {
                    FitText(localTime.orEmpty(), style = MaterialTheme.typography.titleSmall, maxLines = 1)
                }
                // The name's HHMM is the UTC window start. The phone's local time goes first so the two never get confused.
                BodyText(
                    (localTime?.takeIf { showName }?.let { "$it · " } ?: "") + "${formatBytes(entry.bytes)} · $label",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (entry.state == FileSyncState.MISMATCH || entry.state == FileSyncState.INVALID_NAME) scheme.error else scheme.onSurfaceVariant,
                )
            }
            if (entry.state == FileSyncState.SYNCED) {
                if (onInspect != null) {
                    RowAction(AppIcons.TableChart, stringResource(Res.string.file_metrics_named, which), onInspect)
                }
                if (onShare != null) RowAction(AppIcons.IosShare, stringResource(Res.string.file_share_named, which), onShare)
            }
            if (syncable) {
                RowAction(AppIcons.Download, stringResource(Res.string.file_sync_named, which), onSync)
            }
        }
        if (entry.state == FileSyncState.SYNCING) {
            LinearProgressIndicator(
                progress = { if (entry.bytes == 0L) 0f else (entry.partialBytes.toFloat() / entry.bytes).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
        }
        entry.detail?.takeIf { showDetail }?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.error, modifier = Modifier.padding(top = 4.dp, end = 12.dp))
        }
    }
}

/** The states a file row offers to sync, a fresh file, a partial copy, or one whose checksum did not match. */
private val SYNCABLE = setOf(FileSyncState.NOT_SYNCED, FileSyncState.PARTIAL, FileSyncState.MISMATCH)

/** One compact action on a file row, a 48 dp target around a 20 dp icon, spoken by [label]. */
@Composable
private fun RowAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.touchTarget()) {
        Icon(icon, contentDescription = label, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun groupTitle(title: GroupTitle): String = when (title) {
    is GroupTitle.LocalDay -> remember(title.date, appLocale()) { formatLocalDay(title.date) }
    is GroupTitle.UtcDay -> stringResource(Res.string.files_group_utc_day, title.isoDate)
    GroupTitle.Unsynced -> stringResource(Res.string.files_group_unsynced)
    GroupTitle.Benchmarks -> stringResource(Res.string.files_group_benchmarks)
    GroupTitle.Legacy -> stringResource(Res.string.files_group_legacy)
    is GroupTitle.Other -> title.directory.ifEmpty { stringResource(Res.string.files_group_root) }
}

/** Developer line under a group header, null when there is nothing to show. */
@Composable
private fun groupDetail(detail: GroupDetail): String? = listOfNotNull(
    detail.thing?.let { stringResource(Res.string.files_group_thing, it) },
    detail.utcFolders.takeIf { it.isNotEmpty() }?.let { pluralStringResource(Res.plurals.files_group_utc_folders, it.size, spokenList(it, listSeparator())) },
    detail.boot?.let { stringResource(Res.string.files_group_boot, it) },
    stringResource(Res.string.files_group_unrecognised).takeIf { detail.unrecognised },
).joinToString(" · ").ifEmpty { null }

/** The presenter the exports of [controller] go through, with this screen's sheet and picker attached. Null where there are no exports. */
@Composable
internal fun rememberScreenPresenter(controller: FilesController): ExportPresenter? {
    val platform = rememberExportPresenter() ?: return null
    DisposableEffect(controller, platform) {
        controller.presenter.attach(platform)
        onDispose { controller.presenter.detach(platform) }
    }
    return controller.presenter
}

/** Asked before files that hold, or may hold, the track of a moving sensor leave the phone. Cancel and a tap outside stage nothing. */
@Composable
internal fun TrackDialog(question: TrackQuestion, onAnswer: (Boolean) -> Unit) {
    val known = question == TrackQuestion.HOLDS
    AlertDialog(
        onDismissRequest = { onAnswer(false) },
        title = { BodyText(stringResource(if (known) Res.string.files_track_title else Res.string.files_maybe_track_title), Modifier.headingSemantics()) },
        text = { BodyText(stringResource(if (known) Res.string.files_track_body else Res.string.files_maybe_track_body)) },
        confirmButton = { TextButton(onClick = { onAnswer(true) }) { FitText(stringResource(SharedRes.string.perm_continue)) } },
        dismissButton = { TextButton(onClick = { onAnswer(false) }) { FitText(stringResource(SharedRes.string.action_cancel)) } },
    )
}

/**
 * A failed export is told for longer, since building the daily files can take seconds and the person may
 * look away. Android's chooser returns at once, so the count of a zip stays up while it is open.
 */
internal val FilesMessage.duration: SnackbarDuration
    get() = when (this) {
        FilesMessage.NoDaily -> SnackbarDuration.Short
        FilesMessage.ExportFailed, FilesMessage.NoSpace, is FilesMessage.Skipped -> SnackbarDuration.Long
    }
