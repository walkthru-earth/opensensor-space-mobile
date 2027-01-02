package space.opensensor.device

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.datetime.TimeZone
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import space.opensensor.data.protocol.CaChange
import space.opensensor.data.protocol.CreateOnly
import space.opensensor.data.protocol.CreateOnlyOutcome
import space.opensensor.data.protocol.OverwriteOutcome
import space.opensensor.data.protocol.S3Style
import space.opensensor.data.protocol.ThingMobility
import space.opensensor.data.protocol.UploadError
import space.opensensor.data.protocol.UploadField
import space.opensensor.data.protocol.UploadProblem
import space.opensensor.data.protocol.UploadState
import space.opensensor.data.protocol.UploadStatus
import space.opensensor.data.protocol.UploadTest
import space.opensensor.data.protocol.UploadTestResult
import space.opensensor.data.protocol.UploadTestState
import space.opensensor.designsystem.BrandCard
import space.opensensor.designsystem.CardHeader
import space.opensensor.designsystem.CardTone
import space.opensensor.designsystem.FitText
import space.opensensor.designsystem.FloatingControl
import space.opensensor.designsystem.InfoContent
import space.opensensor.designsystem.InfoNote
import space.opensensor.designsystem.OutlinePillButton
import space.opensensor.designsystem.PillButton
import space.opensensor.designsystem.SourceCoopLogo
import space.opensensor.designsystem.StatLine
import space.opensensor.designsystem.StatusDot
import space.opensensor.designsystem.SwitchRow
import space.opensensor.designsystem.WarningNote
import space.opensensor.designsystem.drawnValue
import space.opensensor.designsystem.readsPlain
import space.opensensor.designsystem.rememberCredentialCaptureGuard
import space.opensensor.designsystem.rememberNowMillis
import space.opensensor.device.resources.Res
import space.opensensor.device.resources.lan_reconnect_ble
import space.opensensor.device.resources.rotate_button
import space.opensensor.device.resources.trips_not_taken
import space.opensensor.device.resources.upload_ca_remove
import space.opensensor.device.resources.upload_ca_removed
import space.opensensor.device.resources.upload_ca_stored
import space.opensensor.device.resources.upload_create_only_auto
import space.opensensor.device.resources.upload_create_only_header
import space.opensensor.device.resources.upload_create_only_honoured
import space.opensensor.device.resources.upload_create_only_ignored
import space.opensensor.device.resources.upload_create_only_off
import space.opensensor.device.resources.upload_create_only_rejected
import space.opensensor.device.resources.upload_create_only_rejected_note
import space.opensensor.device.resources.upload_create_only_turn_off
import space.opensensor.device.resources.upload_create_only_weak_note
import space.opensensor.device.resources.upload_done
import space.opensensor.device.resources.upload_edit
import space.opensensor.device.resources.upload_err_auth
import space.opensensor.device.resources.upload_err_clock
import space.opensensor.device.resources.upload_err_config
import space.opensensor.device.resources.upload_err_conflict
import space.opensensor.device.resources.upload_err_connect
import space.opensensor.device.resources.upload_err_dns
import space.opensensor.device.resources.upload_err_dns_tests
import space.opensensor.device.resources.upload_err_expired
import space.opensensor.device.resources.upload_err_hosted_collection
import space.opensensor.device.resources.upload_err_hosted_date
import space.opensensor.device.resources.upload_err_hosted_item
import space.opensensor.device.resources.upload_err_hosted_key
import space.opensensor.device.resources.upload_err_hosted_license
import space.opensensor.device.resources.upload_err_hosted_moving
import space.opensensor.device.resources.upload_err_hosted_public_endpoint
import space.opensensor.device.resources.upload_err_hosted_secret
import space.opensensor.device.resources.upload_err_http_refused
import space.opensensor.device.resources.upload_err_io
import space.opensensor.device.resources.upload_err_io_note
import space.opensensor.device.resources.upload_err_not_accepted
import space.opensensor.device.resources.upload_err_not_found
import space.opensensor.device.resources.upload_err_offline
import space.opensensor.device.resources.upload_err_region
import space.opensensor.device.resources.upload_err_rejected
import space.opensensor.device.resources.upload_err_server
import space.opensensor.device.resources.upload_err_skew
import space.opensensor.device.resources.upload_err_sts
import space.opensensor.device.resources.upload_err_throttled
import space.opensensor.device.resources.upload_err_timeout
import space.opensensor.device.resources.upload_err_tls
import space.opensensor.device.resources.upload_error_detail
import space.opensensor.device.resources.upload_explain
import space.opensensor.device.resources.upload_field_az_account
import space.opensensor.device.resources.upload_field_az_container
import space.opensensor.device.resources.upload_field_az_sas
import space.opensensor.device.resources.upload_field_bucket
import space.opensensor.device.resources.upload_field_ca
import space.opensensor.device.resources.upload_field_create_only
import space.opensensor.device.resources.upload_field_endpoint
import space.opensensor.device.resources.upload_field_host_name
import space.opensensor.device.resources.upload_field_host_url
import space.opensensor.device.resources.upload_field_http_lan
import space.opensensor.device.resources.upload_field_key_id
import space.opensensor.device.resources.upload_field_prefix
import space.opensensor.device.resources.upload_field_public_endpoint
import space.opensensor.device.resources.upload_field_region
import space.opensensor.device.resources.upload_field_sc_account
import space.opensensor.device.resources.upload_field_sc_key
import space.opensensor.device.resources.upload_field_sc_product
import space.opensensor.device.resources.upload_field_sc_service_account
import space.opensensor.device.resources.upload_field_secret
import space.opensensor.device.resources.upload_field_source_url
import space.opensensor.device.resources.upload_field_style
import space.opensensor.device.resources.upload_forget
import space.opensensor.device.resources.upload_fresh_note
import space.opensensor.device.resources.upload_gap_effect
import space.opensensor.device.resources.upload_hosted_guide
import space.opensensor.device.resources.upload_hosted_mobility_unknown
import space.opensensor.device.resources.upload_hosted_needs_update
import space.opensensor.device.resources.upload_hosted_no_receiver
import space.opensensor.device.resources.upload_hosted_note
import space.opensensor.device.resources.upload_key_advice
import space.opensensor.device.resources.upload_keys_dropped
import space.opensensor.device.resources.upload_keys_on_ble
import space.opensensor.device.resources.upload_last_error
import space.opensensor.device.resources.upload_last_ok
import space.opensensor.device.resources.upload_moving_hosted_note
import space.opensensor.device.resources.upload_moving_note
import space.opensensor.device.resources.upload_overwrite
import space.opensensor.device.resources.upload_overwrite_denied
import space.opensensor.device.resources.upload_overwrite_denied_note
import space.opensensor.device.resources.upload_problem_bucket_reserved
import space.opensensor.device.resources.upload_problem_ca
import space.opensensor.device.resources.upload_problem_charset
import space.opensensor.device.resources.upload_problem_checksum
import space.opensensor.device.resources.upload_problem_format
import space.opensensor.device.resources.upload_problem_hidden
import space.opensensor.device.resources.upload_problem_http_private
import space.opensensor.device.resources.upload_problem_key_id_separator
import space.opensensor.device.resources.upload_problem_length
import space.opensensor.device.resources.upload_problem_needs_update
import space.opensensor.device.resources.upload_problem_rejected
import space.opensensor.device.resources.upload_problem_required
import space.opensensor.device.resources.upload_problem_sas_expiry
import space.opensensor.device.resources.upload_problem_sas_permissions
import space.opensensor.device.resources.upload_problem_sas_policy
import space.opensensor.device.resources.upload_problem_sas_protocol
import space.opensensor.device.resources.upload_problem_sas_scope
import space.opensensor.device.resources.upload_problem_scheme
import space.opensensor.device.resources.upload_problem_virtual
import space.opensensor.device.resources.upload_provider
import space.opensensor.device.resources.upload_provider_choose
import space.opensensor.device.resources.upload_provider_custom
import space.opensensor.device.resources.upload_provider_guide
import space.opensensor.device.resources.upload_provider_hosted
import space.opensensor.device.resources.upload_public_endpoint_hint
import space.opensensor.device.resources.upload_queued
import space.opensensor.device.resources.upload_read_failed
import space.opensensor.device.resources.upload_refused
import space.opensensor.device.resources.upload_refused_again
import space.opensensor.device.resources.upload_refused_seen
import space.opensensor.device.resources.upload_result_draft_held
import space.opensensor.device.resources.upload_result_failed
import space.opensensor.device.resources.upload_result_forgotten
import space.opensensor.device.resources.upload_result_may_be_on
import space.opensensor.device.resources.upload_result_not_confirmed
import space.opensensor.device.resources.upload_result_off_again
import space.opensensor.device.resources.upload_result_on
import space.opensensor.device.resources.upload_result_on_not_confirmed
import space.opensensor.device.resources.upload_result_rejected_field
import space.opensensor.device.resources.upload_result_retrying
import space.opensensor.device.resources.upload_result_saved
import space.opensensor.device.resources.upload_result_saved_off
import space.opensensor.device.resources.upload_result_test_timeout
import space.opensensor.device.resources.upload_result_test_unknown
import space.opensensor.device.resources.upload_result_test_waits
import space.opensensor.device.resources.upload_retry
import space.opensensor.device.resources.upload_retry_in
import space.opensensor.device.resources.upload_sas_expired
import space.opensensor.device.resources.upload_sas_expires
import space.opensensor.device.resources.upload_save
import space.opensensor.device.resources.upload_secret_keep
import space.opensensor.device.resources.upload_secret_remove_note
import space.opensensor.device.resources.upload_secret_stored
import space.opensensor.device.resources.upload_secrets_need_ble
import space.opensensor.device.resources.upload_secrets_need_pairing
import space.opensensor.device.resources.upload_set_up
import space.opensensor.device.resources.upload_stale
import space.opensensor.device.resources.upload_state_backoff
import space.opensensor.device.resources.upload_state_idle
import space.opensensor.device.resources.upload_state_no_target
import space.opensensor.device.resources.upload_state_off
import space.opensensor.device.resources.upload_state_stopped
import space.opensensor.device.resources.upload_state_unknown
import space.opensensor.device.resources.upload_state_uploading
import space.opensensor.device.resources.upload_state_wait_clock
import space.opensensor.device.resources.upload_state_wait_network
import space.opensensor.device.resources.upload_state_wait_storage
import space.opensensor.device.resources.upload_store
import space.opensensor.device.resources.upload_store_tests
import space.opensensor.device.resources.upload_store_tests_leave
import space.opensensor.device.resources.upload_store_tests_note
import space.opensensor.device.resources.upload_style_path
import space.opensensor.device.resources.upload_style_virtual
import space.opensensor.device.resources.upload_switch
import space.opensensor.device.resources.upload_taken
import space.opensensor.device.resources.upload_test
import space.opensensor.device.resources.upload_test_failed
import space.opensensor.device.resources.upload_test_ok
import space.opensensor.device.resources.upload_test_running
import space.opensensor.device.resources.upload_turn_off
import space.opensensor.device.resources.upload_untested
import space.opensensor.device.resources.upload_waits_until
import space.opensensor.strings.rememberAgoFormatter
import space.opensensor.strings.resources.action_cancel
import space.opensensor.strings.resources.action_try_again
import space.opensensor.strings.resources.msg_config_rejected_upload
import space.opensensor.strings.resources.upload_title
import space.opensensor.strings.resources.Res as SharedRes

