package space.opensensor.device

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import space.opensensor.data.DeviceMessage
import space.opensensor.data.ble.ConfigSnapshot
import space.opensensor.data.protocol.ConfigPatch
import space.opensensor.data.protocol.DeviceConfig
import space.opensensor.data.protocol.PairMode
import space.opensensor.data.protocol.ThingMobility
import space.opensensor.data.protocol.UploadAction
import space.opensensor.data.protocol.UploadRequests
import space.opensensor.data.protocol.UploadTarget
import space.opensensor.data.protocol.WifiConfig
import space.opensensor.model.SiteField
import space.opensensor.model.ThingSite
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * What *Give away* takes off a sensor, in the order it is done. Upload goes first, so nothing more becomes public while
 * the rest is cleared. The paired phones go last, as this phone needs its own pairing for all the others.
 */
enum class GiveAwayPart { UPLOAD, NAME, PLACE, WIFI, PHONES }

/** What the sensor said about one [GiveAwayPart] when it was read last. */
enum class GiveAwayFound {
    /** Not read yet, or a request left and no answer came back. */
    UNKNOWN,

    /** The sensor still holds something. */
    THERE,

    /** The sensor was read and holds nothing. */
    EMPTY,

    /** The firmware shows no such setting. That is no proof that it holds none, so the page says that the sensor does not say. */
    NOT_SHOWN,
}

/** The page *Give away*. All of it comes from reads of the sensor, and nothing of it is stored. */
data class GiveAwayState(
    val open: Boolean = false,
    /** The one question is on the screen. */
    val asking: Boolean = false,
    /** The Thing ID of the sensor this page is about, which stays after the link is gone, for the mail. */
    val thing: String? = null,
    val found: Map<GiveAwayPart, GiveAwayFound> = emptyMap(),
    /** The parts that this page asked the sensor to clear and then read back as empty. */
    val cleared: Set<GiveAwayPart> = emptySet(),
    /** The part that is being cleared now. */
    val at: GiveAwayPart? = null,
    /** The person said yes, and not everything is cleared yet. It goes on by itself when the sensor is back. */
    val agreed: Boolean = false,
    /** The app reads or clears now. */
    val working: Boolean = false,
    /** The part that the sensor did not confirm, which ended the last try. */
    val failed: GiveAwayPart? = null,
    /** The sensor was asked to forget its phones. Without a good read after that the page only says that it was asked. */
    val phonesAsked: Boolean = false,
    /** The sensor has a PIN of its own, which stays and which this person knows. */
    val fixedPin: Boolean = false,
) {
    fun of(part: GiveAwayPart): GiveAwayFound = found[part] ?: GiveAwayFound.UNKNOWN

    val left: List<GiveAwayPart> get() = GiveAwayPart.entries.filter { of(it) == GiveAwayFound.THERE }

    /** The parts that the firmware does not show. */
    val notShown: List<GiveAwayPart> get() = GiveAwayPart.entries.filter { of(it) == GiveAwayFound.NOT_SHOWN }

    /** The app cleared all it can, and read back each part that the sensor shows. */
    val done: Boolean get() = cleared.isNotEmpty() && GiveAwayPart.entries.all { of(it) == GiveAwayFound.EMPTY || of(it) == GiveAwayFound.NOT_SHOWN }

    /** The person said yes in this page, whatever came of it. */
    val begun: Boolean get() = agreed || phonesAsked || failed != null || cleared.isNotEmpty()

    /** Once the phones were asked for, this phone may have lost its own pairing, so there is nothing left to do from here. */
    val mayLeavePhone: Boolean get() = done || phonesAsked
}

