package space.opensensor.device

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.datetime.TimeZone
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import space.opensensor.designsystem.InfoNote
import space.opensensor.designsystem.OutlinePillButton
import space.opensensor.designsystem.PillButton
import space.opensensor.designsystem.WarningNote
import space.opensensor.designsystem.appLocale
import space.opensensor.designsystem.rememberNowMillis
import space.opensensor.device.resources.Res
import space.opensensor.device.resources.lan_reconnect_ble
import space.opensensor.device.resources.place_asking
import space.opensensor.device.resources.place_end
import space.opensensor.device.resources.place_ended
import space.opensensor.device.resources.place_fault
import space.opensensor.device.resources.place_full
import space.opensensor.device.resources.place_go_on
import space.opensensor.device.resources.place_key_ended
import space.opensensor.device.resources.place_later
import space.opensensor.device.resources.place_needs_bluetooth
import space.opensensor.device.resources.place_needs_new_key
import space.opensensor.device.resources.place_needs_pairing
import space.opensensor.device.resources.place_no_answer
import space.opensensor.device.resources.place_no_browser
import space.opensensor.device.resources.place_no_store
import space.opensensor.device.resources.place_not_for_this
import space.opensensor.device.resources.place_not_taken
import space.opensensor.device.resources.place_offer
import space.opensensor.device.resources.place_offer_title
import space.opensensor.device.resources.place_often
import space.opensensor.device.resources.place_on
import space.opensensor.device.resources.place_open
import space.opensensor.device.resources.place_open_again
import space.opensensor.device.resources.place_page
import space.opensensor.device.resources.place_page_closed
import space.opensensor.device.resources.place_refused
import space.opensensor.device.resources.place_said_yes
import space.opensensor.device.resources.place_sending
import space.opensensor.device.resources.place_sensor_busy
import space.opensensor.device.resources.place_slow
import space.opensensor.device.resources.place_test_waits
import space.opensensor.device.resources.place_tests_closed
import space.opensensor.device.resources.place_waiting
import space.opensensor.strings.resources.action_try_again
import space.opensensor.strings.resources.Res as SharedRes

/** The address that answers questions about a place, the one on the page of the desk. */
internal const val PLACE_EMAIL = "hi@walkthru.earth"

/** What the person can do at a [PlaceStep], the main thing first. */
internal enum class PlaceTap { OPEN_PAGE, GO_ON, RECONNECT }

/** The sentence of each step and the ways on from it. Steps with no way on end by themselves or need nobody. */
internal class PlaceWords(val text: StringResource, val warns: Boolean = false, val runs: Boolean = false, val taps: List<Pair<PlaceTap, StringResource>> = emptyList())

/** Without the way to the page when it is not [offered]. */
internal fun PlaceWords.offering(offered: Boolean): PlaceWords = if (offered) this else PlaceWords(text, warns, runs, taps.filter { (tap, _) -> tap != PlaceTap.OPEN_PAGE })

/** The next visit could begin, and after no answer nobody knows whether the desk has places for it. */
internal fun isDue(laterAt: Long?, nowS: Long): Boolean = laterAt != null && nowS >= laterAt

internal fun placeWords(step: PlaceStep): PlaceWords = when (step) {
    PlaceStep.OFFER -> PlaceWords(Res.string.place_offer, taps = listOf(PlaceTap.OPEN_PAGE to Res.string.place_open))
    PlaceStep.FULL -> PlaceWords(Res.string.place_full)
    PlaceStep.TESTS_CLOSED -> PlaceWords(Res.string.place_tests_closed)
    PlaceStep.PAGE -> PlaceWords(Res.string.place_page, taps = listOf(PlaceTap.GO_ON to Res.string.place_said_yes, PlaceTap.OPEN_PAGE to Res.string.place_open_again))
    PlaceStep.ASKING -> PlaceWords(Res.string.place_asking, runs = true)
    PlaceStep.WAITING -> PlaceWords(Res.string.place_waiting, runs = true, taps = listOf(PlaceTap.GO_ON to SharedRes.string.action_try_again))
    PlaceStep.SLOW -> PlaceWords(Res.string.place_slow)
    PlaceStep.NO_ANSWER -> PlaceWords(Res.string.place_no_answer, warns = true, taps = listOf(PlaceTap.GO_ON to SharedRes.string.action_try_again, PlaceTap.OPEN_PAGE to Res.string.place_open_again))
    PlaceStep.REFUSED -> PlaceWords(Res.string.place_refused, warns = true, taps = listOf(PlaceTap.OPEN_PAGE to Res.string.place_open_again, PlaceTap.GO_ON to Res.string.place_said_yes))
    PlaceStep.LATER -> PlaceWords(Res.string.place_later, warns = true, taps = listOf(PlaceTap.GO_ON to Res.string.place_said_yes))
    PlaceStep.PAGE_CLOSED -> PlaceWords(Res.string.place_page_closed, warns = true)
    PlaceStep.FAULT -> PlaceWords(Res.string.place_fault, warns = true)
    PlaceStep.SENDING -> PlaceWords(Res.string.place_sending, runs = true)
    PlaceStep.NEEDS_BLUETOOTH -> PlaceWords(Res.string.place_needs_bluetooth, warns = true, taps = listOf(PlaceTap.GO_ON to Res.string.place_go_on, PlaceTap.RECONNECT to Res.string.lan_reconnect_ble))
    PlaceStep.NEEDS_PAIRING -> PlaceWords(Res.string.place_needs_pairing, warns = true, taps = listOf(PlaceTap.GO_ON to Res.string.place_go_on))
    PlaceStep.SENSOR_BUSY -> PlaceWords(Res.string.place_sensor_busy, warns = true, taps = listOf(PlaceTap.GO_ON to Res.string.place_go_on))
    PlaceStep.TEST_WAITS -> PlaceWords(Res.string.place_test_waits, taps = listOf(PlaceTap.GO_ON to Res.string.place_go_on))
    PlaceStep.NOT_TAKEN -> PlaceWords(Res.string.place_not_taken, warns = true, taps = listOf(PlaceTap.OPEN_PAGE to Res.string.place_open_again))
    PlaceStep.NOT_FOR_THIS -> PlaceWords(Res.string.place_not_for_this, warns = true)
    PlaceStep.NO_STORE -> PlaceWords(Res.string.place_no_store, warns = true, taps = listOf(PlaceTap.OPEN_PAGE to SharedRes.string.action_try_again))
    PlaceStep.NO_BROWSER -> PlaceWords(Res.string.place_no_browser, warns = true, taps = listOf(PlaceTap.OPEN_PAGE to SharedRes.string.action_try_again))
    PlaceStep.ENDED -> PlaceWords(Res.string.place_ended, warns = true)
    PlaceStep.KEY_ENDED -> PlaceWords(Res.string.place_key_ended, warns = true, taps = listOf(PlaceTap.OPEN_PAGE to Res.string.place_open))
    PlaceStep.NEEDS_NEW_KEY -> PlaceWords(Res.string.place_needs_new_key, warns = true)
    PlaceStep.ON -> PlaceWords(Res.string.place_on)
}

