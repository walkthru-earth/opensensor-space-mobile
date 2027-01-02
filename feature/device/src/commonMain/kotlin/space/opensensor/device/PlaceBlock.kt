package space.opensensor.device

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import space.opensensor.device.resources.place_back_to_trips
import space.opensensor.device.resources.place_end
import space.opensensor.device.resources.place_ended
import space.opensensor.device.resources.place_ends_trips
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
import space.opensensor.device.resources.trips_agreed
import space.opensensor.device.resources.trips_asking
import space.opensensor.device.resources.trips_block_title
import space.opensensor.device.resources.trips_clock_wrong
import space.opensensor.device.resources.trips_count_from
import space.opensensor.device.resources.trips_ended
import space.opensensor.device.resources.trips_ended_later
import space.opensensor.device.resources.trips_fault
import space.opensensor.device.resources.trips_fixed
import space.opensensor.device.resources.trips_fixed_off
import space.opensensor.device.resources.trips_held
import space.opensensor.device.resources.trips_later
import space.opensensor.device.resources.trips_move
import space.opensensor.device.resources.trips_needs_update
import space.opensensor.device.resources.trips_no_answer
import space.opensensor.device.resources.trips_not_for_this
import space.opensensor.device.resources.trips_off
import space.opensensor.device.resources.trips_off_ready
import space.opensensor.device.resources.trips_offer
import space.opensensor.device.resources.trips_on
import space.opensensor.device.resources.trips_other_phone
import space.opensensor.device.resources.trips_page_closed
import space.opensensor.device.resources.trips_ready
import space.opensensor.device.resources.trips_refused
import space.opensensor.device.resources.trips_setting
import space.opensensor.device.resources.trips_stay_fixed
import space.opensensor.device.resources.trips_stays
import space.opensensor.device.resources.trips_turn_on
import space.opensensor.device.resources.upload_store_new_id
import space.opensensor.strings.resources.action_not_now
import space.opensensor.strings.resources.action_try_again
import space.opensensor.strings.resources.Res as SharedRes

/** The address that answers questions about a place, the one on the page of the desk. */
internal const val PLACE_EMAIL = "hi@walkthru.earth"

/** What the person can do at a [PlaceStep], the main thing first. */
internal enum class PlaceTap { OPEN_PAGE, GO_ON, RECONNECT, MOVE, LEAVE, FIXED, TRIPS }

/** The sentence of each step and the ways on from it. Steps with no way on end by themselves or need nobody. */
internal class PlaceWords(val text: StringResource, val warns: Boolean = false, val runs: Boolean = false, val taps: List<Pair<PlaceTap, StringResource>> = emptyList())

/** Without the way to the page when it is not [offered]. */
internal fun PlaceWords.offering(offered: Boolean): PlaceWords = if (offered) this else PlaceWords(text, warns, runs, taps.filter { (tap, _) -> tap != PlaceTap.OPEN_PAGE })

private fun PlaceWords.and(tap: Pair<PlaceTap, StringResource>) = PlaceWords(text, warns, runs, taps + tap)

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
    PlaceStep.NEEDS_UPDATE, PlaceStep.OTHER_PHONE, PlaceStep.CLOCK_WRONG, PlaceStep.TRIPS_AGREED, PlaceStep.TRIPS_SETTING, PlaceStep.TRIPS_ON, PlaceStep.TRIPS_OFF, PlaceStep.TRIPS_FIXED, PlaceStep.TRIPS_ENDED, PlaceStep.TRIPS_HELD -> tripsWords(step)
}

private val NOT_NOW = PlaceTap.LEAVE to SharedRes.string.action_not_now

