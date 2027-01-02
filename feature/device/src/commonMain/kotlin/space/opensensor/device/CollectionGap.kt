package space.opensensor.device

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import space.opensensor.data.protocol.CollectionState
import space.opensensor.data.protocol.UploadField
import space.opensensor.designsystem.BodyText
import space.opensensor.designsystem.FitText
import space.opensensor.designsystem.OutlinePillButton
import space.opensensor.designsystem.PillButton
import space.opensensor.designsystem.WarningNote
import space.opensensor.device.resources.Res
import space.opensensor.device.resources.publish_no_host_url
import space.opensensor.device.resources.publish_no_provider
import space.opensensor.device.resources.publish_no_source_url
import space.opensensor.device.resources.publish_no_target
import space.opensensor.device.resources.publish_unknown
import space.opensensor.device.resources.upload_edit
import space.opensensor.device.resources.upload_gap_anyway
import space.opensensor.device.resources.upload_gap_effect
import space.opensensor.device.resources.upload_gap_fill
import space.opensensor.device.resources.upload_gap_title
import space.opensensor.model.SiteField
import space.opensensor.strings.resources.action_cancel
import space.opensensor.strings.resources.Res as SharedRes

/**
 * Why the board will upload its files without the Thing Collection, from page 11 `collection`. The
 * app says so before it turns upload on, and in the card while upload is on. It never refuses the
 * upload. [siteField] is the owner detail to fill in, null when the storage settings hold the fix.
 */
enum class CollectionGap(val words: StringResource, val siteField: SiteField?) {
    NO_TARGET(Res.string.publish_no_target, null),
    NO_PROVIDER(Res.string.publish_no_provider, SiteField.PROVIDER),
    NO_HOST_URL(Res.string.publish_no_host_url, SiteField.URL),
    NO_SOURCE_URL(Res.string.publish_no_source_url, null),

    /** Page 11 could not be read, holds no `collection`, or holds a word this app does not know. */
    UNKNOWN(Res.string.publish_unknown, SiteField.PROVIDER),
    ;

    companion object {
        /** The gap page 11 reports, null only when it says `ok`. */
        fun of(collection: CollectionState?): CollectionGap? = when (collection) {
            CollectionState.OK -> null
            CollectionState.NO_TARGET -> NO_TARGET
            CollectionState.NO_PROVIDER -> NO_PROVIDER
            CollectionState.NO_HOST_URL -> NO_HOST_URL
            CollectionState.NO_SOURCE_URL -> NO_SOURCE_URL
            null -> UNKNOWN
        }
    }
}

/**
 * The gap the card shows while upload is on. Null while the card is stale, as page 8 and 11 may not
 * be the board's, and when the dropped keys warning already says why the storage is not complete.
 */
val DeviceUploadState.gapWhileOn: CollectionGap?
    get() {
        if (supported != true || stale || stored?.on != true) return null
        return CollectionGap.of(status?.collection).takeUnless { it == CollectionGap.NO_TARGET && keysDropped }
    }

/** The one field the owner was sent to, see [DeviceConfigController.fixCollection]. */
sealed interface DeviceConfigPointer {
    /** A field of the Site card. It takes the focus once the list [reached] the card. */
    data class Site(val field: SiteField, val reached: Boolean = false) : DeviceConfigPointer

    /** A field of the open storage form, in the card the owner tapped. */
    data class Upload(val field: UploadField) : DeviceConfigPointer
}

/**
 * The index of the card [of] in a list of [totalItems] that ends with [deviceSettingsItems], so with the [sections]
 * cards and [CARDS_AFTER_SECTIONS]. The Site card when none is named, null when the list does not show it.
 */
internal fun cardIndex(totalItems: Int, sections: List<DeviceSection>, of: DeviceSection = DeviceSection.Location): Int? =
    (totalItems - CARDS_AFTER_SECTIONS - sections.size).takeIf { it >= 0 && of in sections }?.let { it + sections.indexOf(of) }

/** The card of the page *Give away*, which comes after all sections. */
internal const val CARDS_AFTER_SECTIONS = 1

