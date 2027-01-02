package space.opensensor.device

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import space.opensensor.data.history.OpenSensorFooter
import space.opensensor.data.protocol.CollectionState
import space.opensensor.data.protocol.ThingMobility
import space.opensensor.designsystem.BrandCard
import space.opensensor.designsystem.CardHeader
import space.opensensor.designsystem.CardTone
import space.opensensor.designsystem.FitText
import space.opensensor.designsystem.InfoContent
import space.opensensor.designsystem.InfoNote
import space.opensensor.designsystem.LeftToRight
import space.opensensor.designsystem.OutlinePillButton
import space.opensensor.designsystem.WarningNote
import space.opensensor.designsystem.cardSemantics
import space.opensensor.device.resources.Res
import space.opensensor.device.resources.publish_by
import space.opensensor.device.resources.publish_copied
import space.opensensor.device.resources.publish_copy
import space.opensensor.device.resources.publish_hide
import space.opensensor.device.resources.publish_host
import space.opensensor.device.resources.publish_info
import space.opensensor.device.resources.publish_info_more
import space.opensensor.device.resources.publish_license
import space.opensensor.device.resources.publish_license_value
import space.opensensor.device.resources.publish_mirror
import space.opensensor.device.resources.publish_name_board
import space.opensensor.device.resources.publish_not_written
import space.opensensor.device.resources.publish_partial
import space.opensensor.device.resources.publish_show
import space.opensensor.device.resources.publish_title
import space.opensensor.device.resources.publish_where
import space.opensensor.device.resources.registry_copy
import space.opensensor.device.resources.registry_hint
import space.opensensor.device.resources.registry_open
import space.opensensor.device.resources.site_name
import space.opensensor.stac.CollectionPreview
import space.opensensor.stac.CollectionStorage
import space.opensensor.stac.ThingCollections
import space.opensensor.stac.ThingOwner

/**
 * What the board will publish as its Thing Collection (#266), from the owner site of pages 5 and 6
 * and the committed upload target of pages 8 to 12 the card already read, the `INFO` Thing id and the
 * page 1 mobility. Saved values only, since the board writes from those. Null while the card shows no
 * stored target, while the target or the site may not be the board's ([DeviceUploadState.stale],
 * [DeviceSiteState.stale]), while the site was not read, and when the app cannot name the board's
 * storage ([ThingOwner.of]). Null too when the board has no site keys. Firmware stored the site keys
 * (#148) before the `up.` keys (#144), so such a board has no uploader and writes no Collection, and
 * there is no Site card to point at. It reads nothing and sends nothing.
 */
val DeviceConfigUiState.publishPreview: CollectionPreview?
    get() {
        if (!upload.hasTarget || upload.stale || site.supported != true || site.stale) return null
        val target = upload.stored ?: return null
        val owner = ThingOwner.of(site.stored, target) ?: return null
        val mobility = location.mobility?.let { OpenSensorFooter.Mobility.of(it.wire) }
        return CollectionPreview.of(owner, snapshot.info?.thing, mobility)
    }

/** The form of the registry, which adds a Thing to the public list and its map. It opens in the browser. */
internal const val REGISTRY_FORM = "https://registry.opensensor.space/admin/"

/**
 * The address the form of the registry asks for, once the sensor has uploaded to a storage of its owner and publishes a
 * Collection. Null at a place of Walkthru.Earth, which has its own way to the list. Null too unless the sensor is set to Fixed,
 * since an entry for a moving one leads everybody to its trips, and the app does not propose that. It reads nothing and sends nothing.
 */
val DeviceConfigUiState.registryAddress: String?
    get() {
        val target = upload.stored?.takeIf { upload.hasTarget && !upload.stale && !UploadPreset.atWalkthru(it) } ?: return null
        val status = upload.status
        if (status?.lastOk == null || status.collection != CollectionState.OK || location.mobility != ThingMobility.FIXED) return null
        return snapshot.info?.thing?.let { CollectionStorage.address(target, it) }
    }

/**
 * [publishPreview] built once per change of what it reads, so a recomposition of the card neither
 * builds the Collection nor encodes its file again.
 */
@Composable
internal fun rememberPublishPreview(state: DeviceConfigUiState): CollectionPreview? {
    val inputs = state.publishPreviewInputs
    return remember(inputs) { state.publishPreview }
}

/**
 * Every value [publishPreview] reads, the key of [rememberPublishPreview]. A value missing here would
 * leave the card on an old preview, which `PublishPreviewTest` checks for each input.
 */