/** Said for as long as it may upload, since the sensor does not record which consent text the owner read. */
@Composable
private fun MovingNote(state: DeviceConfigUiState) {
    when {
        // The open form gives this reason itself.
        state.unplacedAtGateway -> if (state.upload.form == null) WarningNote(stringResource(refusalText(HostedRefusal.NO_RECEIVER)))
        // With a yes to public trips the card says below what it means, and nobody has to ask first.
        state.movingAtGateway && !state.trips.agreed -> WarningNote(stringResource(Res.string.upload_moving_hosted_note))
        state.mayUploadATrack -> WarningNote(stringResource(Res.string.upload_moving_note))
    }
}

/**
 * Cloud upload for this sensor (firmware pages 8 to 12). Status, the per device switch, the target
 * form with its provider presets, test, retry and forget. Keys are typed here and kept in this
 * card's memory only, handed to the controller on Save and dropped. A stored key is never shown,
 * only whether the sensor holds one. Key fields take input only on a paired Bluetooth link.
 */
@Composable
fun CloudUploadCard(state: DeviceConfigUiState, onAction: (DeviceConfigAction) -> Unit, modifier: Modifier = Modifier) {
    val upload = state.upload
    val stored = upload.stored
    val status = upload.status
    val busy = upload.working || upload.testing
    val gateway = UploadPreset.atGateway(stored)
    val tests = HostedPlace.of(stored) == HostedPlace.DEVELOPMENT

    BrandCard(modifier = modifier.testTag("upload-card")) {
        val title = stringResource(SharedRes.string.upload_title)
        CardHeader(
            title,
            info = InfoContent(title, stringResource(Res.string.upload_explain), stringResource(Res.string.upload_gap_effect), stringResource(Res.string.upload_key_advice), stringResource(Res.string.upload_keys_on_ble)),
        )
        if (!upload.shown && (state.place.step != null || state.trips.step != null)) {
            // The link is gone in the middle of the way to a place, which goes on with the next one.
            PlaceBlock(state, onAction)
            TripsBlock(state, onAction)
            return@BrandCard
        }
        if (upload.supported != true) {
            WarningNote(stringResource(Res.string.upload_read_failed))
            MovingNote(state)
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinePillButton(stringResource(SharedRes.string.action_try_again), onClick = { onAction(DeviceConfigAction.UploadRetryRead) }, enabled = state.ready && !busy)
                // Nobody knows if upload is on, and turning it off needs no read.
                OutlinePillButton(stringResource(Res.string.upload_turn_off), onClick = { onAction(DeviceConfigAction.UploadOn(false)) }, enabled = state.canEdit && !busy)
            }
            if (upload.result != DeviceUploadResult.READ_FAILED) UploadResultLine(upload)
            return@BrandCard
        }

        SwitchRow(
            stringResource(Res.string.upload_switch),
            checked = upload.switchOn,
            onCheckedChange = { onAction(DeviceConfigAction.UploadOn(it)) },
            // Off goes out in any case, also while a test runs or the card is stale.
            enabled = state.canEdit && !upload.working && (upload.switchOn || (!upload.testing && upload.hasTarget && !upload.stale && !state.unplacedAtGateway && state.storedAtOtherStore == null)),
        )
        UploadStatusLine(upload)
        if (upload.stale) {
            WarningNote(stringResource(Res.string.upload_stale))
            Spacer(Modifier.height(8.dp))
            OutlinePillButton(stringResource(SharedRes.string.action_try_again), onClick = { onAction(DeviceConfigAction.UploadRetryRead) }, enabled = state.ready && !busy)
        }
        MovingNote(state)
        val gap = upload.gapWhileOn
        gap?.let {
            CollectionGapNote(it, canFix = state.ready) { onAction(DeviceConfigAction.FixCollection(it)) }
        }
        if (busy) {
            Spacer(Modifier.height(6.dp))
            androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        if (upload.hasTarget) {
            val preset = UploadPreset.of(stored, upload.thing)
            if (preset == UploadPreset.HOSTED && upload.form == null) SourceCoopLogo(Modifier.padding(vertical = 6.dp))
            StatLine(stringResource(Res.string.upload_provider), preset?.let { presetName(it) } ?: stored?.kindText ?: NO_VALUE)
            uploadPlace(upload)?.let { StatLine(stringResource(Res.string.upload_field_bucket), drawnValue(it)) }
            StatLine(stringResource(Res.string.upload_field_prefix), drawnValue(stored?.prefix?.ifEmpty { NO_VALUE } ?: NO_VALUE))
            stored?.publicEndpoint?.ifEmpty { null }?.let { StatLine(stringResource(Res.string.upload_field_public_endpoint), drawnValue(it)) }
        }
        // At each level. The form of a hosted place and the way to one say it themselves, and every other form does not.
        val saidBelow = state.store == HostedPlace.DEVELOPMENT && (upload.form?.preset == UploadPreset.HOSTED || (upload.form == null && state.place.step != null))
        if (tests && !saidBelow) {
            StatLine(stringResource(Res.string.upload_store), stringResource(Res.string.upload_store_tests))
            WarningNote(stringResource(Res.string.upload_store_tests_note))
        }
        // Developer has the list for it.
        if (tests && upload.form == null && !state.level.developer && state.stores.loaded && state.stores.used == null) InfoNote(stringResource(Res.string.upload_store_tests_leave))
        StoredAtOtherStoreNote(state)
        status?.let { st ->
            st.queued?.let { StatLine(stringResource(Res.string.upload_queued), it.toString()) }
            // At rest the line at the top says it.
            if (st.state == UploadState.UPLOADING) waitText(st)?.let { InfoNote(it) }
            if (state.level.detailed) st.done?.let { StatLine(stringResource(Res.string.upload_done), it.toString()) }
            st.lastOk?.let { LastUploadLine(it) }
            st.err?.let { err ->
                StatLine(stringResource(Res.string.upload_last_error), stringResource(errorText(err, st.code, gateway, st.http, tests)), valueColor = MaterialTheme.colorScheme.error)
                if (state.level.developer) {
                    listOfNotNull(st.code, st.http?.toString()).takeIf { it.isNotEmpty() }?.let { StatLine(stringResource(Res.string.upload_error_detail), it.joinToString(" ")) }
                }
            }
            // `io` is an unreadable file or too little memory to start the upload. It says nothing about recording.
            if (st.err == UploadError.IO && st.state == UploadState.BACKOFF) InfoNote(stringResource(Res.string.upload_err_io_note))
            st.retrySeconds?.takeIf { st.state == UploadState.BACKOFF }?.let { InfoNote(stringResource(Res.string.upload_retry_in, it)) }
            // The store has these names already. The sensor does not know whether with the same bytes, so the words claim neither.
            st.taken?.takeIf { it > 0 }?.let { taken ->
                val count = taken.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                InfoNote(pluralStringResource(Res.plurals.upload_taken, count, count))
            }
            st.refused?.takeIf { it > 0 }?.let { refused ->
                val count = refused.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                val words = if (state.trips.agreed) stringResource(Res.string.trips_not_taken) else pluralStringResource(Res.plurals.upload_refused, count, count)
                if (state.warnsOfRefused) WarningNote(words) else InfoNote(words)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (state.warnsOfRefused && state.refusedConfirmed != null) {
                        TextButton(onClick = { onAction(DeviceConfigAction.UploadRefusedSeen) }) { Text(stringResource(Res.string.upload_refused_seen)) }
                    }
                    // The same request as Try again now, which a stopped upload shows itself.
                    if (upload.switchOn && upload.form == null && st.state != UploadState.STOPPED) {
                        TextButton(onClick = { onAction(DeviceConfigAction.UploadRetry) }, enabled = state.canEdit && !busy && !upload.stale && !state.unplacedAtGateway && state.storedAtOtherStore == null) {
                            Text(stringResource(Res.string.upload_refused_again))
                        }
                    }
                }
            }
        }
        SasExpiryNote(upload)
        if (upload.showsKeysDroppedWarning) {
            Spacer(Modifier.height(8.dp))
            WarningNote(stringResource(Res.string.upload_keys_dropped))
        }

        // Not on an old read. [DeviceUploadController.begin] reads again in any case.
        val canStart = state.canEdit && !busy && !upload.stale && state.storedAtOtherStore == null
        UploadTestPanel(upload, canStart, gateway, tests, onAction)
        UploadResultLine(upload)

        PlaceBlock(state, onAction)
        TripsBlock(state, onAction)
        val form = upload.form
        if (form == null) {
            Spacer(Modifier.height(12.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinePillButton(
                    stringResource(if (upload.hasTarget) Res.string.upload_edit else Res.string.upload_set_up),
                    // A storage reason in the hint opens the form at what is missing.
                    onClick = { onAction(gap?.takeIf { it.siteField == null }?.let { DeviceConfigAction.FixCollection(it) } ?: DeviceConfigAction.UploadOpen) },
                    enabled = state.canEdit && !busy,
                )
                if (upload.hasTarget) {
                    OutlinePillButton(stringResource(Res.string.upload_test), onClick = { onAction(DeviceConfigAction.UploadTest) }, enabled = canStart)
                    if (status?.state == UploadState.STOPPED) {
                        OutlinePillButton(stringResource(Res.string.upload_retry), onClick = { onAction(DeviceConfigAction.UploadRetry) }, enabled = canStart && !state.unplacedAtGateway)
                    }
                }
                if (stored?.hasTarget == true) {
                    OutlinePillButton(stringResource(Res.string.upload_forget), onClick = { onAction(DeviceConfigAction.UploadForget) }, enabled = state.canEdit && !busy)
                }
            }
            // Read only, from the saved site and target, so it stays out of the form and its Save.
            // The hint above already gives a known reason, so the panel does not say it twice.
            val preview = rememberPublishPreview(state)
            if (preview != null && (gap == null || gap == CollectionGap.UNKNOWN)) {
                Spacer(Modifier.height(12.dp))
                PublishPreviewPanel(preview, registryAddress = state.registryAddress)
            }
        } else {
            Spacer(Modifier.height(12.dp))
            UploadFormBlock(state, form, onAction)
        }
    }
}

