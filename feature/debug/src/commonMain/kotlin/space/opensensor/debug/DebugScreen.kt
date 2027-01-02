package space.opensensor.debug

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import space.opensensor.data.DeviceMessage
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.ble.FrameDirection
import space.opensensor.data.ble.RawFrameRecord
import space.opensensor.debug.resources.Res
import space.opensensor.debug.resources.debug_archive
import space.opensensor.debug.resources.debug_boots
import space.opensensor.debug.resources.debug_clear
import space.opensensor.debug.resources.debug_config_none
import space.opensensor.debug.resources.debug_config_read
import space.opensensor.debug.resources.debug_config_title
import space.opensensor.debug.resources.debug_endpoint
import space.opensensor.debug.resources.debug_estimate
import space.opensensor.debug.resources.debug_frame_received
import space.opensensor.debug.resources.debug_frame_sent
import space.opensensor.debug.resources.debug_frames_none
import space.opensensor.debug.resources.debug_frames_note
import space.opensensor.debug.resources.debug_frames_title
import space.opensensor.debug.resources.debug_link_busy
import space.opensensor.debug.resources.debug_log_empty
import space.opensensor.debug.resources.debug_log_failed
import space.opensensor.debug.resources.debug_log_fetch
import space.opensensor.debug.resources.debug_log_idle
import space.opensensor.debug.resources.debug_log_incomplete
import space.opensensor.debug.resources.debug_log_loading
import space.opensensor.debug.resources.debug_log_refresh
import space.opensensor.debug.resources.debug_log_summary
import space.opensensor.debug.resources.debug_log_title
import space.opensensor.debug.resources.debug_raw_bad_length
import space.opensensor.debug.resources.debug_raw_examples
import space.opensensor.debug.resources.debug_raw_frames
import space.opensensor.debug.resources.debug_raw_hex
import space.opensensor.debug.resources.debug_raw_info1
import space.opensensor.debug.resources.debug_raw_info2
import space.opensensor.debug.resources.debug_raw_info3
import space.opensensor.debug.resources.debug_raw_invalid_hex
import space.opensensor.debug.resources.debug_raw_needs_confirmation
import space.opensensor.debug.resources.debug_raw_no_response
import space.opensensor.debug.resources.debug_raw_send
import space.opensensor.debug.resources.debug_raw_title
import space.opensensor.debug.resources.debug_real_utc
import space.opensensor.debug.resources.debug_request_status
import space.opensensor.debug.resources.debug_state
import space.opensensor.debug.resources.debug_status_none
import space.opensensor.debug.resources.debug_status_title
import space.opensensor.debug.resources.debug_sync_none
import space.opensensor.debug.resources.debug_sync_title
import space.opensensor.debug.resources.debug_transport
import space.opensensor.debug.resources.debug_transport_title
import space.opensensor.debug.resources.debug_unplaced
import space.opensensor.designsystem.AppIcons
import space.opensensor.designsystem.BodyText
import space.opensensor.designsystem.CardGap
import space.opensensor.designsystem.FloatingControl
import space.opensensor.designsystem.InfoButton
import space.opensensor.designsystem.InfoContent
import space.opensensor.designsystem.InfoNote
import space.opensensor.designsystem.LeftToRight
import space.opensensor.designsystem.ScreenPadding
import space.opensensor.designsystem.SectionCard
import space.opensensor.designsystem.StatLine
import space.opensensor.designsystem.ThingTopBar
import space.opensensor.designsystem.TickingText
import space.opensensor.designsystem.WarningNote
import space.opensensor.designsystem.drawnValue
import space.opensensor.designsystem.headingSemantics
import space.opensensor.designsystem.labelText
import space.opensensor.designsystem.mono
import space.opensensor.strings.rememberAgoFormatter
import space.opensensor.strings.resolve
import space.opensensor.strings.resources.action_back
import space.opensensor.strings.resources.action_try_again
import space.opensensor.strings.resources.conn_connecting
import space.opensensor.strings.resources.conn_disconnected
import space.opensensor.strings.resources.fm_rows_count
import space.opensensor.strings.resources.nav_debug
import space.opensensor.strings.resources.scan_files
import space.opensensor.strings.text
import space.opensensor.units.latinDigits
import kotlin.time.Instant
import space.opensensor.strings.resources.Res as SharedRes

private const val NO_VALUE = "n/a"