/** The steps in which the page is the next thing, so the person compares the characters of the sensor there. */
private val SHOWS_END = setOf(PlaceStep.OFFER, PlaceStep.PAGE, PlaceStep.REFUSED, PlaceStep.NOT_TAKEN, PlaceStep.KEY_ENDED)

private const val TICK_MS = 10_000L

/**
 * The way to a place at the store of Walkthru.Earth with nothing typed ([HostedPlaceController]). Nothing while it has
 * no step, as with the switch in the code off, and nothing while the form for a store of one's own is open. It never
 * shows the key, the receipt or the link. At the Developer level the store can be chosen also while there is no step, as
 * the store for tests may take a sensor when the public network does not.
 */
@Composable
internal fun PlaceBlock(state: DeviceConfigUiState, onAction: (DeviceConfigAction) -> Unit, modifier: Modifier = Modifier) {
    if (state.upload.form != null) return
    val nowS = rememberNowMillis(periodMs = TICK_MS) / 1000
    val step = state.place.stepAt(nowS)
    if (step == null) {
        if (state.place.open && state.level.developer) StorePicker(state, onAction, modifier.padding(top = 12.dp))
        return
    }
    val words = placeWords(step).offering(step != PlaceStep.NO_ANSWER || !isDue(state.place.laterAt, nowS))
    val uriHandler = LocalUriHandler.current
    val language = if (appLocale().language == "ar") PlaceLanguage.ARABIC else PlaceLanguage.ENGLISH
    Column(modifier.fillMaxWidth().padding(top = 12.dp).testTag("place-block"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(Res.string.place_offer_title), style = MaterialTheme.typography.titleSmall)
        StorePicker(state, onAction)
        val later = state.place.laterAt?.let { formatEpoch(it, TimeZone.currentSystemDefault(), "EEE d MMM HH:mm") }.orEmpty()
        val text = stringResource(words.text, PLACE_EMAIL, later)
        // A step follows the one before with no tap, so a screen reader says each one.
        val spoken = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
        if (words.warns) WarningNote(text, spoken) else InfoNote(text, spoken)
        if (step in SHOWS_END) InfoNote(stringResource(Res.string.place_end, state.place.end))
        if (state.place.often && (step == PlaceStep.LATER || words.taps.any { (tap, _) -> tap == PlaceTap.OPEN_PAGE })) InfoNote(stringResource(Res.string.place_often, PLACE_EMAIL))
        if (words.runs) LinearProgressIndicator(Modifier.fillMaxWidth())
        val taps = words.taps.filter { (tap, _) -> tap != PlaceTap.RECONNECT || (state.ready && !state.overBle) }
        if (taps.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                taps.forEachIndexed { i, (tap, label) ->
                    val click = {
                        onAction(
                            when (tap) {
                                PlaceTap.OPEN_PAGE -> DeviceConfigAction.PlaceOpenPage(language) { link -> runCatching { uriHandler.openUri(link) }.isSuccess }
                                PlaceTap.GO_ON -> DeviceConfigAction.PlaceGoOn
                                PlaceTap.RECONNECT -> DeviceConfigAction.ReconnectOverBluetooth
                            },
                        )
                    }
                    if (i == 0) PillButton(stringResource(label), click, arrow = false) else OutlinePillButton(stringResource(label), click)
                }
            }
        }
    }
}