/** "Last upload" with an age that keeps moving while the card is open. */
@Composable
private fun LastUploadLine(atEpochS: Long) {
    val ago = rememberAgoFormatter(seconds = false)
    val nowMs = rememberNowMillis(periodMs = AGE_TICK_MS)
    StatLine(stringResource(Res.string.upload_last_ok), ago(nowMs - atEpochS * 1000))
}

/** The SAS end warning, from a clock that keeps moving, so an open card sees the SAS expire. */
@Composable
private fun SasExpiryNote(upload: DeviceUploadState) {
    if (upload.stored?.azure?.sasExpiry == null) return
    val nowS = rememberNowMillis(periodMs = AGE_TICK_MS) / 1000
    val left = upload.sasLeftS(nowS) ?: return
    when {
        left <= 0 -> WarningNote(stringResource(Res.string.upload_sas_expired))
        left < SAS_WARN_S -> {
            val days = ((left + 86_399L) / 86_400L).toInt()
            WarningNote(pluralStringResource(Res.plurals.upload_sas_expires, days, days))
        }
    }
}

private const val AGE_TICK_MS = 30_000L

@Composable
private fun UploadStatusLine(upload: DeviceUploadState) {
    val st = upload.status?.state
    val waits = upload.status?.takeIf { it.state == UploadState.IDLE }?.let { waitText(it) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        StatusDot(
            when (st) {
                UploadState.UPLOADING, UploadState.IDLE -> MaterialTheme.colorScheme.secondary
                UploadState.STOPPED -> MaterialTheme.colorScheme.error
                UploadState.BACKOFF, UploadState.WAIT_NETWORK, UploadState.WAIT_CLOCK, UploadState.WAIT_STORAGE -> MaterialTheme.colorScheme.tertiary
                UploadState.OFF, UploadState.NO_TARGET, null -> MaterialTheme.colorScheme.outline
            },
        )
        Text(
            waits ?: stringResource(
                when (st) {
                    UploadState.OFF -> Res.string.upload_state_off
                    UploadState.NO_TARGET -> Res.string.upload_state_no_target
                    UploadState.WAIT_NETWORK -> Res.string.upload_state_wait_network
                    UploadState.WAIT_CLOCK -> Res.string.upload_state_wait_clock
                    UploadState.WAIT_STORAGE -> Res.string.upload_state_wait_storage
                    UploadState.BACKOFF -> Res.string.upload_state_backoff
                    UploadState.STOPPED -> Res.string.upload_state_stopped
                    UploadState.UPLOADING -> Res.string.upload_state_uploading
                    UploadState.IDLE -> Res.string.upload_state_idle
                    null -> if (upload.hasTarget) Res.string.upload_state_unknown else Res.string.upload_state_no_target
                },
            ),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

/**
 * Files that the store takes only later, with the time in the zone of this phone. Nothing is wrong, so this is never a warning.
 * Null when none waits or the time makes no sense, and then the card says what it says without it.
 */
@Composable
private fun waitText(status: UploadStatus): String? {
    if (status.waitUntil == null) return null
    val until = status.waitsUntil(rememberNowMillis(periodMs = AGE_TICK_MS) / 1000) ?: return null
    return stringResource(Res.string.upload_waits_until, formatEpoch(until, TimeZone.currentSystemDefault(), "EEE d MMM HH:mm"))
}

/** The bucket, container or product the files go to, as the sensor reports it. */
private fun uploadPlace(upload: DeviceUploadState): String? {
    val t = upload.stored ?: return null
    return t.s3?.bucket ?: t.azure?.let { listOfNotNull(it.account, it.container).joinToString("/") } ?: t.sourceCoop?.let { listOfNotNull(it.account, it.product).joinToString("/") }
}

@Composable
private fun presetName(preset: UploadPreset): String =
    preset.label ?: stringResource(if (preset == UploadPreset.HOSTED) Res.string.upload_provider_hosted else Res.string.upload_provider_custom)

/** The steps of the test this screen started, each as the board reports it. */
@Composable
private fun UploadTestPanel(upload: DeviceUploadState, canAct: Boolean, gateway: Boolean, tests: Boolean, onAction: (DeviceConfigAction) -> Unit) {
    val test = upload.test
    if (!upload.testing && test == null) return
    Spacer(Modifier.height(10.dp))
    BrandCard(tone = CardTone.SOFT, contentPadding = PaddingValues(14.dp)) {
        Column(Modifier.semantics(mergeDescendants = false) { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(Res.string.upload_test), style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
            if (upload.testing && test?.state != UploadTestState.DONE) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(stringResource(Res.string.upload_test_running), style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (test != null && test.state == UploadTestState.DONE) TestOutcome(test, gateway, tests)
            if (test?.createOnly == CreateOnlyOutcome.REJECTED && !gateway) {
                OutlinePillButton(stringResource(Res.string.upload_create_only_turn_off), onClick = { onAction(DeviceConfigAction.UploadCreateOnlyOff) }, enabled = canAct)
            }
        }
    }
}

/** The gateway of Walkthru.Earth needs the never overwrite header, so a refusal there is about something else. */
@Composable
private fun TestOutcome(test: UploadTest, gateway: Boolean, tests: Boolean) {
    val ok = test.result == UploadTestResult.OK
    Text(
        stringResource(if (ok) Res.string.upload_test_ok else Res.string.upload_test_failed),
        style = MaterialTheme.typography.bodyLarge,
        color = if (ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
    )
    test.err?.takeIf { !ok }?.let { Text(stringResource(errorText(it, test.code, gateway, tests = tests)), style = MaterialTheme.typography.bodyMedium) }
    test.createOnly?.let { outcome ->
        StatLine(
            stringResource(Res.string.upload_field_create_only),
            stringResource(
                when (outcome) {
                    CreateOnlyOutcome.HONOURED -> Res.string.upload_create_only_honoured
                    CreateOnlyOutcome.IGNORED -> Res.string.upload_create_only_ignored
                    CreateOnlyOutcome.OFF -> Res.string.upload_create_only_off
                    CreateOnlyOutcome.REJECTED -> Res.string.upload_create_only_rejected
                    CreateOnlyOutcome.UNTESTED -> Res.string.upload_untested
                },
            ),
        )
    }
    test.overwrite?.let { outcome ->
        StatLine(
            stringResource(Res.string.upload_overwrite),
            stringResource(
                when (outcome) {
                    OverwriteOutcome.OK -> Res.string.upload_create_only_honoured
                    OverwriteOutcome.DENIED -> Res.string.upload_overwrite_denied
                    OverwriteOutcome.UNTESTED -> Res.string.upload_untested
                },
            ),
        )
    }
    when (test.createOnly) {
        CreateOnlyOutcome.REJECTED -> if (!gateway) InfoNote(stringResource(Res.string.upload_create_only_rejected_note))
        CreateOnlyOutcome.IGNORED, CreateOnlyOutcome.OFF -> InfoNote(stringResource(Res.string.upload_create_only_weak_note))
        else -> Unit
    }
    if (test.overwrite == OverwriteOutcome.DENIED) InfoNote(stringResource(Res.string.upload_overwrite_denied_note))
}

@Composable
private fun UploadResultLine(upload: DeviceUploadState) {
    val result = upload.result ?: return
    val line = when (result) {
        DeviceUploadResult.SAVED -> stringResource(Res.string.upload_result_saved)
        DeviceUploadResult.SAVED_OFF -> stringResource(Res.string.upload_result_saved_off)
        DeviceUploadResult.TEST_WAITS -> stringResource(Res.string.upload_result_test_waits)
        DeviceUploadResult.TEST_UNKNOWN -> stringResource(Res.string.upload_result_test_unknown)
        DeviceUploadResult.NOT_CONFIRMED -> stringResource(Res.string.upload_result_not_confirmed)
        DeviceUploadResult.FAILED -> stringResource(Res.string.upload_result_failed)
        DeviceUploadResult.READ_FAILED -> stringResource(Res.string.upload_read_failed)
        DeviceUploadResult.REJECTED -> upload.rejected?.let { stringResource(Res.string.upload_result_rejected_field, stringResource(fieldLabel(it))) }
            ?: stringResource(SharedRes.string.msg_config_rejected_upload)
        DeviceUploadResult.DRAFT_HELD -> stringResource(Res.string.upload_result_draft_held)
        DeviceUploadResult.NEEDS_BLUETOOTH -> stringResource(Res.string.upload_secrets_need_ble)
        DeviceUploadResult.NEEDS_PAIRING -> stringResource(Res.string.upload_secrets_need_pairing)
        DeviceUploadResult.KEYS_NEEDED -> stringResource(Res.string.upload_keys_dropped)
        DeviceUploadResult.TURNED_ON -> stringResource(Res.string.upload_result_on)
        DeviceUploadResult.ON_NOT_CONFIRMED -> stringResource(Res.string.upload_result_on_not_confirmed)
        DeviceUploadResult.OFF_AGAIN -> stringResource(Res.string.upload_result_off_again)
        DeviceUploadResult.MAY_BE_ON -> stringResource(Res.string.upload_result_may_be_on)
        DeviceUploadResult.TURNED_OFF -> stringResource(Res.string.upload_state_off)
        DeviceUploadResult.FORGOTTEN -> stringResource(Res.string.upload_result_forgotten)
        DeviceUploadResult.RETRYING -> stringResource(Res.string.upload_result_retrying)
        DeviceUploadResult.TEST_TIMEOUT -> stringResource(Res.string.upload_result_test_timeout)
    }
    val bad = result in setOf(
        DeviceUploadResult.FAILED,
        DeviceUploadResult.READ_FAILED,
        DeviceUploadResult.REJECTED,
        DeviceUploadResult.DRAFT_HELD,
        DeviceUploadResult.NEEDS_BLUETOOTH,
        DeviceUploadResult.NEEDS_PAIRING,
        DeviceUploadResult.KEYS_NEEDED,
        DeviceUploadResult.NOT_CONFIRMED,
        DeviceUploadResult.TEST_TIMEOUT,
        DeviceUploadResult.TEST_WAITS,
        DeviceUploadResult.TEST_UNKNOWN,
        DeviceUploadResult.ON_NOT_CONFIRMED,
        DeviceUploadResult.OFF_AGAIN,
        DeviceUploadResult.MAY_BE_ON,
    )
    Spacer(Modifier.height(8.dp))
    if (bad) WarningNote(line) else InfoNote(line)
}

/**
 * The target form. The provider first, then the values of its kind. Keys are held here in memory
 * only, never in saved instance state, and dropped once a Save leaves for the board, on Cancel and
 * when the card leaves. A Save the phone stops keeps them, so the owner fixes the field only.
 */
@Composable
private fun UploadFormBlock(state: DeviceConfigUiState, form: UploadForm, onAction: (DeviceConfigAction) -> Unit) {
    val upload = state.upload
    val editable = state.canEdit && !upload.working && !upload.testing
    var secrets by remember { mutableStateOf(UploadSecrets.NONE) }
    var replacing by remember { mutableStateOf(emptySet<UploadField>()) }
    // A new provider or store starts with no keys typed, and so does the form after a plan left with them.
    LaunchedEffect(form.preset, state.store.takeIf { form.preset == UploadPreset.HOSTED }, upload.plansSent) {
        secrets = UploadSecrets.NONE
        replacing = emptySet()
    }
    DisposableEffect(Unit) {
        onDispose {
            secrets = UploadSecrets.NONE
            replacing = emptySet()
        }
    }
    val uriHandler = LocalUriHandler.current

    BrandCard(tone = CardTone.SOFT, contentPadding = PaddingValues(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PresetPicker(form.preset, UploadPreset.offered(upload.thing), state.hostedRefusal, enabled = editable) { onAction(DeviceConfigAction.UploadPresetChosen(it)) }
            val preset = form.preset
            val draft = form.draft
            if (preset == null || draft == null) {
                TextButton(onClick = { onAction(DeviceConfigAction.UploadClose) }) { Text(stringResource(SharedRes.string.action_cancel)) }
                return@Column
            }
            // The app fills its values in, so they are shown and not typed.
            val hosted = preset == UploadPreset.HOSTED
            TextButton(onClick = { runCatching { uriHandler.openUri(HostedPlace.of(draft)?.guide?.takeIf { hosted } ?: preset.guideUrl) } }) { Text(stringResource(if (hosted) Res.string.upload_hosted_guide else Res.string.upload_provider_guide)) }
            if (hosted) {
                SourceCoopLogo(Modifier.padding(vertical = 6.dp))
                StorePicker(state, onAction)
                InfoNote(stringResource(Res.string.upload_hosted_note))
            } else {
                if (upload.startsFresh && upload.stored?.hasTarget == true) InfoNote(stringResource(Res.string.upload_fresh_note))
                InfoNote(stringResource(Res.string.upload_key_advice))
            }

            val refusal = state.hostedRefusal?.takeIf { UploadPreset.atGateway(draft) }
            refusal?.let { WarningNote(stringResource(refusalText(it))) }
            if (refusal == HostedRefusal.NEEDS_UPDATE) FirmwareGuideLink()
            OtherStoreNote(state)
            // Before the save, as the card says it only once the target is stored.
            if (refusal == null && hosted && !state.movingAtGateway && state.location.mobility == ThingMobility.MOVING) {
                WarningNote(stringResource(Res.string.upload_moving_hosted_note))
            }

            val problems = upload.problems(secrets)
            val fields = draft.fields
            // Every level shows the original data link once the board asked for it.
            val sourceShown = state.level.detailed || form.sourceAsked

            @Composable
            fun text(field: UploadField, value: String, placeholder: String? = null, keyboard: KeyboardType = KeyboardType.Text, hint: StringResource? = null) {
                if (field !in fields) return
                if (hosted) {
                    FixedValue(field, value)
                    return
                }
                UploadTextField(
                    field,
                    value,
                    problems[field],
                    show = form.checked || value.isNotEmpty() || upload.rejected == field,
                    rejected = upload.rejected == field,
                    enabled = editable,
                    placeholder = placeholder,
                    keyboard = keyboard,
                    hint = hint,
                    modifier = Modifier.focusWhenPointed(editable && state.pointer == DeviceConfigPointer.Upload(field), onAction),
                ) {
                    onAction(DeviceConfigAction.UploadValue(field, it))
                }
            }
            // Only firmware that knows the key shows it on page 9. A filled one is never hidden.
            val publicShown = upload.stored?.publicEndpoint?.let { hosted || preset.editableStore || state.level.detailed || it.isNotEmpty() } == true
            text(UploadField.ENDPOINT, draft.endpoint, preset.endpointPattern, KeyboardType.Uri)
            if (publicShown) text(UploadField.PUBLIC_ENDPOINT, draft.publicEndpoint, "https://data.example.org", KeyboardType.Uri, Res.string.upload_public_endpoint_hint)
            text(UploadField.REGION, draft.region)
            text(UploadField.BUCKET, draft.bucket)
            text(UploadField.SC_ACCOUNT, draft.scAccount)
            text(UploadField.SC_PRODUCT, draft.scProduct)
            text(UploadField.SC_SERVICE_ACCOUNT, draft.scServiceAccount)
            text(UploadField.AZ_ACCOUNT, draft.azAccount)
            text(UploadField.AZ_CONTAINER, draft.azContainer)
            text(UploadField.PREFIX, draft.prefix, "dev")

            val storeShown = !hosted && (preset.editableStore || state.level.developer)
            if (UploadField.STYLE in fields && storeShown) {
                ChoiceRow(Res.string.upload_field_style, listOf(S3Style.PATH to Res.string.upload_style_path, S3Style.VIRTUAL to Res.string.upload_style_virtual), draft.style, editable) {
                    onAction(DeviceConfigAction.UploadValue(UploadField.STYLE, it.wire))
                }
                problems[UploadField.STYLE]?.let { WarningNote(stringResource(problemText(it))) }
            }
            if (storeShown) {
                ChoiceRow(
                    Res.string.upload_field_create_only,
                    listOf(CreateOnly.AUTO to Res.string.upload_create_only_auto, CreateOnly.HEADER to Res.string.upload_create_only_header, CreateOnly.OFF to Res.string.upload_create_only_off),
                    draft.createOnly,
                    editable,
                ) { onAction(DeviceConfigAction.UploadValue(UploadField.CREATE_ONLY, it.wire)) }
            }
            if (UploadField.HTTP_LAN in fields && state.level.developer && !hosted) {
                SwitchRow(stringResource(Res.string.upload_field_http_lan), checked = draft.httpLan, enabled = editable, onCheckedChange = {
                    onAction(DeviceConfigAction.UploadValue(UploadField.HTTP_LAN, if (it) "1" else "0"))
                })
            }

            // Keys. Input only on a paired Bluetooth link. Always masked, and Android blocks captures meanwhile.
            val secretFields = fields.filter { it.secret }
            if (secretFields.isNotEmpty()) {
                val allowed = state.uploadSecretsAllowed
                if (allowed) rememberCredentialCaptureGuard(onScreenshot = {})
                secretFields.forEach { field ->
                    // The access key ID of the hosted place is the Thing UUID, which is no secret.
                    if (hosted && field == UploadField.KEY_ID) {
                        FixedValue(field, upload.thing.orEmpty())
                        return@forEach
                    }
                    val stored = upload.secretStored(field)
                    // A kept key the board refused opens its field, marked, so the owner sees which one.
                    if (stored && field !in replacing && upload.rejected != field) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            StatLine(stringResource(fieldLabel(field)), stringResource(Res.string.upload_secret_stored), modifier = Modifier.weight(1f))
                            TextButton(onClick = { replacing = replacing + field }, enabled = editable && allowed) { Text(stringResource(Res.string.rotate_button)) }
                        }
                    } else {
                        val value = secrets[field].orEmpty()
                        UploadTextField(
                            field,
                            value,
                            problems[field],
                            show = form.checked || value.isNotEmpty() || upload.rejected == field,
                            rejected = upload.rejected == field,
                            enabled = editable && allowed,
                            placeholder = null,
                            keyboard = KeyboardType.Password,
                            secret = true,
                        ) { typed -> secrets = secrets.with(field, typed.ifEmpty { null }) }
                        if (stored) {
                            TextButton(onClick = {
                                replacing = replacing - field
                                secrets = secrets.with(field, null)
                            }) { Text(stringResource(Res.string.upload_secret_keep)) }
                        }
                    }
                }
                when {
                    !state.overBle -> {
                        InfoNote(stringResource(Res.string.upload_secrets_need_ble))
                        OutlinePillButton(stringResource(Res.string.lan_reconnect_ble), onClick = { onAction(DeviceConfigAction.ReconnectOverBluetooth) }, enabled = state.ready && !state.snapshot.busy)
                    }
                    !allowed -> InfoNote(stringResource(Res.string.upload_secrets_need_pairing))
                    else -> InfoNote(stringResource(Res.string.upload_secret_remove_note))
                }
            }

            if (state.level.detailed) {
                text(UploadField.HOST_NAME, draft.hostName)
                text(UploadField.HOST_URL, draft.hostUrl, "https://", KeyboardType.Uri)
            }
            if (sourceShown) text(UploadField.SOURCE_URL, draft.sourceUrl, "https://", KeyboardType.Uri)
            if (UploadField.CA in fields && state.level.developer && !hosted) CaBlock(upload, draft.ca, problems[UploadField.CA], editable, onAction)

            // A problem whose control this level hides still blocks Save, so it is named here.
            if (form.checked) {
                val shown = buildSet {
                    if (storeShown) addAll(listOf(UploadField.STYLE, UploadField.CREATE_ONLY))
                    if (publicShown) add(UploadField.PUBLIC_ENDPOINT)
                    if (state.level.developer) addAll(listOf(UploadField.HTTP_LAN, UploadField.CA))
                    if (state.level.detailed) addAll(listOf(UploadField.HOST_NAME, UploadField.HOST_URL))
                    if (sourceShown) add(UploadField.SOURCE_URL)
                }
                problems.filterKeys { it in HIDEABLE && it !in shown }.forEach { (field, problem) ->
                    WarningNote(stringResource(Res.string.upload_problem_hidden, stringResource(fieldLabel(field)), stringResource(problemText(problem))))
                    if (problem == UploadProblem.NEEDS_UPDATE) FirmwareGuideLink()
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PillButton(
                    stringResource(Res.string.upload_save),
                    onClick = { onAction(DeviceConfigAction.UploadSave(secrets)) },
                    enabled = editable && !state.snapshot.syncRunning && refusal == null && !state.formAtOtherStore,
                )
                TextButton(onClick = {
                    secrets = UploadSecrets.NONE
                    replacing = emptySet()
                    onAction(DeviceConfigAction.UploadClose)
                }) { Text(stringResource(SharedRes.string.action_cancel)) }
            }
        }
    }
}

/** The fields whose control a level can hide, see [UploadFormBlock]. */
private val HIDEABLE = setOf(
    UploadField.PUBLIC_ENDPOINT,
    UploadField.STYLE,
    UploadField.CREATE_ONLY,
    UploadField.HTTP_LAN,
    UploadField.CA,
    UploadField.HOST_NAME,
    UploadField.HOST_URL,
    UploadField.SOURCE_URL,
)

/** A place that this sensor cannot take stays in the list, but off and with the reason. */
@Composable
private fun PresetPicker(preset: UploadPreset?, offered: List<UploadPreset>, refusal: HostedRefusal?, enabled: Boolean, onPick: (UploadPreset) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column {
        FitText(stringResource(Res.string.upload_provider), style = MaterialTheme.typography.labelSmall)
        OutlinedButton(onClick = { open = true }, enabled = enabled, shape = FloatingControl.SmallShape) {
            FitText(preset?.let { presetName(it) } ?: stringResource(Res.string.upload_provider_choose))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            offered.forEach { p ->
                val reason = refusal?.takeIf { p == UploadPreset.HOSTED }
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(presetName(p))
                            reason?.let { Text(stringResource(refusalText(it)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                    },
                    onClick = {
                        open = false
                        onPick(p)
                    },
                    enabled = reason == null,
                )
                if (reason == HostedRefusal.NEEDS_UPDATE) FirmwareGuideItem { open = false }
            }
        }
    }
}

@Composable
private fun <T> ChoiceRow(label: StringResource, choices: List<Pair<T, StringResource>>, current: T, enabled: Boolean, onPick: (T) -> Unit) {
    FitText(stringResource(label), style = MaterialTheme.typography.labelMedium)
    FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        choices.forEach { (value, text) ->
            val isSelected = value == current
            FilterChip(
                selected = isSelected,
                onClick = { onPick(value) },
                enabled = enabled,
                label = { FitText(stringResource(text)) },
                shape = FloatingControl.SmallShape,
                modifier = Modifier.semantics {
                    role = Role.RadioButton
                    selected = isSelected
                },
            )
        }
    }
}

/** A value the owner does not type. It stands under its label at the full width, as an id or a link is long. */
@Composable
private fun FixedValue(field: UploadField, value: String) {
    val shown = drawnValue(value.ifEmpty { NO_VALUE })
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        FitText(stringResource(fieldLabel(field)), style = MaterialTheme.typography.labelMedium)
        Text(shown, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.readsPlain(shown))
    }
}

@Composable
private fun UploadTextField(
    field: UploadField,
    value: String,
    problem: UploadProblem?,
    show: Boolean,
    rejected: Boolean,
    enabled: Boolean,
    placeholder: String?,
    keyboard: KeyboardType,
    secret: Boolean = false,
    hint: StringResource? = null,
    modifier: Modifier = Modifier,
    onChange: (String) -> Unit,
) {
    val visible = problem?.takeIf { show }
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(stringResource(fieldLabel(field))) },
        placeholder = placeholder?.let { { Text(it) } },
        singleLine = true,
        // A key stays masked, there is no reveal, so it is never on screen or copied.
        visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard, autoCorrectEnabled = false),
        isError = visible != null || rejected,
        supportingText = (visible?.let { problemText(it) } ?: Res.string.upload_problem_rejected.takeIf { rejected } ?: hint)?.let { res ->
            { Text(stringResource(res), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
        },
        enabled = enabled,
        modifier = modifier.fillMaxWidth().testTag("upload-${field.wire}"),
    )
}

/** The CA certificate, Developer only. Paste to replace, or remove the stored one. */
@Composable
private fun CaBlock(upload: DeviceUploadState, change: CaChange, problem: UploadProblem?, enabled: Boolean, onAction: (DeviceConfigAction) -> Unit) {
    val stored = upload.stored?.caSet == true && !upload.startsFresh
    val pem = (change as? CaChange.Replace)?.pem.orEmpty()
    OutlinedTextField(
        value = pem,
        onValueChange = { onAction(DeviceConfigAction.UploadCa(if (it.isEmpty()) CaChange.Keep else CaChange.Replace(it))) },
        label = { Text(stringResource(fieldLabel(UploadField.CA))) },
        minLines = 2,
        maxLines = 6,
        isError = problem != null && pem.isNotEmpty(),
        supportingText = problem?.takeIf { pem.isNotEmpty() }?.let { { Text(stringResource(problemText(it))) } },
        enabled = enabled && change != CaChange.Clear,
        modifier = Modifier.fillMaxWidth(),
    )
    if (stored) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(if (change == CaChange.Clear) Res.string.upload_ca_removed else Res.string.upload_ca_stored),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { onAction(DeviceConfigAction.UploadCa(if (change == CaChange.Clear) CaChange.Keep else CaChange.Clear)) }, enabled = enabled) {
                Text(stringResource(if (change == CaChange.Clear) Res.string.upload_secret_keep else Res.string.upload_ca_remove))
            }
        }
    }
}