/**
 * Clears a sensor for its next owner after one question, hosted by [DeviceConfigController].
 *
 * - It works only on a sensor that is paired with this phone, so over Bluetooth, and while nothing else uses the link.
 * - Each part is cleared, then read back. Only a read that shows nothing counts as cleared.
 * - The yes of the person is for one Thing and is held in memory. When the link drops the page goes on where the sensor
 *   says it stopped. The yes ends with the page, once the phones were asked for, and [YES_MAX] after the last progress.
 * - Leaving the page ends the run. A request that waits for a free link, or for its next try, is not sent after that.
 * - It never touches a file on the card. The ID and the PIN of the sensor stay, no request can change them.
 */
internal class GiveAwayController(
    private val scope: CoroutineScope,
    private val source: DeviceConfigSource,
    private val ui: () -> DeviceConfigUiState,
    private val time: TimeSource,
    /** Ends whatever else could write to the sensor by itself, right before the first request. */
    private val begun: () -> Unit,
    /** The page closed after it changed something, so the cards read the sensor again. */
    private val changed: () -> Unit,
    private val notify: (DeviceConfigNotice) -> Unit,
) {
    private val _state = MutableStateFlow(GiveAwayState())
    val state: StateFlow<GiveAwayState> = _state.asStateFlow()

    private var job: Job? = null

    /** The yes for [thing]. [uploadForgotten] once the sensor answered `up.forget` with no error. */
    private class Yes(val thing: String, var at: TimeMark, var uploadForgotten: Boolean = false)

    private var yes: Yes? = null

    /** One stay on the page, from [open] to [close]. What belongs to another one may neither read nor write. */
    private class Visit

    private var visit: Visit? = null

    /**
     * The parts that [GiveAwayState.thing] showed since the page opened. A board answers "no such page" also while it
     * starts, so for one of these that answer is no answer.
     */
    private val shown = mutableSetOf<GiveAwayPart>()

    /** This page sent something, so what the cards read before is old. */
    private var wrote = false

    init {
        scope.launch {
            source.snapshot.map { usable(DeviceConfigUiState(it)) }.distinctUntilChanged().collect { thing ->
                job?.cancel()
                job = null
                if (thing == null) {
                    linkEnded()
                } else if (_state.value.open) {
                    start(thing)
                }
            }
        }
    }

    /** The Thing at the other end of a link this page may use, null without one. */
    private fun usable(s: DeviceConfigUiState): String? = s.snapshot.info?.thing?.takeIf { it.isNotEmpty() && s.ready && s.isV2 && s.overBle }

    private fun linkEnded() = _state.update { s ->
        // The request that was on its way may have reached the sensor or not.
        val open = s.at?.let { s.found + (it to GiveAwayFound.UNKNOWN) } ?: s.found
        s.copy(working = false, at = null, asking = false, failed = null, found = open, agreed = validYes() != null)
    }

    /** Opens the page and reads what the sensor holds. Nothing is changed. */
    fun open() {
        if (_state.value.open) return
        val thing = usable(ui())
        shown.clear()
        visit = Visit()
        _state.value = GiveAwayState(open = true, thing = thing ?: ui().snapshot.info?.thing)
        thing?.let(::start)
    }

    /** Leaves the page. A request on its way gets its answer, and nothing is sent after it. */
    fun close() {
        yes = null
        visit = null
        _state.value = GiveAwayState()
        if (wrote) changed()
        wrote = false
    }

    /** The button. It only asks. */
    fun ask() {
        val s = _state.value
        if (!s.open || s.working || s.agreed) return
        if (usable(ui()) == null || !ui().canDisrupt) return notify(DeviceConfigNotice.Device(DeviceMessage.Busy))
        _state.value = s.copy(asking = true)
    }

    fun dismiss() = _state.update { it.copy(asking = false) }

    /** The yes to the one question, for the sensor that the page is about. */
    fun confirm() {
        val s = _state.value
        if (!s.asking) return
        _state.value = s.copy(asking = false)
        val thing = usable(ui())
        if (thing == null || thing != s.thing || !ui().canDisrupt || s.working) return notify(DeviceConfigNotice.Device(DeviceMessage.Busy))
        yes = Yes(thing, time.markNow())
        begun()
        start(thing)
    }

    /** Goes on after a part that the sensor did not confirm. Without a yes that still holds it reads again only. */
    fun again() {
        val s = _state.value
        if (!s.open || s.working) return
        usable(ui())?.let(::start)
    }

    private fun validYes(): Yes? = yes?.takeIf(::fresh)

    private fun fresh(yes: Yes) = yes.at.elapsedNow() < YES_MAX

    private fun start(thing: String) {
        val before = job
        job = scope.launch {
            before?.join()
            val visit = visit ?: return@launch
            if (_state.value.thing != thing) shown.clear()
            _state.update { s ->
                val same = s.thing == null || s.thing == thing
                if (same) s.copy(thing = thing, working = true, failed = null) else GiveAwayState(open = true, thing = thing, working = true)
            }
            if (yes?.thing != thing || validYes() == null) yes = null
            _state.update { it.copy(agreed = yes != null) }
            val agreed = yes
            if (agreed == null) readAll(visit) else clear(visit, agreed)
            if (this@GiveAwayController.visit === visit) _state.update { it.copy(working = false, at = null, agreed = validYes() != null) }
        }
    }

    /** What the sensor holds now, part by part. One that could not be read stays [GiveAwayFound.UNKNOWN]. */
    private suspend fun readAll(visit: Visit) {
        for (part in GiveAwayPart.entries) look(part, visit)
    }

    private suspend fun look(part: GiveAwayPart, visit: Visit): GiveAwayFound {
        if (this.visit !== visit) return GiveAwayFound.UNKNOWN
        val found = attempt({ this.visit === visit }) { read(part).also { check(it != GiveAwayFound.NOT_SHOWN || part !in shown) { "shown before" } } } ?: GiveAwayFound.UNKNOWN
        if (this.visit !== visit) return GiveAwayFound.UNKNOWN
        if (found == GiveAwayFound.THERE || found == GiveAwayFound.EMPTY) shown += part
        set(part, found)
        return found
    }

    private fun set(part: GiveAwayPart, found: GiveAwayFound) = _state.update { s ->
        val cleared = when {
            found != GiveAwayFound.EMPTY -> s.cleared - part
            // The phones were asked for with no answer, and now the sensor says that it knows none.
            part == GiveAwayPart.PHONES && s.phonesAsked -> s.cleared + part
            else -> s.cleared
        }
        if (!s.open) s else s.copy(found = s.found + (part to found), cleared = cleared)
    }

    private suspend fun clear(visit: Visit, yes: Yes) {
        for (part in BEFORE_PHONES) {
            if (!goesOn(yes)) return
            val cleared = clearPart(part, visit, yes)
            // Time that only went by in waiting is no progress, so it is looked at before the yes gets new time.
            if (!goesOn(yes)) return
            if (!cleared) return fail(part)
            yes.at = time.markNow()
        }
        // Another phone can have written since. The phones are only forgotten once the rest is empty in one go.
        for (part in BEFORE_PHONES) {
            if (!goesOn(yes)) return
            val gone = gone(look(part, visit))
            if (!goesOn(yes)) return
            if (!gone) return fail(part)
        }
        if (clearPhones(visit, yes)) return
        // The yes is still there when the phones were not asked for. One that ran out then is no refusal of the sensor.
        if (this.visit === visit && (this.yes !== yes || fresh(yes))) fail(GiveAwayPart.PHONES)
    }

    /** The page is open and the yes still holds. */
    private fun goesOn(yes: Yes): Boolean = this.yes === yes && validYes() != null && _state.value.open

    private fun gone(found: GiveAwayFound) = found == GiveAwayFound.EMPTY || found == GiveAwayFound.NOT_SHOWN

    private fun fail(part: GiveAwayPart) = _state.update { if (it.open) it.copy(failed = part) else it }

    /** True once [part] was read back empty, or the firmware has no such setting. */
    private suspend fun clearPart(part: GiveAwayPart, visit: Visit, yes: Yes): Boolean {
        val before = look(part, visit)
        if (!goesOn(yes)) return false
        if (before == GiveAwayFound.NOT_SHOWN) return true
        // An empty page 8 does not say that the keys are gone too. Only an answer with no error does, so it is always asked for once.
        val ask = before != GiveAwayFound.EMPTY || (part == GiveAwayPart.UPLOAD && !yes.uploadForgotten)
        if (!ask) return true
        _state.update { it.copy(at = part) }
        wrote = true
        val may = { goesOn(yes) }
        val taken = attempt(may) { write(part, may) } != null
        if (part == GiveAwayPart.UPLOAD) yes.uploadForgotten = taken
        val after = look(part, visit)
        if (this.visit !== visit) return false
        _state.update { s -> s.copy(at = null, cleared = if (taken && after == GiveAwayFound.EMPTY) s.cleared + part else s.cleared) }
        return taken && after == GiveAwayFound.EMPTY
    }

    /**
     * Forgets the phones, this one too, with a new key for Wi-Fi access in the same request. The yes ends here, as a
     * phone that pairs after this may be the one of the next owner. The sensor can answer before it is through, or
     * when it queued nothing, so the count is read a few times and the request goes out once more.
     */
    private suspend fun clearPhones(visit: Visit, yes: Yes): Boolean {
        val part = GiveAwayPart.PHONES
        val stays = { this.visit === visit }
        // The yes itself ends with the first request, so the second one looks at the page and at the time.
        val may = { stays() && fresh(yes) }
        val before = attempt(may) { source.readConfig() } ?: return false
        if (found(part, before.config) == GiveAwayFound.NOT_SHOWN) {
            if (part in shown) return false
            set(part, GiveAwayFound.NOT_SHOWN)
            this.yes = null
            return true
        }
        val patch = ConfigPatch.build {
            clearBonds()
            if (before.config.lan != null) rotateToken()
        }
        _state.update { it.copy(at = part) }
        repeat(PHONE_ASKS) {
            if (!may()) return false
            var answer: ConfigSnapshot? = attempt(may) {
                this.yes = null
                wrote = true
                _state.update { it.copy(phonesAsked = true, agreed = false) }
                source.applySensorConfig(patch)
            }
            repeat(PHONE_READS) {
                if (!stays()) return false
                if (answer?.config?.ble?.bonds == 0) {
                    set(part, GiveAwayFound.EMPTY)
                    _state.update { s -> s.copy(at = null, cleared = s.cleared + part) }
                    return true
                }
                delay(PHONE_PAUSE_MS)
                answer = attempt(stays) { source.readConfig() }
            }
        }
        look(part, visit)
        return false
    }

    private suspend fun read(part: GiveAwayPart): GiveAwayFound = when (part) {
        GiveAwayPart.UPLOAD -> found(source.readUploadTarget())
        GiveAwayPart.NAME -> found(source.readSite())
        GiveAwayPart.PLACE -> foundPlace(source.readLocation())
        GiveAwayPart.WIFI, GiveAwayPart.PHONES -> source.readConfig().config.let { page ->
            _state.update { it.copy(fixedPin = page.ble?.pairMode == PairMode.FIXED) }
            found(part, page)
        }
    }

    /** Sends the request for [part]. What comes before it can take a while, so [may] is asked once more right before. */
    private suspend fun write(part: GiveAwayPart, may: () -> Boolean) {
        when (part) {
            GiveAwayPart.UPLOAD -> source.onUploadLink(bluetoothOnly = true) {
                check(may()) { "ended" }
                it.write(UploadRequests.action(UploadAction.FORGET))
            }
            GiveAwayPart.NAME -> source.writeSite(ConfigPatch.build { SiteField.entries.forEach { site(it, "") } })
            GiveAwayPart.PLACE -> source.readLocation()?.let {
                check(may()) { "ended" }
                source.writeLocation(emptyPlace(it))
            }
            GiveAwayPart.WIFI -> source.applySensorConfig(ConfigPatch.build { forgetWifi() })
            GiveAwayPart.PHONES -> error("the phones have their own way")
        }
    }

    /**
     * Runs [request] up to [TRIES] times, each once nothing else uses the link and only while [may] holds. Null when none
     * worked. Every request here can go out twice with the same end. Leaving the page changes [_state], which ends the wait.
     */
    private suspend fun <T : Any> attempt(may: () -> Boolean, request: suspend () -> T?): T? {
        repeat(TRIES) { tried ->
            combine(source.snapshot, _state) { s, _ -> DeviceConfigUiState(s).canDisrupt || !may() }.first { it }
            if (!may()) return null
            try {
                return request()
            } catch (_: Exception) {
                // A request that timed out by itself ends here too. Only a cancel of this job goes on.
                currentCoroutineContext().ensureActive()
                if (tried < TRIES - 1) delay(RETRY_MS)
            }
        }
        return null
    }

    companion object {
        private val BEFORE_PHONES = GiveAwayPart.entries - GiveAwayPart.PHONES

        /** How long a yes holds with no progress. */
        val YES_MAX = 10.minutes

        private const val TRIES = 4
        private const val RETRY_MS = 400L
        private const val PHONE_ASKS = 2
        private const val PHONE_READS = 3
        private const val PHONE_PAUSE_MS = 2_000L

        /** Pages 8 to 12. Null is a board that shows no upload, and no proof that it does not upload. */
        fun found(target: UploadTarget?): GiveAwayFound = when {
            target == null -> GiveAwayFound.NOT_SHOWN
            target.hasTarget || target.on == true || target.draft == true || target.caSet == true -> GiveAwayFound.THERE
            target.on == false -> GiveAwayFound.EMPTY
            else -> GiveAwayFound.UNKNOWN
        }

        /** Pages 5 and 6. */
        fun found(site: ThingSite?): GiveAwayFound = when {
            site == null -> GiveAwayFound.NOT_SHOWN
            SiteField.entries.all { site[it].isNullOrEmpty() } -> GiveAwayFound.EMPTY
            else -> GiveAwayFound.THERE
        }

        /** Page 1. A sensor that moves, and setup steps marked as done, belong to the old owner too. */
        fun foundPlace(page: DeviceConfig?): GiveAwayFound {
            val location = page?.location ?: return GiveAwayFound.NOT_SHOWN
            val thing = page.thing
            val empty = location.cell.isNullOrEmpty() && location.country.isNullOrEmpty() &&
                (thing?.mobility == null || thing.thingMobility == ThingMobility.FIXED) && (thing?.setupAck ?: 0) == 0
            return if (empty) GiveAwayFound.EMPTY else GiveAwayFound.THERE
        }

        /** The request that empties [page]. It names only what this firmware showed, as one unknown key refuses all. */
        fun emptyPlace(page: DeviceConfig): ConfigPatch = ConfigPatch.build {
            location("", "")
            if (page.thing?.mobility != null) thingMobility(ThingMobility.FIXED)
            page.thing?.setupV?.takeIf { it > 0 }?.let { setupAck(it, 0) }
        }

        /** Page 0, for the two parts that it shows. */
        fun found(part: GiveAwayPart, page: DeviceConfig): GiveAwayFound = when (part) {
            GiveAwayPart.WIFI -> page.wifi?.let { if (it.isEmpty) GiveAwayFound.EMPTY else GiveAwayFound.THERE }
            GiveAwayPart.PHONES -> page.ble?.bonds?.let { if (it == 0) GiveAwayFound.EMPTY else GiveAwayFound.THERE }
            else -> null
        } ?: GiveAwayFound.NOT_SHOWN

        private val WifiConfig.isEmpty: Boolean get() = on == 0 && ssid.isNullOrEmpty() && pskSet == 0
    }
}