/**
 * Developer level only, on Android and iOS. Everything here is raw and read-mostly: the status JSON
 * as received, the last frames on the link, the device's serial log ring, and a raw command box
 * that refuses `REBOOT` and `SET_CONFIG`. Secrets never reach this screen, the frames and JSON
 * arrive redacted ([space.opensensor.data.ble.FrameRedaction]).
 *
 * [developer] is the current detail level test, null until the stored level loads. The route pops
 * itself when it turns false after having been true. [connectionBanner] lets a platform show its own
 * banner while the link is not ready, otherwise a plain note says the sensor is not connected.
 */
@Composable
fun DebugScreen(
    controller: DebugController,
    address: String,
    developer: Boolean?,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
    connectionBanner: (@Composable (ConnectionState) -> Unit)? = null,
) {
    val state by controller.state.collectAsState()
    val listState = rememberLazyListState()
    val ago = rememberAgoFormatter()

    // Null while the stored level loads. Any confirmed level below Developer leaves at once.
    val latestOnBack by rememberUpdatedState(onBack)
    LaunchedEffect(developer) {
        if (leavesDebug(developer)) latestOnBack()
    }

    val ready = state.link.connection.isReady
    Scaffold(
        // The page ends above the keyboard, so the field in use scrolls into sight.
        modifier = modifier.imePadding(),
        topBar = {
            ThingTopBar(
                onBack = onBack,
                backLabel = stringResource(SharedRes.string.action_back),
                title = { Text(stringResource(SharedRes.string.nav_debug), style = MaterialTheme.typography.titleLarge, modifier = Modifier.headingSemantics()) },
                transport = state.link.transport,
                subtitle = {
                    Text(state.link.endpoint ?: address, style = MaterialTheme.typography.labelSmall.mono(), color = MaterialTheme.colorScheme.onSurfaceVariant)
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
            if (!ready) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    if (connectionBanner != null) {
                        connectionBanner(state.link.connection)
                    } else {
                        WarningNote(stringResource(if (state.link.connection.isBusy) SharedRes.string.conn_connecting else SharedRes.string.conn_disconnected))
                    }
                }
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = ScreenPadding, end = ScreenPadding, top = 4.dp, bottom = padding.calculateBottomPadding() + 24.dp),
                verticalArrangement = Arrangement.spacedBy(CardGap),
            ) {
                item(key = "link") { LinkCard(state.link) }
                state.syncTrace?.let { trace -> item(key = "sync-diagnostics") { SyncCard(trace) } }
                item(key = "status") {
                    SectionCard(
                        stringResource(Res.string.debug_status_title),
                        trailing = {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                state.statusAtEpochMs?.let { at -> TickingText({ now -> ago(now - at) }) }
                                IconButton(onClick = controller::requestStatus, enabled = ready) {
                                    Icon(AppIcons.Refresh, contentDescription = stringResource(Res.string.debug_request_status))
                                }
                            }
                        },
                    ) {
                        state.statusJsonPretty?.let { MonoBox(it, maxHeight = 320) } ?: EmptyNote(stringResource(Res.string.debug_status_none))
                    }
                }
                item(key = "config") {
                    SectionCard(
                        stringResource(Res.string.debug_config_title),
                        trailing = if (state.configOnRequest) {
                            {
                                IconButton(onClick = controller::refreshConfig, enabled = ready) {
                                    Icon(AppIcons.Refresh, contentDescription = stringResource(Res.string.debug_config_read))
                                }
                            }
                        } else {
                            null
                        },
                    ) {
                        state.configJsonPretty?.let { MonoBox(it, maxHeight = 320) } ?: EmptyNote(stringResource(Res.string.debug_config_none))
                    }
                }
                item(key = "frames") { FramesCard(state.frames, controller::clearFrames) }
                item(key = "log") { LogCard(state.log, ready, ago, controller::refreshLog) }
                item(key = "raw") { RawCard(state, ready, controller::sendRaw) }
            }
        }
    }
}

@Composable
private fun LinkCard(link: DebugLink) {
    SectionCard(stringResource(Res.string.debug_transport_title)) {
        StatLine(stringResource(Res.string.debug_transport), link.transport?.labelText() ?: NO_VALUE)
        StatLine(stringResource(Res.string.debug_endpoint), drawnValue(link.endpoint ?: NO_VALUE))
        StatLine("payload_max", link.payloadMax?.let { "$it B" } ?: NO_VALUE)
        StatLine(stringResource(Res.string.debug_state), connectionName(link.connection))
    }
}