internal fun fieldLabel(field: UploadField): StringResource = when (field) {
    UploadField.KIND -> Res.string.upload_provider
    UploadField.FLAVOR -> Res.string.upload_provider
    UploadField.ENDPOINT -> Res.string.upload_field_endpoint
    UploadField.PUBLIC_ENDPOINT -> Res.string.upload_field_public_endpoint
    UploadField.HTTP_LAN -> Res.string.upload_field_http_lan
    UploadField.REGION -> Res.string.upload_field_region
    UploadField.BUCKET -> Res.string.upload_field_bucket
    UploadField.STYLE -> Res.string.upload_field_style
    UploadField.KEY_ID -> Res.string.upload_field_key_id
    UploadField.SECRET -> Res.string.upload_field_secret
    UploadField.SC_ACCOUNT -> Res.string.upload_field_sc_account
    UploadField.SC_PRODUCT -> Res.string.upload_field_sc_product
    UploadField.SC_SERVICE_ACCOUNT -> Res.string.upload_field_sc_service_account
    UploadField.SC_KEY -> Res.string.upload_field_sc_key
    UploadField.AZ_ACCOUNT -> Res.string.upload_field_az_account
    UploadField.AZ_CONTAINER -> Res.string.upload_field_az_container
    UploadField.AZ_SAS -> Res.string.upload_field_az_sas
    UploadField.CA -> Res.string.upload_field_ca
    UploadField.PREFIX -> Res.string.upload_field_prefix
    UploadField.HOST_NAME -> Res.string.upload_field_host_name
    UploadField.HOST_URL -> Res.string.upload_field_host_url
    UploadField.SOURCE_URL -> Res.string.upload_field_source_url
    UploadField.CREATE_ONLY -> Res.string.upload_field_create_only
}