/** The same for the way to public trips ([TripsController]). The times are the second and third value of a sentence. */
internal fun tripsWords(step: PlaceStep): PlaceWords = when (step) {
    PlaceStep.OFFER -> PlaceWords(Res.string.trips_offer, taps = listOf(PlaceTap.OPEN_PAGE to Res.string.place_open))
    PlaceStep.PAGE -> PlaceWords(Res.string.place_page, taps = listOf(PlaceTap.GO_ON to Res.string.place_said_yes, PlaceTap.OPEN_PAGE to Res.string.place_open_again, NOT_NOW))
    PlaceStep.ASKING -> PlaceWords(Res.string.trips_asking, runs = true)
    PlaceStep.NO_ANSWER -> PlaceWords(Res.string.trips_no_answer, warns = true, taps = listOf(PlaceTap.GO_ON to SharedRes.string.action_try_again, PlaceTap.OPEN_PAGE to Res.string.place_open_again, NOT_NOW))
    PlaceStep.LATER -> PlaceWords(Res.string.trips_later, warns = true, taps = listOf(PlaceTap.GO_ON to Res.string.place_said_yes, NOT_NOW))
    // The button is there for a person whose yes may have a time already.
    PlaceStep.FULL -> PlaceWords(Res.string.place_full, taps = listOf(PlaceTap.GO_ON to Res.string.place_said_yes, NOT_NOW))
    PlaceStep.PAGE_CLOSED -> PlaceWords(Res.string.trips_page_closed, warns = true, taps = listOf(PlaceTap.GO_ON to Res.string.place_said_yes, NOT_NOW))
    PlaceStep.REFUSED -> PlaceWords(Res.string.trips_refused, warns = true, taps = listOf(PlaceTap.OPEN_PAGE to Res.string.place_open_again, PlaceTap.GO_ON to Res.string.place_said_yes, NOT_NOW))
    PlaceStep.NOT_TAKEN -> PlaceWords(Res.string.place_not_taken, warns = true, taps = listOf(PlaceTap.OPEN_PAGE to Res.string.place_open_again, NOT_NOW))
    PlaceStep.NO_BROWSER -> PlaceWords(Res.string.place_no_browser, warns = true, taps = listOf(PlaceTap.OPEN_PAGE to SharedRes.string.action_try_again, NOT_NOW))
    PlaceStep.FAULT -> PlaceWords(Res.string.trips_fault, warns = true)
    PlaceStep.NOT_FOR_THIS -> PlaceWords(Res.string.trips_not_for_this, warns = true)
    PlaceStep.NEEDS_UPDATE -> PlaceWords(Res.string.trips_needs_update)
    PlaceStep.OTHER_PHONE -> PlaceWords(Res.string.trips_other_phone)
    PlaceStep.CLOCK_WRONG -> PlaceWords(Res.string.trips_clock_wrong, warns = true, taps = listOf(PlaceTap.GO_ON to SharedRes.string.action_try_again))
    PlaceStep.TRIPS_AGREED -> PlaceWords(Res.string.trips_agreed, taps = listOf(PlaceTap.MOVE to Res.string.trips_move))
    PlaceStep.TRIPS_SETTING -> PlaceWords(Res.string.trips_setting, runs = true)
    PlaceStep.TRIPS_ON -> PlaceWords(Res.string.trips_on)
    PlaceStep.TRIPS_OFF -> PlaceWords(Res.string.trips_off, taps = listOf(PlaceTap.MOVE to Res.string.trips_turn_on))
    PlaceStep.TRIPS_FIXED -> PlaceWords(Res.string.trips_fixed, taps = listOf(PlaceTap.MOVE to Res.string.trips_move))
    PlaceStep.TRIPS_ENDED -> PlaceWords(Res.string.trips_ended, warns = true, taps = listOf(PlaceTap.OPEN_PAGE to Res.string.place_open_again))
    PlaceStep.TRIPS_HELD -> PlaceWords(Res.string.trips_held)
    else -> placeWords(step)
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
    Column(modifier.fillMaxWidth().padding(top = 12.dp).testTag("place-block"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(Res.string.place_offer_title), style = MaterialTheme.typography.titleSmall)
        StorePicker(state, onAction)
        // Said before the button for the page, whose key ends that yes.
        if (state.place.endsTrips) InfoNote(stringResource(Res.string.place_ends_trips))
        val words = placeWords(step).offering(step != PlaceStep.NO_ANSWER || !isDue(state.place.laterAt, nowS)).let { if (state.place.leadsBack && step !in ON_ITS_WAY) it.and(PlaceTap.TRIPS to Res.string.place_back_to_trips) else it }
        StepOnTheWay(state, words, state.place.end.takeIf { step in SHOWS_END }, times = listOf(timeOf(state.place.laterAt)), often = state.place.often) { tap, language, open ->
            onAction(
                when (tap) {
                    PlaceTap.OPEN_PAGE -> DeviceConfigAction.PlaceOpenPage(language, open)
                    PlaceTap.RECONNECT -> DeviceConfigAction.ReconnectOverBluetooth
                    PlaceTap.TRIPS -> DeviceConfigAction.PlaceBackToTrips
                    else -> DeviceConfigAction.PlaceGoOn
                },
            )
        }
    }
}