@Composable
private fun SyncCard(trace: DebugSyncTrace) {
    SectionCard(stringResource(Res.string.debug_sync_title)) {
        val a = trace.archive
        StatLine(stringResource(Res.string.debug_archive), files(a.files) + " · " + rows(a.rows))
        StatLine(stringResource(Res.string.debug_real_utc), rows(a.realTimeRows))
        StatLine(stringResource(Res.string.debug_estimate), rows(a.estimatedRows) + " · " + files(a.estimatedFiles))
        StatLine(
            stringResource(Res.string.debug_unplaced),
            rows(a.unplacedRows) + " · " + files(a.unplacedFiles) + " · " + pluralStringResource(Res.plurals.debug_boots, a.unplacedBoots, a.unplacedBoots),
        )
        Spacer(Modifier.height(8.dp))
        if (trace.steps.isEmpty()) {
            EmptyNote(stringResource(Res.string.debug_sync_none))
        } else {
            MonoBox(trace.steps.asReversed().joinToString("\n") { d -> "${timeOf(d.atEpochMs)}  ${d.step.padEnd(10)} ${d.detail}" }, maxHeight = 240)
        }
    }
}

@Composable
private fun FramesCard(frames: List<RawFrameRecord>, onClear: () -> Unit) {
    SectionCard(
        pluralStringResource(Res.plurals.debug_frames_title, frames.size, frames.size),
        trailing = { TextButton(onClick = onClear) { Text(stringResource(Res.string.debug_clear)) } },
    ) {
        if (frames.isEmpty()) {
            EmptyNote(stringResource(Res.string.debug_frames_none))
        } else {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                frames.forEach { f ->
                    val tx = f.direction == FrameDirection.TX
                    val direction = stringResource(if (tx) Res.string.debug_frame_sent else Res.string.debug_frame_received)
                    val line = frameLine(f)
                    // One stop per frame, its direction read as a word and then the whole line, never "right arrow".
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 2.dp).clearAndSetSemantics { contentDescription = "$direction, $line" },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            if (tx) "→" else "←",
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (tx) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.width(18.dp),
                        )
                        MonoLine(line)
                    }
                }
            }
        }
        InfoNote(stringResource(Res.string.debug_frames_note))
    }
}