internal fun problemText(problem: UploadProblem): StringResource = when (problem) {
    UploadProblem.REQUIRED -> Res.string.upload_problem_required
    UploadProblem.LENGTH -> Res.string.upload_problem_length
    UploadProblem.CHARSET -> Res.string.upload_problem_charset
    UploadProblem.KEY_ID_SEPARATOR -> Res.string.upload_problem_key_id_separator
    UploadProblem.FORMAT -> Res.string.upload_problem_format
    UploadProblem.BUCKET_RESERVED -> Res.string.upload_problem_bucket_reserved
    UploadProblem.SCHEME -> Res.string.upload_problem_scheme
    UploadProblem.HTTP_NOT_PRIVATE -> Res.string.upload_problem_http_private
    UploadProblem.VIRTUAL_REFUSED -> Res.string.upload_problem_virtual
    UploadProblem.CHECKSUM -> Res.string.upload_problem_checksum
    UploadProblem.SAS_SCOPE -> Res.string.upload_problem_sas_scope
    UploadProblem.SAS_PERMISSIONS -> Res.string.upload_problem_sas_permissions
    UploadProblem.SAS_EXPIRY -> Res.string.upload_problem_sas_expiry
    UploadProblem.SAS_POLICY -> Res.string.upload_problem_sas_policy
    UploadProblem.SAS_PROTOCOL -> Res.string.upload_problem_sas_protocol
    UploadProblem.CA_FORMAT -> Res.string.upload_problem_ca
    UploadProblem.NEEDS_UPDATE -> Res.string.upload_problem_needs_update
}