/**
 * The way to public trips at the store for tests ([TripsController]), under the same rules. It is hidden while the person is
 * on the way to a place for a fixed sensor. The button that sets the sensor to Moving waits for [TripsState.readyAt].
 */
@Composable
internal fun TripsBlock(state: DeviceConfigUiState, onAction: (DeviceConfigAction) -> Unit, modifier: Modifier = Modifier) {
    val trips = state.trips
    val nowS = rememberNowMillis(periodMs = TICK_MS) / 1000
    val step = trips.stepAt(nowS) ?: return
    if (state.upload.form != null || state.place.step?.underWay == true) return
    // The other block has said it already.
    if (step == state.place.step && step in SAID_ONCE && !trips.asks) return
    val uriHandler = LocalUriHandler.current
    val times = listOf(trips.from, trips.readyAt, trips.laterAt).map(::timeOf)
    val ready = trips.readyAt?.let { nowS >= it } == true
    Column(modifier.fillMaxWidth().padding(top = 12.dp).testTag("trips-block"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(Res.string.trips_block_title), style = MaterialTheme.typography.titleSmall)
        val words = tripsWords(step).let { words ->
            // The time can be over already, and then nobody has to wait.
            val other = when {
                ready && step == PlaceStep.TRIPS_AGREED -> Res.string.trips_ready
                ready && step == PlaceStep.TRIPS_OFF -> Res.string.trips_off_ready
                !trips.on && step == PlaceStep.TRIPS_FIXED -> Res.string.trips_fixed_off
                trips.over && step == PlaceStep.LATER -> Res.string.trips_ended_later
                else -> return@let words
            }
            PlaceWords(other, taps = words.taps)
        }
        // The board needs a key, so the sensor can also get the place for a fixed one.
        val fixed = (PlaceTap.FIXED to Res.string.trips_stay_fixed).takeIf { state.place.open && trips.counted && step in TripsController.FIXES }
        // With a time there is no need for the page, and Not now changes nothing for one who was on this way before. With both buttons it would be the same as the other one.
        val taps = words.taps.filter { (tap, _) ->
            when (tap) {
                PlaceTap.OPEN_PAGE -> step != PlaceStep.NO_ANSWER || (trips.from == null && !isDue(trips.laterAt, nowS))
                PlaceTap.LEAVE -> if (trips.leaves) fixed == null else step !in RESTS
                PlaceTap.GO_ON -> step !in NO_PAGE || trips.asks
                else -> true
            }
        }
        StepOnTheWay(state, PlaceWords(words.text, words.warns, words.runs, taps + listOfNotNull(fixed)), trips.end.takeIf { step in SHOWS_END || step == PlaceStep.TRIPS_ENDED }, times, canMove = ready && state.canEdit, often = trips.often) { tap, language, open ->
            onAction(
                when (tap) {
                    PlaceTap.OPEN_PAGE -> DeviceConfigAction.TripsOpenPage(language, open)
                    PlaceTap.MOVE -> DeviceConfigAction.TripsMove
                    PlaceTap.LEAVE -> DeviceConfigAction.TripsLeave
                    PlaceTap.FIXED -> DeviceConfigAction.TripsStayFixed
                    PlaceTap.RECONNECT -> DeviceConfigAction.ReconnectOverBluetooth
                    else -> DeviceConfigAction.TripsGoOn
                },
            )
        }
        // After a second yes the sensor can be on Moving before its time.
        if (step in setOf(PlaceStep.TRIPS_ON, PlaceStep.TRIPS_FIXED) && trips.from != null && nowS < trips.from) InfoNote(stringResource(Res.string.trips_count_from, times.first()))
        if (trips.stays && step in setOf(PlaceStep.OFFER, PlaceStep.PAGE)) {
            InfoNote(stringResource(Res.string.trips_stays))
            TextButton(onClick = { runCatching { uriHandler.openUri(FACTORY_RESET_GUIDE) } }) { Text(stringResource(Res.string.upload_store_new_id)) }
        }
    }
}