/** Scrolls [list], which ends with [deviceSettingsItems], to the Site card the owner was sent to. */
@Composable
fun FollowPointer(state: DeviceConfigUiState, list: LazyListState, onAction: (DeviceConfigAction) -> Unit) {
    val pointer = state.pointer
    val sections by rememberUpdatedState(state.sections)
    val latest by rememberUpdatedState(onAction)
    LaunchedEffect(pointer) {
        if (pointer !is DeviceConfigPointer.Site || pointer.reached) return@LaunchedEffect
        // A page that just opened, as after a rotation, has no items until its first layout.
        snapshotFlow { list.layoutInfo.totalItemsCount }.first { it > 0 }
        cardIndex(list.layoutInfo.totalItemsCount, sections)?.let { list.scrollToItem(it) }
        latest(DeviceConfigAction.PointerReached)
    }
}

/**
 * Opens a page at its Cloud upload card. The card is there once the sensor's settings were read, so this
 * waits for it, once, and gives up when the person scrolls first.
 */
@Composable
fun OpenAtUpload(state: DeviceConfigUiState, list: LazyListState) {
    val sections by rememberUpdatedState(state.sections)
    var done by rememberSaveable { mutableStateOf(false) }
    if (done) return
    LaunchedEffect(list) {
        snapshotFlow {
            val index = cardIndex(list.layoutInfo.totalItemsCount, sections, DeviceSection.Upload)
            if (list.isScrollInProgress) SCROLLED else index
        }.filterNotNull().first { index -> index == SCROLLED || list.opensAtUpload(index) }
        done = true
    }
}

private const val SCROLLED = -1

/** The key of the Cloud upload card in the list of Device settings. */
internal const val UPLOAD_CARD_KEY = "upload"

/** Scrolls to [index] and says whether the card stands there. The list can still be one layout behind its sections. */
private suspend fun LazyListState.opensAtUpload(index: Int): Boolean {
    scrollToItem(index)
    return layoutInfo.visibleItemsInfo.any { it.key == UPLOAD_CARD_KEY }
}

/** Takes the focus once when [pointed], which also scrolls the field into view, then drops the pointer. */
@Composable
internal fun Modifier.focusWhenPointed(pointed: Boolean, onAction: (DeviceConfigAction) -> Unit): Modifier {
    val requester = remember { FocusRequester() }
    val latest by rememberUpdatedState(onAction)
    LaunchedEffect(pointed) {
        if (pointed) {
            requester.requestFocus()
            latest(DeviceConfigAction.PointerDone)
        }
    }
    return focusRequester(requester)
}

@Composable
private fun CollectionGap.fixLabel(): String = stringResource(if (siteField != null) Res.string.upload_gap_fill else Res.string.upload_edit)

/**
 * The card's hint while upload is on. Upload stays on. The button leads to the missing owner detail.
 * A storage reason has none, as the card's own Change storage button sits right below. What a missing
 * summary means for the files is in the card's info sheet.
 */
@Composable
internal fun CollectionGapNote(gap: CollectionGap, canFix: Boolean, onFix: () -> Unit) {
    Column(Modifier.testTag("upload-gap").semantics { liveRegion = LiveRegionMode.Polite }) {
        Spacer(Modifier.height(8.dp))
        WarningNote(stringResource(gap.words))
        if (gap.siteField != null) {
            Spacer(Modifier.height(8.dp))
            OutlinePillButton(gap.fixLabel(), onClick = onFix, enabled = canFix)
        }
    }
}

/**
 * Asked before upload turns on while the board has no Collection to publish. Filling in the details
 * is the main action. Upload anyway goes on to the consent. Cancel and a tap outside send nothing.
 */
@Composable
internal fun CollectionGapDialog(gap: CollectionGap, onFix: () -> Unit, onUploadAnyway: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { FitText(stringResource(Res.string.upload_gap_title), Modifier.semantics { heading() }) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                BodyText(stringResource(gap.words))
                Spacer(Modifier.height(8.dp))
                BodyText(stringResource(Res.string.upload_gap_effect))
            }
        },
        confirmButton = { PillButton(gap.fixLabel(), onClick = onFix) },
        dismissButton = {
            TextButton(onClick = onDismiss) { FitText(stringResource(SharedRes.string.action_cancel)) }
            TextButton(onClick = onUploadAnyway) { FitText(stringResource(Res.string.upload_gap_anyway)) }
        },
    )
}