/** The one code with which a store says that it never takes this file for its content. */
private const val NOT_ACCEPTED = "ObjectNotAccepted"

internal fun refusalText(refusal: HostedRefusal): StringResource = when (refusal) {
    HostedRefusal.NEEDS_UPDATE -> Res.string.upload_hosted_needs_update
    HostedRefusal.MOBILITY_UNKNOWN -> Res.string.upload_hosted_mobility_unknown
    HostedRefusal.NO_RECEIVER -> Res.string.upload_hosted_no_receiver
}

/**
 * The words for [error]. The gateway of Walkthru.Earth answers with codes of its own for what it does not take
 * (opensensor-registry `gateway/src/files.ts`), and [code] then says more than the class of the error. Any store
 * may answer [http] 400 with [NOT_ACCEPTED] ("Refused files" in the profile). Newer firmware steps over that file and
 * counts it ([UploadStatus.refused]), v0.1.0 stops at it. [tests] names the store for tests.
 */
internal fun errorText(error: UploadError, code: String?, gateway: Boolean, http: Int? = null, tests: Boolean = false): StringResource = if (http == 400 && code == NOT_ACCEPTED) {
    Res.string.upload_err_not_accepted
} else if (tests && error == UploadError.DNS) {
    Res.string.upload_err_dns_tests
} else {
    when (code.takeIf { gateway }) {
        "MovingThing" -> Res.string.upload_err_hosted_moving
        "LicenseNotAllowed" -> Res.string.upload_err_hosted_license
        "PublicEndpointWrong" -> Res.string.upload_err_hosted_public_endpoint
        "InvalidItem" -> Res.string.upload_err_hosted_item
        "InvalidCollection" -> Res.string.upload_err_hosted_collection
        "InvalidAccessKeyId" -> Res.string.upload_err_hosted_key
        "SignatureDoesNotMatch" -> Res.string.upload_err_hosted_secret
        "DateInFuture" -> Res.string.upload_err_hosted_date
        else -> errorText(error)
    }
}