@Composable
private fun LogCard(log: DebugLog, ready: Boolean, ago: (Long) -> String, onRefresh: () -> Unit) {
    SectionCard(
        stringResource(Res.string.debug_log_title),
        trailing = {
            FilledTonalButton(onClick = onRefresh, enabled = ready && log !is DebugLog.Loading, shape = FloatingControl.SmallShape) {
                if (log is DebugLog.Loading) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Icon(AppIcons.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                }
                Spacer(Modifier.width(6.dp))
                Text(
                    stringResource(
                        when (log) {
                            DebugLog.Idle -> Res.string.debug_log_fetch
                            is DebugLog.Failed -> SharedRes.string.action_try_again
                            else -> Res.string.debug_log_refresh
                        },
                    ),
                )
            }
        },
    ) {
        when (log) {
            DebugLog.Idle -> EmptyNote(stringResource(Res.string.debug_log_idle))
            DebugLog.Loading -> Text(stringResource(Res.string.debug_log_loading), style = MaterialTheme.typography.bodySmall)
            is DebugLog.Failed -> WarningNote(stringResource(Res.string.debug_log_failed, log.message), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            is DebugLog.Loaded -> {
                val summary = stringResource(Res.string.debug_log_summary, log.tail.returned, log.tail.totalBytesSinceBoot)
                TickingText({ now -> "$summary · ${ago(now - log.atEpochMs)}" }, maxLines = 2)
                if (!log.tail.complete) {
                    Spacer(Modifier.height(4.dp))
                    WarningNote(stringResource(Res.string.debug_log_incomplete, log.tail.receivedBytes, log.tail.returned))
                }
                Spacer(Modifier.height(6.dp))
                if (log.tail.text.isEmpty()) EmptyNote(stringResource(Res.string.debug_log_empty)) else MonoBox(log.tail.text, maxHeight = 420)
            }
        }
    }
}

@Composable
private fun RawCard(state: DebugUiState, ready: Boolean, onSend: (String) -> Unit) {
    var hex by rememberSaveable { mutableStateOf("08") }
    val rawTitle = stringResource(Res.string.debug_raw_title)
    SectionCard(
        rawTitle,
        trailing = {
            InfoButton(
                InfoContent(
                    rawTitle,
                    stringResource(Res.string.debug_raw_info1),
                    stringResource(Res.string.debug_raw_info2),
                    stringResource(Res.string.debug_raw_info3),
                ),
            )
        },
    ) {
        Text(
            stringResource(Res.string.debug_raw_examples),
            style = MaterialTheme.typography.bodySmall.mono(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = hex,
                onValueChange = { hex = latinDigits(it) },
                label = { Text(stringResource(Res.string.debug_raw_hex)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
                modifier = Modifier.weight(1f),
                isError = state.rawError != null,
            )
            // Named Send even while the spinner replaces the icon, so the button never goes silent.
            val sendLabel = stringResource(Res.string.debug_raw_send)
            FilledTonalButton(
                onClick = { onSend(hex) },
                enabled = ready && !state.rawBusy,
                shape = FloatingControl.SmallShape,
                modifier = Modifier.semantics { contentDescription = sendLabel },
            ) {
                if (state.rawBusy) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Icon(AppIcons.Send, contentDescription = null)
                }
            }
        }
        state.rawError?.let {
            Spacer(Modifier.height(6.dp))
            WarningNote(rawErrorText(it))
        }
        if (state.rawResults.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(
                pluralStringResource(Res.plurals.debug_raw_frames, state.rawResults.size, state.rawResults.size),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            MonoBox(
                state.rawResults.joinToString("\n") { r -> "${r.decoded}\n    ${r.hex.take(96)}${if (r.hex.length > 96) "…" else ""}" },
                maxHeight = 320,
            )
        }
    }
}

@Composable
private fun rawErrorText(e: RawError): String = when (e) {
    RawError.BackgroundOwns -> DeviceMessage.BackgroundOwnsCommand.text().resolve()
    RawError.LinkBusy -> stringResource(Res.string.debug_link_busy)
    RawError.InvalidHex -> stringResource(Res.string.debug_raw_invalid_hex)
    RawError.BadLength -> stringResource(Res.string.debug_raw_bad_length)
    is RawError.NeedsConfirmation -> stringResource(Res.string.debug_raw_needs_confirmation, e.opcode)
    RawError.NoResponse -> stringResource(Res.string.debug_raw_no_response)
    is RawError.Failed -> e.detail
}

/** The state's type name, as Android showed it, without reflection. */
private fun connectionName(c: ConnectionState): String = when (c) {
    ConnectionState.Disconnected -> "Disconnected"
    ConnectionState.Connecting -> "Connecting"
    ConnectionState.DiscoveringServices -> "DiscoveringServices"
    ConnectionState.Bonding -> "Bonding"
    ConnectionState.NegotiatingMtu -> "NegotiatingMtu"
    ConnectionState.EnablingNotifications -> "EnablingNotifications"
    ConnectionState.Authenticating -> "Authenticating"
    is ConnectionState.Ready -> "Ready"
    is ConnectionState.Failed -> "Failed"
}

@Composable
private fun files(n: Int): String = pluralStringResource(SharedRes.plurals.scan_files, n, n)

@Composable
private fun rows(n: Long): String = pluralStringResource(SharedRes.plurals.fm_rows_count, n.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), n)

/** True once the stored level is known and is below Developer. Null (still loading) stays. */
internal fun leavesDebug(developer: Boolean?): Boolean = developer == false

/** `HH:mm:ss.SSS TYPE          LEN B  PREVIEW`, the Android layout without `String.format`. */
internal fun frameLine(f: RawFrameRecord): String {
    val tail = when {
        f.redacted -> " <redacted>"
        f.length > RawFrameRecord.PREVIEW_BYTES -> "…"
        else -> ""
    }
    return "${timeOf(f.atEpochMs)} ${f.typeName.padEnd(13)} ${(if (f.redacted) "-" else f.length.toString()).padStart(5)} B  ${f.previewHex}$tail"
}

internal fun timeOf(epochMs: Long): String {
    val t = Instant.fromEpochMilliseconds(epochMs).toLocalDateTime(TimeZone.currentSystemDefault())
    fun two(n: Int) = n.toString().padStart(2, '0')
    return "${two(t.hour)}:${two(t.minute)}:${two(t.second)}.${(t.nanosecond / 1_000_000).toString().padStart(3, '0')}"
}

/** A plain sentence where a card has nothing to show yet, not a code box. */
@Composable
private fun EmptyNote(text: String) {
    BodyText(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** One line of code that scrolls sideways and opens at its start. */
@Composable
internal fun MonoLine(text: String) = LeftToRight {
    Text(text, style = MaterialTheme.typography.bodySmall.mono(), maxLines = 1, modifier = Modifier.horizontalScroll(rememberScrollState()))
}

@Composable
internal fun MonoBox(text: String, maxHeight: Int) {
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.fillMaxWidth()) {
        SelectionContainer {
            LeftToRight {
                Text(
                    text,
                    style = MaterialTheme.typography.bodySmall.mono(),
                    modifier = Modifier
                        .heightIn(max = maxHeight.dp)
                        .verticalScroll(rememberScrollState())
                        .horizontalScroll(rememberScrollState())
                        .padding(12.dp),
                )
            }
        }
    }
}