internal val DeviceConfigUiState.publishPreviewInputs: List<Any?>
    get() = listOf(
        upload.hasTarget,
        upload.stale,
        upload.stored,
        site.supported,
        site.stale,
        site.stored,
        snapshot.info?.thing,
        location.mobility,
    )

/** The plain words for why the board publishes no Collection, the same as [CollectionGap] shows. */
internal fun CollectionPreview.Refused.words(): StringResource = CollectionGap.of(reason)?.words ?: Res.string.publish_not_written

/**
 * The read only "What the sensor will publish" panel of the Cloud upload card. The facts first, read
 * out in order, then the summary file on request with a Copy button. A refusal shows its reason
 * instead. The file holds no key, the target the card read has none.
 */
@Composable
internal fun PublishPreviewPanel(preview: CollectionPreview, modifier: Modifier = Modifier, registryAddress: String? = null) {
    BrandCard(modifier = modifier.testTag("publish-preview"), tone = CardTone.SOFT, contentPadding = PaddingValues(14.dp)) {
        val title = stringResource(Res.string.publish_title)
        CardHeader(title, info = InfoContent(title, stringResource(Res.string.publish_info), stringResource(Res.string.publish_info_more)))
        Spacer(Modifier.height(6.dp))
        when (preview) {
            is CollectionPreview.Refused -> WarningNote(stringResource(preview.words()), Modifier.testTag("publish-refused"))
            CollectionPreview.NotWritten -> WarningNote(stringResource(Res.string.publish_not_written), Modifier.testTag("publish-refused"))
            is CollectionPreview.Ready -> {
                ReadyPreview(preview)
                registryAddress?.let { RegistryHint(it) }
            }
        }
    }
}

@Composable
private fun ReadyPreview(preview: CollectionPreview.Ready) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Fact(stringResource(Res.string.site_name), preview.title ?: stringResource(Res.string.publish_name_board))
        preview.producer?.let { Fact(stringResource(Res.string.publish_by), it.name) }
        Fact(stringResource(Res.string.publish_host), listOfNotNull(preview.host.name, preview.host.url ?: preview.host.email).joinToString("\n"))
        preview.mirrorOf?.let { Fact(stringResource(Res.string.publish_mirror), it) }
        Fact(stringResource(Res.string.publish_where), preview.location)
        Fact(
            stringResource(Res.string.publish_license),
            if (preview.license == ThingCollections.LICENSE) stringResource(Res.string.publish_license_value) else preview.license,
        )
    }
    var open by rememberSaveable { mutableStateOf(false) }
    var copied by remember(preview) { mutableStateOf(false) }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    Spacer(Modifier.height(10.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinePillButton(stringResource(if (open) Res.string.publish_hide else Res.string.publish_show), onClick = { open = !open })
        if (open) {
            OutlinePillButton(
                stringResource(Res.string.publish_copy),
                onClick = {
                    scope.launch {
                        clipboard.setClipEntry(plainTextClip(preview.text))
                        copied = true
                    }
                },
            )
        }
    }
    if (copied && open) {
        Text(
            stringResource(Res.string.publish_copied),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
    if (open) {
        Spacer(Modifier.height(8.dp))
        InfoNote(stringResource(Res.string.publish_partial))
        Spacer(Modifier.height(6.dp))
        SelectionContainer {
            LeftToRight { Text(preview.text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth().testTag("publish-json")) }
        }
    }
}

/** How a sensor with a storage of its owner comes on the public list of the network. The two buttons copy an address and open a page, no more. */
@Composable
private fun RegistryHint(address: String) {
    var copied by remember(address) { mutableStateOf(false) }
    val clipboard = LocalClipboard.current
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    Column(Modifier.padding(top = 14.dp).testTag("registry-hint"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(Res.string.registry_hint), style = MaterialTheme.typography.bodyMedium)
        SelectionContainer { LeftToRight { Text(address, style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth()) } }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinePillButton(
                stringResource(Res.string.registry_copy),
                onClick = {
                    scope.launch {
                        clipboard.setClipEntry(plainTextClip(address))
                        copied = true
                    }
                },
            )
            OutlinePillButton(stringResource(Res.string.registry_open), onClick = { runCatching { uriHandler.openUri(REGISTRY_FORM) } })
        }
        if (copied) {
            Text(
                stringResource(Res.string.publish_copied),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

/** A label over its value, read as one element, so a long link wraps under its label at any text size. */
@Composable
internal fun Fact(label: String, value: String) {
    Column(Modifier.fillMaxWidth().cardSemantics()) {
        FitText(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}