internal fun errorText(error: UploadError): StringResource = when (error) {
    UploadError.CONFIG -> Res.string.upload_err_config
    UploadError.AUTH -> Res.string.upload_err_auth
    UploadError.EXPIRED -> Res.string.upload_err_expired
    UploadError.NOT_FOUND -> Res.string.upload_err_not_found
    UploadError.REGION -> Res.string.upload_err_region
    UploadError.REJECTED -> Res.string.upload_err_rejected
    UploadError.HTTP_REFUSED -> Res.string.upload_err_http_refused
    UploadError.SKEW -> Res.string.upload_err_skew
    UploadError.CONFLICT -> Res.string.upload_err_conflict
    UploadError.THROTTLED -> Res.string.upload_err_throttled
    UploadError.SERVER -> Res.string.upload_err_server
    UploadError.STS -> Res.string.upload_err_sts
    UploadError.DNS -> Res.string.upload_err_dns
    UploadError.CONNECT -> Res.string.upload_err_connect
    UploadError.TLS -> Res.string.upload_err_tls
    UploadError.TIMEOUT -> Res.string.upload_err_timeout
    UploadError.IO -> Res.string.upload_err_io
    UploadError.OFFLINE -> Res.string.upload_err_offline
    UploadError.CLOCK -> Res.string.upload_err_clock
}