/** The sentences that say when the page comes back. */
private val LATER = setOf(Res.string.place_later, Res.string.trips_later, Res.string.trips_ended_later)

/** A request for the key runs or waits for its next try, so nobody leaves the way. */
private val ON_ITS_WAY = setOf(PlaceStep.ASKING, PlaceStep.WAITING, PlaceStep.SLOW, PlaceStep.SENDING)

/** The desk offers no page for trips now. */
private val NO_PAGE = setOf(PlaceStep.FULL, PlaceStep.PAGE_CLOSED)

/** The steps in which nobody has to be on the way to trips. */
private val RESTS = NO_PAGE + PlaceStep.LATER

/** The same sentence on both ways. */
private val SAID_ONCE = setOf(PlaceStep.FULL, PlaceStep.ENDED, PlaceStep.NEEDS_NEW_KEY)

/** A time of the card in the zone of the phone. */
private fun timeOf(at: Long?): String = at?.let { formatEpoch(it, TimeZone.currentSystemDefault(), "EEE d MMM HH:mm") }.orEmpty()

/** The sentence of a step, the last characters of the sensor ID as [end], and the ways on. Nothing else of the link is shown. */
@Composable
private fun StepOnTheWay(
    state: DeviceConfigUiState,
    words: PlaceWords,
    end: String?,
    times: List<String> = emptyList(),
    canMove: Boolean = true,
    often: Boolean = false,
    onTap: (PlaceTap, PlaceLanguage, open: (link: String) -> Boolean) -> Unit,
) {
    val uriHandler = LocalUriHandler.current
    val language = if (appLocale().language == "ar") PlaceLanguage.ARABIC else PlaceLanguage.ENGLISH
    val text = stringResource(words.text, PLACE_EMAIL, *times.toTypedArray())
    // A step follows the one before with no tap, so a screen reader says each one.
    val spoken = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    if (words.warns) WarningNote(text, spoken) else InfoNote(text, spoken)
    if (words.text == Res.string.trips_needs_update) FirmwareGuideLink()
    if (end != null) InfoNote(stringResource(Res.string.place_end, end))
    if (often && (words.text in LATER || words.taps.any { (tap, _) -> tap == PlaceTap.OPEN_PAGE })) InfoNote(stringResource(Res.string.place_often, PLACE_EMAIL))
    if (words.runs) LinearProgressIndicator(Modifier.fillMaxWidth())
    val taps = words.taps.filter { (tap, _) -> tap != PlaceTap.RECONNECT || (state.ready && !state.overBle) }
    if (taps.isEmpty()) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        taps.forEachIndexed { i, (tap, label) ->
            val click = { onTap(tap, language) { link -> runCatching { uriHandler.openUri(link) }.isSuccess } }
            if (i == 0) PillButton(stringResource(label), click, arrow = false, enabled = tap != PlaceTap.MOVE || canMove) else OutlinePillButton(stringResource(label), click)
        }
    }
}
