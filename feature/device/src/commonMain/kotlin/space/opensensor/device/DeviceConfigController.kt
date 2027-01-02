package space.opensensor.device

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import space.opensensor.data.DeviceMessage
import space.opensensor.data.DeviceMessage.Command
import space.opensensor.data.DeviceMessage.ConfigChange
import space.opensensor.data.WifiScanState
import space.opensensor.data.history.ServedTemplates
import space.opensensor.data.protocol.CaChange
import space.opensensor.data.protocol.ConfigField
import space.opensensor.data.protocol.ConfigFields
import space.opensensor.data.protocol.ConfigPatch
import space.opensensor.data.protocol.ConfigValidationException
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.FieldType
import space.opensensor.data.protocol.PairMode
import space.opensensor.data.protocol.SetupAck
import space.opensensor.data.protocol.ThingMobility
import space.opensensor.data.protocol.UploadDraft
import space.opensensor.data.protocol.UploadField
import space.opensensor.data.protocol.UploadTarget
import space.opensensor.data.sync.GpsFollower
import space.opensensor.data.sync.GpsSight
import space.opensensor.data.sync.GpsSights
import space.opensensor.data.sync.PlanField
import space.opensensor.data.sync.SetupPlan
import space.opensensor.family.air.SensorLabel
import space.opensensor.family.air.sensorIdentity
import space.opensensor.map.CountryLookup
import space.opensensor.model.BoardTemplate
import space.opensensor.model.H3Cell
import space.opensensor.model.SetupManifest
import space.opensensor.model.SiteField
import space.opensensor.model.StepId
import space.opensensor.settings.DetailLevel
import space.opensensor.settings.RefusedConfirmed
import kotlin.time.Clock
import kotlin.time.TimeSource

/** A question the Device section asks before it changes the device. Only one is open at a time. */
sealed interface DeviceConfigDialog {
    /** `REBOOT`. The link drops and comes back. Not a config key, so it has no [Field]. */
    data object Reboot : DeviceConfigDialog

    /** The confirmation for one key and value that [ConfigFields] marks as confirmed. */
    sealed interface Field : DeviceConfigDialog {
        val key: String
        val value: String
        val field: ConfigField get() = checkNotNull(ConfigFields.of(key)) { "$key is not an app key" }
    }

    /** `lan.rotate_token`. Every phone holding the old token loses Wi-Fi access. */
    data object RotateToken : Field {
        override val key = ConfigFields.LAN_ROTATE_TOKEN
        override val value = "1"
    }

    /** `ble.clear_bonds`. Every paired phone pairs again. */
    data object ForgetBonds : Field {
        override val key = ConfigFields.BLE_CLEAR_BONDS
        override val value = "1"
    }

    /** `ble.pair=none`. Any phone in range can connect without a passkey. */
    data object PairingNone : Field {
        override val key = ConfigFields.BLE_PAIR
        override val value = PairMode.NONE.wire
    }

    /** `up.forget=1`. The board deletes the target and its keys. */
    data object ForgetUpload : Field {
        override val key = ConfigFields.UP_FORGET
        override val value = "1"
    }

    /**
     * A board key of type action, declared by the template. It always confirms and needs a quiet
     * link, whatever the template says ([ConfigFields.merge]).
     */
    data class BoardAction(val action: PlanField) : DeviceConfigDialog {
        val field: ConfigField get() = action.field
    }

    /**
     * `thing.mobility=moving` while cloud upload is on, or may be. The consent for the upload may have been
     * given for a fixed area, so the owner hears first that the files will hold a dated track. A yes counts for
     * [target] only, which was read at the tap and is another place than one of Walkthru.Earth.
     */
    data class MovingWhileUploading(val target: UploadTarget) : DeviceConfigDialog

    /**
     * `thing.mobility=moving` on a sensor with no GNSS receiver whose target is the gateway of Walkthru.Earth, on or
     * off. Its files would carry no location, which is not for that place, so a yes turns upload off first.
     */
    data object MovingWithoutGps : DeviceConfigDialog

    /**
     * The notice that everyone can see where a moving sensor goes ([TripRule]). [start] null is the
     * tap on Moving, with upload on or off. Else it follows the yes to that start, which waits for this one too. A yes
     * needs its tick and counts for [target] only, null for a board that says it has no upload pages. *Keep private* is
     * the main button.
     */
    data class PublishTrips(val target: UploadTarget?, val start: UploadStart? = null) : DeviceConfigDialog {
        /** Upload is on already and stays on without a yes here, so *Keep private* would promise too much. */
        val uploadStaysOn: Boolean get() = start == UploadStart.RETRY && target?.on != false
    }

    /**
     * The question before [start] sends `up.on=1`, `up.test` or `up.retry`, with the words for [target], the one the
     * board said it holds. A yes counts for that target only ([DeviceUploadController.begin]). With [trips] it leads
     * to [PublishTrips] and sends nothing yet.
     */
    data class UploadConsent(val start: UploadStart, val target: UploadTarget, val trips: Boolean = false) : DeviceConfigDialog

    /**
     * Asked before [UploadConsent] while page 11 says the board has no Collection to publish. Confirm leads
     * to the missing detail, [DeviceConfigController.uploadAnyway] goes on to the consent for [target] and [trips].
     */
    data class UploadGap(val gap: CollectionGap, val target: UploadTarget, val trips: Boolean = false) : DeviceConfigDialog

    companion object {
        val FIELDS: List<Field> = listOf(RotateToken, ForgetBonds, PairingNone, ForgetUpload)

        /** The dialog for sending [value] to [key], or null when the table asks for none. */
        fun forField(key: String, value: String): Field? =
            FIELDS.firstOrNull { it.key == key && it.value == value }?.takeIf { it.field.needsConfirm(value) }
    }
}

/**
 * The shared Device section logic, platform free. It combines the [source] snapshot with the detail
 * level, owns the four confirmation dialogs, builds and validates every `SET_CONFIG` with
 * [ConfigPatch], and polls the config while the sensor joins a Wi-Fi network. Nothing that reboots,
 * rotates the token, forgets bonds or turns the passkey off reaches the [source] before the user
 * confirmed it. Android hosts it in a ViewModel, iOS in AppRoot.
 *
 * With [readOnReady] the controller reads the config each time the link turns ready with no config
 * yet. iOS needs it, because nothing else reads the config there. Android's repository reads it on
 * connect, so Android leaves it off.
 *
 * [countryOf] names the country of a drafted cell offline, from the bundled boundaries. Its answer
 * fills only an empty country, never the owner's. [time] is a clock that no one sets, for a time limit. [place] is
 * null while the app offers no hosted place by itself ([OFFERS_HOSTED_PLACE]). [receipts] also keeps to which store a sensor belongs, so a
 * typed key needs it too.
 */
class DeviceConfigController(
    private val scope: CoroutineScope,
    private val source: DeviceConfigSource,
    detailLevel: Flow<DetailLevel>,
    readOnReady: Boolean = false,
    templates: StateFlow<List<BoardTemplate>> = ServedTemplates.shared.all,
    private val manifestOf: (DeviceInfo?, List<BoardTemplate>) -> SetupManifest = SetupPlan::manifestOf,
    private val nowEpochS: () -> Long = { Clock.System.now().epochSeconds },
    private val countryOf: suspend (cell: String) -> String? = CountryLookup::countryForCell,
    time: TimeSource = TimeSource.Monotonic,
    private val refusals: RefusedConfirmations? = null,
    sights: StateFlow<Map<String, GpsSight>> = GpsSights.shared.all,
    place: HostedPlacePorts? = null,
    receipts: PlaceReceipts? = place?.receipts,
) {
    private val location = MutableStateFlow(DeviceLocationState())
    private val site = MutableStateFlow(DeviceSiteState())
    private val board = MutableStateFlow(DeviceBoardState())

    /** The template of the connected board, from its `INFO` and the templates this phone holds. */
    private val manifest: Flow<SetupManifest> =
        combine(source.snapshot.map { it.info }.distinctUntilChanged(), templates) { info, served -> manifestOf(info, served) }
            .distinctUntilChanged()

    /**
     * A site write failed, maybe with `ERROR` 12 `nvs`. The next site save that succeeds then reads
     * pages 0 and 1 again too. Pages 5 and 6 are read back by every site save.
     */
    private var rereadAfterFailure = false

    private val phoneFix = MutableStateFlow(PhoneFixState())
    private var fixJob: Job? = null

    /** The offline country lookup of the last drafted cell. Save waits for it. */
    private var countryJob: Job? = null

    /**
     * Counts the location and site form resets. A write or read that a new link outran leaves the new
     * form alone, and a location Save that waited across it sends nothing.
     */
    private var linkEpoch = 0

    /** Counts the board form resets, as [linkEpoch] does for location and site. */
    private var boardEpoch = 0

    private val _notices = MutableSharedFlow<DeviceConfigNotice>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    private val upload = DeviceUploadController(
        scope = scope,
        source = source,
        ui = { now },
        ownerProvider = { site.value.stored.provider?.ifEmpty { null } },
        ownerPage = { site.value.takeIf { it.supported == true && !it.stale }?.stored?.url },
        location = { location.value },
        stores = ::storesNow,
        watch = { read, commits -> noteStore(read, commits) },
        freshLocation = ::rereadLocation,
        nowEpochS = nowEpochS,
        time = time,
        notify = { _notices.tryEmit(it) },
    )

    private val stores: StoreKeeper = StoreKeeper(scope, receipts, source.snapshot, upload.state, ::freshGen)

    private suspend fun noteStore(read: DeviceUploadState, commits: Int) {
        stores.watch(read, commits)
    }

    private suspend fun freshGen(thing: String): Long? = try {
        source.readWhenFree { checkNotNull(source.peekUploadGen()) { "link busy" } }.takeIf { source.snapshot.value.info?.thing == thing }
    } catch (_: Exception) {
        // A read that timed out by itself ends here too. Only a cancel of this job goes on.
        currentCoroutineContext().ensureActive()
        null
    }

    private fun storesNow(): StoreChoice = stores.of(source.snapshot.value.info?.thing)

    private class Forms(
        val location: DeviceLocationState,
        val site: DeviceSiteState,
        val board: DeviceBoardState,
        val phoneFix: PhoneFixState,
        val upload: DeviceUploadState,
    )

    private val pointer = MutableStateFlow<DeviceConfigPointer?>(null)

    /** With no desk to ask, sharing is closed. */
    private val placeState = MutableStateFlow(HostedPlaceState(shut = DeskState.CLOSED.takeIf { place == null }))

    private val uploadPage = MutableStateFlow<UploadPage?>(null)

    private val tripsState = MutableStateFlow(TripsState())

    private val wifi = WifiFollower(scope, source) { _notices.tryEmit(DeviceConfigNotice.WifiStillJoining) }

    private val giveAway = GiveAwayController(
        scope = scope,
        source = source,
        ui = { now },
        time = time,
        begun = {
            // A key on its way from the desk, or a wait for the time of trips, could still write to the sensor by itself.
            hosted?.storeChanges()
            trips?.reset()
            upload.close()
            wifi.drop()
        },
        changed = ::refresh,
        notify = { _notices.tryEmit(it) },
    )

    private val forms = combine(location, site, board, phoneFix, upload.state, ::Forms)

    /** A store that cannot be read counts as nothing confirmed, so at worst the warning shows once more. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val refusedConfirmed: Flow<RefusedConfirmed?> = source.snapshot.map { it.address }.distinctUntilChanged().flatMapLatest { address ->
        if (refusals == null || address == null) flowOf(null) else refusals.of(address).map<RefusedConfirmed, RefusedConfirmed?> { it }.catch { emit(RefusedConfirmed()) }.onStart { emit(null) }
    }

    val state: StateFlow<DeviceConfigUiState> = combine(
        combine(source.snapshot, detailLevel, forms, manifest, pointer) { snapshot, level, f, declared, pointed ->
            DeviceConfigUiState(snapshot, level, f.location, f.site, declared, f.board, f.phoneFix, f.upload, pointed)
        },
        refusedConfirmed,
        sights,
        combine(placeState, tripsState, uploadPage, giveAway.state, wifi.shown) { place, trips, page, given, wifiShown ->
            { drawn: DeviceConfigUiState -> drawn.copy(place = place, trips = trips, uploadPage = page, giveAway = given, wifiShown = wifiShown) }
        },
        stores.state,
    ) { drawn, confirmed, seen, pages, _ ->
        pages(drawn).copy(stores = stores.of(drawn.snapshot.info?.thing), refusedConfirmed = confirmed?.at(drawn.upload.stored?.gen), gps = drawn.snapshot.info?.thing?.let(seen::get))
    }.stateIn(scope, SharingStarted.Eagerly, DeviceConfigUiState(source.snapshot.value))

    /** Keeps the GPS line up to date, and the cell the area map offers from the same read. */
    private val gps = GpsFollower(
        scope = scope,
        ready = source.snapshot.map { DeviceConfigUiState(it).let { s -> s.ready && s.isV2 } },
        awaitFree = { source.snapshot.first { DeviceConfigUiState(it).canDisrupt } },
        read = {
            val epoch = linkEpoch
            source.peekLocation()?.also { page -> if (epoch == linkEpoch) location.update { it.withReceiver(page) } }
        },
    )

    private val _dialog = MutableStateFlow<DeviceConfigDialog?>(null)
    val dialog: StateFlow<DeviceConfigDialog?> = _dialog.asStateFlow()

    /** Outcomes to show as a snackbar, from this controller and from the platform. */
    val notices: SharedFlow<DeviceConfigNotice> = _notices.asSharedFlow()

    private var sensorSaving = false

    init {
        // Files offered once more count anew.
        scope.launch {
            state.map { s -> s.upload.status?.refused?.takeIf { it < (s.refusedConfirmed ?: 0) }?.let { RefusedConfirmed(it, s.upload.stored?.gen) } }
                .distinctUntilChanged().collect { lower -> lower?.let { keepRefused(it) } }
        }
        // Once for each retry, as its result stays on the card and a later confirm must hold.
        scope.launch {
            upload.state.map { it.result == DeviceUploadResult.RETRYING }.distinctUntilChanged().collect { asked -> if (asked) keepRefused(RefusedConfirmed()) }
        }
        scope.launch { source.notices.collect { _notices.tryEmit(it) } }
        scope.launch { state.map { it.store }.distinctUntilChanged().collect { upload.followStore() } }
        scope.launch {
            // The Thing ID too, as what is read and sent belongs to one sensor. Null while there is no link to use.
            source.snapshot.map { s -> DeviceConfigUiState(s).takeIf { it.ready && it.isV2 }?.let { s.info?.thing.orEmpty() } }
                .distinctUntilChanged().collectLatest { thing ->
                    val ready = thing != null
                    linkEpoch++
                    wifi.drop()
                    countryJob?.cancel()
                    countryJob = null
                    location.value = DeviceLocationState()
                    site.value = DeviceSiteState()
                    upload.reset()
                    pointer.value = null
                    // Each stands for what the board said on the last link, so it is asked again on the new one.
                    when (_dialog.value) {
                        is DeviceConfigDialog.UploadGap, is DeviceConfigDialog.UploadConsent,
                        is DeviceConfigDialog.PublishTrips, is DeviceConfigDialog.MovingWhileUploading,
                        DeviceConfigDialog.MovingWithoutGps,
                        -> _dialog.value = null
                        else -> Unit
                    }
                    if (ready) {
                        refreshLocation()
                        refreshSite()
                        upload.refresh()
                    }
                }
        }
        // Page 7 is read only when the template declares a board key a form may show.
        scope.launch {
            combine(source.snapshot.map { DeviceConfigUiState(it).let { s -> s.ready && s.isV2 } }.distinctUntilChanged(), manifest) { ready, declared ->
                ready && boardFields(declared).isNotEmpty()
            }.distinctUntilChanged().collectLatest { read ->
                boardEpoch++
                board.value = DeviceBoardState()
                if (read) refreshBoard()
            }
        }
        if (readOnReady) {
            scope.launch {
                source.snapshot.map { DeviceConfigUiState(it).let { s -> s.ready && s.isV2 && it.config == null } }
                    .distinctUntilChanged()
                    .collect { unread -> if (unread) source.refreshConfig() }
            }
        }
    }

    private val now: DeviceConfigUiState get() = DeviceConfigUiState(source.snapshot.value, state.value.level)

    private val look = place?.let { DeskLook(it, time) }

    private val hosted = place?.let { HostedPlaceController(scope, it, checkNotNull(look), state, { now }, upload, stores, nowEpochS, ::askUpload, placeState) }

    private val trips = place?.takeIf { it.trips }?.let {
        TripsController(scope, it, checkNotNull(look), state, { now }, upload, checkNotNull(hosted), TripsBoard(::setClock, ::moveForTrips), nowEpochS, ::askUpload, tripsState)
    }

    private suspend fun setClock(): Boolean = try {
        source.readWhenFree { source.setClock() }
    } catch (_: Exception) {
        // One that timed out by itself ends here too. Only a cancel of this job goes on.
        currentCoroutineContext().ensureActive()
        false
    }

    /**
     * Sets the sensor to Moving after the yes on the page for trips, whose notice is the one of [DeviceConfigDialog.PublishTrips].
     * So it asks nothing more, but only for [draft], read from the board right before. Page 1 has to say Moving after it.
     * With [only] it sends nothing. It gives what the board says then, null when that is not known.
     */
    private suspend fun moveForTrips(draft: UploadDraft, only: Boolean): ThingMobility? {
        val target = upload.readNow()?.target?.takeIf { it.complete == true && it.holds(draft) } ?: return null
        if (upload.state.value.status?.keyEnded == true) return null
        val here = rereadLocation() ?: return null
        if (TripRule.of(target, here.gnssReceiver, ticked = true) != TripRule.MAY_GO) return null
        if (here.mobility == ThingMobility.MOVING || only) return here.mobility
        if (!canSendMobility(ThingMobility.MOVING, ownRead = true)) return null
        sendMobility(ThingMobility.MOVING).join()
        return location.value.mobility
    }

    /** Takes [place] for the form and the button of this sensor. Nothing for one that sent a file to a store already, or while a key is on its way. */
    fun chooseStore(place: HostedPlace) {
        val s = state.value
        if (place == s.store || !s.canChooseStore) return
        hosted?.storeChanges()
        trips?.reset()
        stores.pick(place)
    }

    // A storage form that is still open keeps every key away ([DeviceUploadController.givePlace]), so a tap that goes on with a place closes it.

    /** Opens the page of the desk in the browser of the phone ([HostedPlaceController.openPage]). */
    fun openPlacePage(language: PlaceLanguage, open: (link: String) -> Boolean) {
        upload.close()
        hosted?.openPage(language, open)
    }

    /** Asks the desk for the key, or sends the key that is here to the board. */
    fun goOnWithPlace() {
        upload.close()
        hosted?.goOn()
    }

    /** The app is in front, or is not any more. After the page it goes on by itself. */
    fun placeInFront(front: Boolean) {
        if (front) hosted?.cameBack() else hosted?.wentAway()
        if (front) trips?.cameBack() else trips?.wentAway()
    }

    /** Opens the page with the notice for a sensor that moves ([TripsController.openPage]). */
    fun openTripsPage(language: PlaceLanguage, open: (link: String) -> Boolean) {
        upload.close()
        trips?.openPage(language, open)
    }

    /** Asks from when on trips count, and gives the sensor its place first when it has none. */
    fun goOnWithTrips() {
        upload.close()
        trips?.goOn()
    }

    /** Sets the sensor to Moving, once its trips count. */
    fun startTrips() {
        upload.close()
        trips?.move()
    }

    fun leaveTrips() {
        trips?.leave()
    }

    /** Offers the place for a fixed sensor to a person with a yes to trips ([TripsController.stayFixed]). */
    fun fixedInsteadOfTrips() {
        trips?.stayFixed()
    }

    fun backToTrips() {
        trips?.wantTrips()
    }

    /** Opens the page *Give away* ([GiveAwayController]). It reads the sensor and changes nothing. */
    fun openGiveAway() = giveAway.open()

    fun closeGiveAway() = giveAway.close()

    /** The button on that page, which only asks. */
    fun askGiveAway() = giveAway.ask()

    fun dismissGiveAway() = giveAway.dismiss()

    /** The yes to its one question. */
    fun confirmGiveAway() = giveAway.confirm()

    /** Goes on with what the sensor did not confirm, or reads it again. */
    fun giveAwayAgain() = giveAway.again()

    fun refresh() {
        if (now.ready && now.isV2) {
            source.refreshConfig()
            scope.launch {
                refreshLocation()
                refreshSite()
                upload.refresh()
                if (board.value.supported != null || board.value.result == DeviceBoardResult.READ_FAILED) refreshBoard()
            }
        }
    }

    /** Reads pages 5 and 6 again, from the site's Retry. Nothing is sent to the board. */
    fun retrySite() {
        if (now.ready && now.isV2) scope.launch { refreshSite() }
    }

    /** Reads pages 5 and 6. The draft follows the board, so a refresh drops unsaved typing. */
    private suspend fun refreshSite() {
        if (site.value.working) return
        site.value = site.value.copy(working = true, result = null)
        val epoch = linkEpoch
        val read = try {
            val stored = source.readWhenFree { source.readSite() }
            if (stored == null) DeviceSiteState(supported = false) else DeviceSiteState(supported = true, stored = stored, draft = stored)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Not unsupported. The fields stay as they were, Save stays off, and the form offers Retry.
            site.value.copy(working = false, result = DeviceSiteResult.READ_FAILED)
        }
        if (epoch == linkEpoch) site.value = read
    }

    /** Drafts one site value. Only [saveSite] sends anything. */
    fun editSite(field: SiteField, value: String) {
        val current = site.value
        if (current.supported != true || current.working) return
        site.value = current.copy(draft = current.draft.with(field, value), result = null)
    }

    /**
     * The user's Save. Sends only the changed site values, checked with the firmware rules, in a
     * `SET_CONFIG` of their own, then compares the pages 5 and 6 readback with what was sent.
     */
    fun saveSite() {
        startSiteSave()
    }

    /** Saves the name that people see and no other draft of the site, as nobody sees those on the page where the name is typed. */
    fun savePublicName() {
        startSiteSave(SiteField.PROVIDER)
    }

    /**
     * [saveSite] for the setup wizard's Next, which moves on only when this save ends [DeviceSiteResult.SAVED].
     * Null when nothing was sent, because the link, a sync or the draft does not allow a save now.
     */
    suspend fun saveSiteAndWait(): DeviceSiteResult? = startSiteSave()?.await()

    private fun startSiteSave(only: SiteField? = null): Deferred<DeviceSiteResult>? {
        val current = site.value
        if (!now.canEdit || now.snapshot.syncRunning || !(if (only == null) current.canSave else current.canSave(only))) return null
        val changes = if (only == null) current.changes else current.changes.filterKeys { it == only }
        val patch = try {
            ConfigPatch.build { site(changes) }
        } catch (_: ConfigValidationException) {
            site.value = current.copy(result = DeviceSiteResult.FAILED)
            return CompletableDeferred(DeviceSiteResult.FAILED)
        }
        site.value = current.copy(working = true, result = null)
        val epoch = linkEpoch
        // The site draft is locked while it is sent, so [current] is still the form, unless a new
        // link reset it meanwhile. Then the write leaves the new form alone.
        return scope.async {
            try {
                val confirmed = source.writeSite(patch)
                val matches = confirmed != null && changes.all { (field, value) -> confirmed[field].orEmpty() == value }
                if (epoch == linkEpoch) {
                    site.value = when {
                        confirmed == null -> current.copy(working = false, result = DeviceSiteResult.NOT_CONFIRMED, stale = true)
                        matches -> DeviceSiteState(supported = true, stored = confirmed, draft = (current.changes - changes.keys).entries.fold(confirmed) { draft, (field, value) -> draft.with(field, value) }, result = DeviceSiteResult.SAVED)
                        else -> current.copy(working = false, stored = confirmed, result = DeviceSiteResult.NOT_CONFIRMED, stale = false)
                    }
                }
                if (rereadAfterFailure) {
                    rereadAfterFailure = false
                    source.refreshConfig()
                    scope.launch { refreshLocation() }
                }
                // The owner details decide page 11 `collection`.
                if (epoch == linkEpoch) upload.rereadStatus()
                if (matches) DeviceSiteResult.SAVED else DeviceSiteResult.NOT_CONFIRMED
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                rereadAfterFailure = true
                if (epoch == linkEpoch) site.value = current.copy(working = false, result = DeviceSiteResult.FAILED, stale = true)
                DeviceSiteResult.FAILED
            }
        }
    }

    /**
     * Sends the setup record once the steps [ids] are done or skipped, `thing.setup_v` with the bits
     * of the plan's other done steps plus theirs, and reads page 1 back. True when nothing needs
     * sending (no declared step, or every bit already set) or the board kept the bits, false when the
     * link refused it or the board did not keep them. Only the wizard's Next, Skip and Done call this.
     */
    suspend fun ackSetup(ids: Collection<StepId>): Boolean {
        val plan = state.value.setupPlan ?: return true
        val version = plan.version ?: return true
        if (ids.mapNotNull(plan::step).none { it.ackIndex != null && !it.acked }) return true
        val ack = plan.ackWith(ids) ?: return true
        val loc = location.value
        if (!now.canEdit || loc.working) {
            _notices.tryEmit(DeviceConfigNotice.Device(DeviceMessage.Busy))
            return false
        }
        val patch = ConfigPatch.build { setupAck(version, ack) }
        location.value = loc.copy(working = true)
        val epoch = linkEpoch
        // The readback goes on the current form, so a country found during the write stays.
        // A new link reset the form meanwhile, so the write leaves it alone.
        val kept = try {
            val page = source.writeLocation(patch)
            if (epoch == linkEpoch) location.update { cur -> (page?.let(cur::withPage) ?: cur).copy(working = false) }
            page != null && (SetupAck.done(page.thing, version) and ack) == ack
        } catch (e: CancellationException) {
            if (epoch == linkEpoch) location.update { it.copy(working = false) }
            throw e
        } catch (_: Exception) {
            if (epoch == linkEpoch) location.update { it.copy(working = false) }
            false
        }
        if (!kept) _notices.tryEmit(DeviceConfigNotice.Device(DeviceMessage.CommandFailed(Command.SET_CONFIG)))
        return kept
    }

    /** Reads page 7. The draft follows the board, so a refresh drops unsaved choices. */
    private suspend fun refreshBoard() {
        if (board.value.working) return
        board.value = board.value.copy(working = true, result = null)
        val epoch = boardEpoch
        val read = try {
            val stored = source.readWhenFree { source.readBoardSettings() }
            if (stored == null) DeviceBoardState(supported = false) else DeviceBoardState(supported = true, stored = stored)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            board.value.copy(working = false, result = DeviceBoardResult.READ_FAILED)
        }
        if (epoch == boardEpoch) board.value = read
    }

    /** Drafts one board value. Only [saveBoardAndWait] sends anything. */
    fun editBoard(key: String, value: String) {
        val current = board.value
        if (current.supported != true || current.working) return
        board.value = current.copy(draft = current.draft + (key to value), result = null)
    }

    /**
     * Sends the changed values of [fields] in one `SET_CONFIG`, each checked against its declared
     * type, then compares the page 7 readback with what was sent. True when nothing changed or the
     * board kept every value. An action is never sent here, see [requestBoardAction].
     */
    suspend fun saveBoardAndWait(fields: List<PlanField>): Boolean {
        val current = board.value
        val changes = current.changes(fields)
        if (changes.isEmpty()) return true
        if (!now.canEdit || now.snapshot.syncRunning || current.working) {
            _notices.tryEmit(DeviceConfigNotice.Device(DeviceMessage.Busy))
            return false
        }
        val patch = try {
            ConfigPatch.build { changes.forEach { (field, value) -> field(field, value) } }
        } catch (e: ConfigValidationException) {
            board.value = current.copy(result = DeviceBoardResult.FAILED)
            _notices.tryEmit(DeviceConfigNotice.Problem(e.problem))
            return false
        }
        board.value = current.copy(working = true, result = null)
        val epoch = boardEpoch
        // The board draft is locked while it is sent, so [current] is still the form, unless a new
        // link reset it meanwhile. Then the write leaves the new form alone.
        return try {
            val read = source.writeBoardSettings(patch)
            val matches = read != null && changes.all { (field, value) -> read[field.key] == value }
            if (epoch == boardEpoch) {
                board.value = when {
                    read == null -> current.copy(result = DeviceBoardResult.NOT_CONFIRMED)
                    matches -> DeviceBoardState(supported = true, stored = read, result = DeviceBoardResult.SAVED)
                    else -> current.copy(stored = read, result = DeviceBoardResult.NOT_CONFIRMED)
                }
            }
            matches
        } catch (e: CancellationException) {
            if (epoch == boardEpoch) board.value = current
            throw e
        } catch (_: Exception) {
            if (epoch == boardEpoch) board.value = current.copy(result = DeviceBoardResult.FAILED)
            false
        }
    }

    /** The Save of a Device settings section, [saveBoardAndWait] without waiting. */
    fun saveBoard(fields: List<PlanField>) {
        scope.launch { saveBoardAndWait(fields) }
    }

    /** A declared board action opens its confirmation, when the link is quiet. Nothing is sent before Confirm. */
    fun requestBoardAction(action: PlanField) {
        if (action.field.type != FieldType.Action) return
        if (allows(now, action.field)) _dialog.value = DeviceConfigDialog.BoardAction(action)
    }

    private fun sendBoardAction(field: ConfigField) {
        val patch = try {
            ConfigPatch.build { field(field, "1") }
        } catch (e: ConfigValidationException) {
            _notices.tryEmit(DeviceConfigNotice.Problem(e.problem))
            return
        }
        val epoch = boardEpoch
        scope.launch {
            try {
                val read = source.writeBoardSettings(patch)
                if (read != null && epoch == boardEpoch) board.update { it.copy(stored = read) }
                _notices.tryEmit(DeviceConfigNotice.BoardActionSent)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _notices.tryEmit(DeviceConfigNotice.Device(DeviceMessage.CommandFailed(Command.SET_CONFIG)))
            }
        }
    }

    /** Reads page 1. A read that a new link outran leaves the new link's form alone. */
    private suspend fun refreshLocation() {
        if (location.value.working) return
        location.value = location.value.copy(working = true, result = null)
        val epoch = linkEpoch
        try {
            val page = source.readWhenFree { source.readLocation() }
            if (epoch == linkEpoch) location.value = if (page == null) DeviceLocationState(supported = false) else DeviceLocationState.of(page)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (epoch == linkEpoch) location.value = location.value.copy(working = false, result = DeviceLocationResult.FAILED)
        }
    }

    /**
     * Page 1 read now, on the current form, so a draft stays. Null when it cannot be read or a new link outran it. A
     * board with no location page has no `thing.mobility` either, and never moves.
     */
    private suspend fun rereadLocation(): DeviceLocationState? {
        val epoch = linkEpoch
        val page = try {
            source.readWhenFree { source.readLocation() }
        } catch (_: Exception) {
            // A read that timed out by itself ends here too. Only a cancel of this job goes on.
            currentCoroutineContext().ensureActive()
            return null
        }
        if (epoch != linkEpoch) return null
        page ?: return DeviceLocationState(supported = false)
        location.update { it.withPage(page) }
        return location.value
    }

    /** The owner's country. It stops a running lookup, so the lookup never replaces it. */
    fun selectLocationCountry(value: String) {
        if (!now.canEdit || location.value.working) return
        countryJob?.cancel()
        countryJob = null
        location.value = location.value.copy(draft = location.value.draft.copy(country = value.trim().uppercase(), countryFound = false), result = null)
    }

    /**
     * Drafts a picked cell. Anything but a resolution 8 cell id, such as a coordinate, is dropped.
     * When the country is empty, or was only found for an earlier cell, it is looked up for this cell.
     */
    fun acceptLocationCell(cell: String, resolution: Int) {
        if (!now.canEdit || location.value.working) return
        if (resolution != DeviceLocationDraft.RESOLUTION || !H3Cell.isCellHex(cell, resolution)) return
        val draft = location.value.draft.withFix(cell, resolution)
        val lookup = draft.country.isEmpty() || draft.countryFound
        location.value = location.value.copy(draft = if (lookup) draft.copy(country = "", countryFound = false) else draft, result = null)
        phoneFix.update { it.copy(failed = false) }
        countryJob?.cancel()
        countryJob = if (lookup) lookUpCountry(cell) else null
    }

    /** Fills the empty country with the one found for [cell], if that cell is still the draft. */
    private fun lookUpCountry(cell: String): Job = scope.launch {
        val code = try { countryOf(cell) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        if (code == null || !COUNTRY.matches(code)) return@launch
        location.update { loc ->
            val draft = loc.draft
            if (draft.cell != cell || draft.country.isNotEmpty()) loc else loc.copy(draft = draft.copy(country = code, countryFound = true))
        }
    }

    /** Clears the cell, and the country when it was only found for that cell. */
    fun clearLocation() {
        if (location.value.working) return
        countryJob?.cancel()
        countryJob = null
        val draft = location.value.draft
        val cleared = draft.copy(cell = "", needsFix = false).let { if (it.countryFound) it.copy(country = "", countryFound = false) else it }
        location.value = location.value.copy(draft = cleared, result = null)
    }

    /**
     * Runs one phone fix for the area map. The controller owns the job, so a recomposition or a
     * rotation does not cancel it, Stop or closing the picker does ([stopLocating]), and a fix that
     * takes longer than [FIX_TIMEOUT_MS] fails. The fix arrives as a resolution 8 cell. It moves the
     * map, and when no cell is drafted yet it becomes the draft. Only an explicit Save sends a draft.
     * The fix itself is never sent, stored or logged.
     */
    fun locate(fix: suspend (resolution: Int) -> String?) {
        if (phoneFix.value.locating || !now.canEdit || location.value.working) return
        phoneFix.value = phoneFix.value.copy(locating = true, failed = false)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val cell = try {
                withTimeoutOrNull(FIX_TIMEOUT_MS) { fix(DeviceLocationDraft.RESOLUTION) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            val last = phoneFix.value
            phoneFix.value = if (cell == null) last.copy(locating = false, failed = true) else PhoneFixState(cell = cell, serial = last.serial + 1)
            if (cell != null && location.value.draft.cell.isEmpty()) acceptLocationCell(cell, DeviceLocationDraft.RESOLUTION)
        }
        fixJob = job
        // A fix cancelled from inside still ends the spinner. One stopped by stopLocating is already reset.
        job.invokeOnCompletion {
            if (fixJob === job) {
                fixJob = null
                phoneFix.update { it.copy(locating = false) }
            }
        }
        job.start()
    }

    /** Stops a running fix. Nothing is kept from it, and the next picker opens with no fix. */
    fun stopLocating() {
        val job = fixJob
        fixJob = null
        job?.cancel()
        phoneFix.value = PhoneFixState()
    }

    /** The platform declined the coarse permission, so the picker says the fix failed. */
    fun locationDeclined() {
        phoneFix.value = phoneFix.value.copy(locating = false, failed = true)
    }

    /**
     * Sends the drafted cell and country. A country lookup still running finishes first, so the cell
     * never goes out with the country of an earlier cell. The draft is locked while it waits.
     */
    fun saveLocation() {
        val start = location.value
        if (!now.canEdit || now.snapshot.syncRunning || start.supported != true || start.working || start.draft.needsFix) return
        location.value = start.copy(working = true, result = null)
        val lookup = countryJob
        val epoch = linkEpoch
        scope.launch {
            lookup?.join()
            // A new link reset the form while the lookup ran, so there is nothing left to send.
            if (epoch != linkEpoch) return@launch
            val loc = location.value.copy(working = false)
            val draft = loc.draft
            val patch = try { ConfigPatch.build { location(draft.cell, draft.country) } } catch (_: IllegalArgumentException) {
                location.value = loc.copy(result = DeviceLocationResult.FAILED)
                return@launch
            }
            try {
                val page = source.writeLocation(patch)
                val confirmed = page?.location
                val matches = confirmed != null && confirmed.cell.orEmpty() == draft.cell &&
                    confirmed.resolution == draft.resolution && confirmed.country.orEmpty() == draft.country
                val result = if (matches) DeviceLocationResult.SAVED else DeviceLocationResult.NOT_CONFIRMED
                if (epoch != linkEpoch) return@launch
                // A saved country is the board's now, so a later cell never replaces it.
                val read = page?.let(loc::withPage) ?: loc
                val draft = if (matches) read.draft.copy(countryFound = false) else read.draft
                location.value = read.copy(draft = draft, working = false, result = result)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (epoch == linkEpoch) location.value = loc.copy(working = false, result = DeviceLocationResult.FAILED)
            }
        }
    }

    /**
     * Sends `thing.mobility` alone, an explicit tap, and reads page 1 back (#263). Only offered when the
     * board reports the key. A moving Thing takes its cell from its own GNSS receiver, never the phone.
     * Moving goes through [moveAfterRead].
     */
    fun saveMobility(mobility: ThingMobility) {
        if (!canSendMobility(mobility)) return
        if (mobility != ThingMobility.MOVING) {
            sendMobility(mobility)
            return
        }
        moveAfterRead { false }
    }

    /**
     * The way to Moving for the control of the card, [moveForTrips] is the other one. Each tap and each yes reads the target first, as another phone may have moved it, and
     * then [TripRule] decides. A target that could not be read sends nothing, and the card says so. [agreed] tells
     * whether the owner said yes to the target just read, the one the question was about. Another place asks
     * with [DeviceConfigDialog.MovingWhileUploading] unless the board says that upload is off. With
     * [turnedOff] upload was just turned off for a sensor with no receiver, whose files then stay on its card.
     *
     * The board cannot refuse the change when its target moves after this read, so that short gap stays.
     */
    private fun moveAfterRead(turnedOff: Boolean = false, agreed: (UploadTarget?) -> Boolean) {
        location.update { it.copy(working = true, result = null) }
        val epoch = linkEpoch
        scope.launch {
            val read = upload.readNow()
            // A new link reset the form, and the next tap asks that link.
            if (epoch != linkEpoch) return@launch
            location.update { it.copy(working = false, result = if (read == null) DeviceLocationResult.UPLOAD_UNREAD else null) }
            read ?: return@launch
            val target = read.target
            val yes = agreed(target)
            val question = when (TripRule.of(target, location.value.gnssReceiver, ticked = yes)) {
                TripRule.NO_RECEIVER -> DeviceConfigDialog.MovingWithoutGps.takeUnless { turnedOff && target?.on == false }
                TripRule.NEEDS_NOTICE -> DeviceConfigDialog.PublishTrips(target)
                TripRule.MAY_GO -> target?.takeUnless { yes || read.off }?.let(DeviceConfigDialog::MovingWhileUploading)
            }
            when {
                question != null -> _dialog.compareAndSet(null, question)
                canSendMobility(ThingMobility.MOVING, ownRead = true) -> sendMobility(ThingMobility.MOVING)
                else -> _notices.tryEmit(DeviceConfigNotice.Device(DeviceMessage.Busy))
            }
        }
    }

    /** [ownRead] right after this controller read the board, when the snapshot may still say busy from that read. */
    private fun canSendMobility(mobility: ThingMobility, ownRead: Boolean = false): Boolean {
        val loc = location.value
        val s = now.let { if (ownRead) it.copy(snapshot = it.snapshot.copy(busy = false)) else it }
        if (!s.canEdit || s.snapshot.syncRunning || loc.supported != true || loc.working) return false
        return loc.mobility != null && loc.mobility != mobility
    }

    /** Turns upload off, and sets the sensor to Moving only once the board took that. */
    private fun moveWithUploadOff() {
        if (!canSendMobility(ThingMobility.MOVING)) {
            _notices.tryEmit(DeviceConfigNotice.Device(DeviceMessage.Busy))
            return
        }
        location.update { it.copy(working = true, result = null) }
        val epoch = linkEpoch
        scope.launch {
            val off = upload.turnOffAndWait()
            if (epoch != linkEpoch) return@launch
            location.update { it.copy(working = false, result = if (off) null else DeviceLocationResult.FAILED) }
            if (off) moveAfterRead(turnedOff = true) { false }
        }
    }

    private fun sendMobility(mobility: ThingMobility): Job {
        val loc = location.value
        val patch = ConfigPatch.build { thingMobility(mobility) }
        location.value = loc.copy(working = true, result = null)
        val epoch = linkEpoch
        return scope.launch {
            // The readback goes on the current form, so a country found during the write stays.
            // A new link reset the form meanwhile, so the write leaves it alone.
            try {
                val page = source.writeLocation(patch)
                if (epoch != linkEpoch) return@launch
                val current = location.value
                val read = page?.let(current::withPage)
                val result = if (read?.mobility == mobility) DeviceLocationResult.SAVED else DeviceLocationResult.NOT_CONFIRMED
                location.value = (read ?: current).copy(working = false, result = result)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (epoch == linkEpoch) location.update { it.copy(working = false, result = DeviceLocationResult.FAILED) }
            }
        }
    }

    /** A mode the table confirms (`none`) opens its dialog first. The other modes are sent as they are. */
    fun savePairing(choice: PairingChoice) {
        if (!now.canEdit) return
        if (open(ConfigFields.BLE_PAIR, choice.mode.wire)) return
        apply(ConfigChange.PAIRING) {
            blePair(choice.mode)
            if (choice.mode == PairMode.FIXED && !choice.pin.isNullOrEmpty()) blePin(choice.pin)
        }
    }

    fun requestReboot() {
        if (now.canDisrupt) _dialog.value = DeviceConfigDialog.Reboot
    }

    fun requestRotateToken() {
        open(ConfigFields.LAN_ROTATE_TOKEN, "1")
    }

    fun requestForgetBonds() {
        open(ConfigFields.BLE_CLEAR_BONDS, "1")
    }

    /**
     * Opens the dialog [ConfigFields] asks for before [value] goes to [key], when the link allows it
     * now. Returns whether the send waits for a confirmation, so the caller sends nothing itself.
     */
    private fun open(key: String, value: String): Boolean {
        val dialog = DeviceConfigDialog.forField(key, value) ?: return false
        if (allows(now, dialog.field)) _dialog.value = dialog
        return true
    }

    /** A key that cuts the link or a transfer needs a quiet link, any other an editable one. */
    private fun allows(s: DeviceConfigUiState, field: ConfigField): Boolean = if (field.disrupts) s.canDisrupt else s.canEdit

    /**
     * The user confirmed [shown]. It closes first, so a second tap sends nothing. A screen passes the dialog it
     * drew, as a yes can open the next question before the screen is drawn again, and a second tap on the old one
     * is no yes to [DeviceConfigDialog.PublishTrips]. The
     * link is checked again against the [ConfigFields] table, because a sync may have started while
     * the dialog was open.
     */
    fun confirm(shown: DeviceConfigDialog? = _dialog.value) {
        val open = shown ?: return
        if (!_dialog.compareAndSet(open, null)) return
        val s = now
        when (open) {
            DeviceConfigDialog.Reboot -> if (s.canDisrupt) source.reboot() else _notices.tryEmit(DeviceConfigNotice.Device(DeviceMessage.Busy))
            is DeviceConfigDialog.Field -> if (allows(s, open.field)) send(open) else _notices.tryEmit(DeviceConfigNotice.Device(DeviceMessage.Busy))
            is DeviceConfigDialog.UploadConsent -> if (open.trips) _dialog.value = DeviceConfigDialog.PublishTrips(open.target, open.start) else startUpload(open.start, open.target)
            is DeviceConfigDialog.PublishTrips -> open.start?.let { startUpload(it, open.target, tripsAgreed = true) } ?: confirmMoving(open.target)
            is DeviceConfigDialog.MovingWhileUploading -> confirmMoving(open.target)
            DeviceConfigDialog.MovingWithoutGps -> moveWithUploadOff()
            is DeviceConfigDialog.UploadGap -> fixCollection(open.gap)
            is DeviceConfigDialog.BoardAction -> if (allows(s, open.field)) sendBoardAction(open.field) else _notices.tryEmit(DeviceConfigNotice.Device(DeviceMessage.Busy))
        }
    }

    /** The yes to a question about [asked], null when the board said that it has no upload pages. */
    private fun confirmMoving(asked: UploadTarget?) {
        if (canSendMobility(ThingMobility.MOVING)) {
            moveAfterRead { now -> if (now == null || asked == null) now == asked else now.sameAs(asked) }
        } else {
            _notices.tryEmit(DeviceConfigNotice.Device(DeviceMessage.Busy))
        }
    }

    /** The send behind each confirmed [DeviceConfigDialog.Field]. */
    private fun send(dialog: DeviceConfigDialog.Field) = when (dialog) {
        DeviceConfigDialog.RotateToken -> source.rotateToken()
        DeviceConfigDialog.ForgetBonds -> source.clearBonds()
        DeviceConfigDialog.PairingNone -> apply(ConfigChange.PAIRING) { blePair(PairMode.NONE) }
        DeviceConfigDialog.ForgetUpload -> upload.forget(::leaveTests)
    }

    /** Below Developer there is no list of the stores, and the card says that this way leads to the public network. */
    private fun leaveTests() {
        if (state.value.level.developer) return
        hosted?.storeChanges()
        trips?.reset()
        stores.pick(HostedPlace.PRODUCTION)
    }

    /** Cancel, or a tap outside. Nothing is sent. */
    fun dismiss() {
        _dialog.value = null
    }

    fun setWifiOn(on: Boolean) {
        val stored = now.snapshot.config?.config?.wifi
        if (now.canEdit && stored != null) {
            apply(if (on) ConfigChange.WIFI_ON else ConfigChange.WIFI_OFF, before = { wifi.saving(join = on && !stored.ssid.isNullOrEmpty()) }) { wifiOn(on) }
        }
    }

    fun scanWifi() {
        if (now.canEdit && now.snapshot.wifiScan !is WifiScanState.Scanning) source.scanWifi()
    }

    fun clearWifiScan() = source.clearWifiScan()

    /** SSID and passphrase in one `SET_CONFIG`, Wi-Fi on. An open network sends an empty passphrase. */
    fun joinWifi(join: WifiJoin) {
        if (!now.canEdit) return
        apply(ConfigChange.WIFI_SENT, before = { wifi.saving(join = true) }) {
            wifiSsid(join.ssid)
            wifiPsk(if (join.open) "" else join.psk)
            wifiOn(true)
        }
    }

    /** The Wi-Fi page of setup is on the screen, see [WifiFollower]. */
    internal fun watchWifi(on: Boolean) = wifi.watch(on)

    /** The sheet for a Wi-Fi password is open. */
    internal fun typeWifi(on: Boolean) = wifi.typing(on)

    fun setLanOn(on: Boolean) {
        if (now.canEdit && now.snapshot.config?.config?.lan != null) {
            apply(if (on) ConfigChange.LAN_ON else ConfigChange.LAN_OFF) { lanOn(on) }
        }
    }

    /** The token travels over Bluetooth only. */
    fun fetchToken() {
        if (now.canEdit && now.overBle) source.fetchToken()
    }

    fun reconnect() = source.reconnect()

    fun reconnectOverBluetooth() {
        if (now.ready && !now.snapshot.busy) source.reconnectOverBluetooth()
    }

    /**
     * Save the fitted module from its sticker. Only a PMS5003T sticker with a real batch date is
     * sent. The phone keeps its record only after the board echoes the same vendor, model and
     * serial.
     */
    fun saveSensor(sticker: String, stickerSource: String) {
        val label = SensorLabel.parse(sticker)
        if (label == null || label.model != SUPPORTED_MODEL) {
            _notices.tryEmit(DeviceConfigNotice.StickerInvalid)
            return
        }
        val s = now
        if (!s.canEdit || s.snapshot.syncRunning || !s.capabilities.sensorIdentity || sensorSaving) {
            _notices.tryEmit(DeviceConfigNotice.SensorBusy)
            return
        }
        val patch = try {
            ConfigPatch.build { sensorIdentity(label.serial) }
        } catch (e: ConfigValidationException) {
            _notices.tryEmit(DeviceConfigNotice.Problem(e.problem))
            return
        }
        sensorSaving = true
        scope.launch {
            try {
                val acknowledged = source.applySensorConfig(patch).config.sensor
                val confirmed = acknowledged?.serial == label.serial && acknowledged.model == label.model &&
                    acknowledged.vendor == label.vendor
                if (!confirmed) {
                    _notices.tryEmit(DeviceConfigNotice.SensorNotConfirmed)
                    return@launch
                }
                source.recordSensor(label.serial, label.vendor, label.model, label.batch, stickerSource)
                _notices.tryEmit(DeviceConfigNotice.SensorSaved)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _notices.tryEmit(DeviceConfigNotice.SensorFailed)
            } finally {
                sensorSaving = false
            }
        }
    }

    /** Reads the upload pages again, from the card's Retry. Nothing is sent to the board. */
    fun retryUploadRead() {
        if (now.ready && now.isV2) scope.launch { upload.refresh() }
    }

    /** The Cloud upload card came on the screen or left it. Only while it shows does the app follow page 11. */
    fun showUpload(shown: Boolean) {
        upload.show(shown)
        hosted?.show(shown)
        trips?.show(shown)
    }

    /** Opens one of the two pages behind the Cloud upload card, or goes back to the settings with null. */
    fun openUploadPage(page: UploadPage?) {
        uploadPage.value = page
    }

    /** The GPS line came on the screen or left it. Only while it shows is page 1 read again. */
    fun showGps(shown: Boolean) = gps.show(shown)

    fun openUploadForm() = upload.open()

    fun chooseUploadPreset(preset: UploadPreset) = upload.choosePreset(preset)

    fun editUpload(field: UploadField, value: String) = upload.edit(field, value)

    fun editUploadCa(change: CaChange) = upload.editCa(change)

    fun closeUploadForm() {
        if (pointer.value is DeviceConfigPointer.Upload) pointer.value = null
        upload.close()
    }

    /** Save with the secrets the card held. [secrets] prints no value. */
    fun saveUpload(secrets: UploadSecrets) = upload.save(secrets)

    /**
     * Turning upload on reads the target and page 11 first. A board with no Collection to publish opens
     * [DeviceConfigDialog.UploadGap], any other the consent. Both close with the link. Turning it off is sent as it is.
     */
    fun setUploadOn(on: Boolean) {
        if (!now.canEdit) return
        if (!on) {
            upload.turnOff()
            return
        }
        startUpload(UploadStart.ON)
    }

    /**
     * Starts [start] once the owner said yes to the target the board holds now, when that needs one. A dialog
     * the owner opened during the read stays, so a confirm meant for it never starts an upload.
     */
    private fun startUpload(start: UploadStart, agreed: UploadTarget? = null, tripsAgreed: Boolean = false) = upload.begin(start, agreed, tripsAgreed, ::askUpload)

    private fun askUpload(question: UploadQuestion) {
        val consent = DeviceConfigDialog.UploadConsent(question.start, question.target, question.trips)
        _dialog.compareAndSet(null, question.gap?.let { DeviceConfigDialog.UploadGap(it, question.target, question.trips) } ?: consent)
    }

    /** The owner's clear yes to files without a Collection. The consent still comes before `up.on`. */
    fun uploadAnyway() {
        val open = _dialog.value as? DeviceConfigDialog.UploadGap ?: return
        _dialog.value = DeviceConfigDialog.UploadConsent(UploadStart.ON, open.target, open.trips)
    }

    /** Leads the owner to what [gap] misses, a field of the Site card or the storage form. Sends nothing. */
    fun fixCollection(gap: CollectionGap) {
        val field = gap.siteField
        if (field != null) {
            // The field is on the settings page below.
            uploadPage.value = null
            pointer.value = DeviceConfigPointer.Site(field)
            return
        }
        upload.open()
        if (gap == CollectionGap.NO_SOURCE_URL) pointer.value = DeviceConfigPointer.Upload(UploadField.SOURCE_URL)
    }

    /** The list shows the Site card, so its field may take the focus. */
    fun pointerReached() {
        pointer.value = (pointer.value as? DeviceConfigPointer.Site)?.copy(reached = true) ?: return
    }

    /** The field took the focus. */
    fun pointerDone() {
        pointer.value = null
    }

    fun requestForgetUpload() {
        open(ConfigFields.UP_FORGET, "1")
    }

    /** `up.test`. At a place of Walkthru.Earth it asks first, as the two test files are public. */
    fun testUpload() = startUpload(UploadStart.TEST)

    /** `up.retry`, after the uploader stopped and the owner fixed the cause. At a place of Walkthru.Earth it asks first. */
    fun retryUpload() = startUpload(UploadStart.RETRY)

    /** The person saw how many files the store refuses. The warning comes back only when that number grows. */
    fun confirmRefused() {
        val seen = state.value.upload
        val count = seen.status?.refused ?: return
        scope.launch { keepRefused(RefusedConfirmed(count, seen.stored?.gen)) }
    }

    /** [confirmed] holds the number and the target it was read with, as the target can change before this is kept. */
    private suspend fun keepRefused(confirmed: RefusedConfirmed) {
        val address = source.snapshot.value.address ?: return
        try {
            refusals?.set(address, confirmed)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Not kept, so the warning shows once more.
        }
    }

    fun turnOffUploadCreateOnly() = upload.turnOffCreateOnly()

    /** [before] runs once [block] made a patch that may go out. */
    private fun apply(change: ConfigChange, before: () -> Unit = {}, block: ConfigPatch.Builder.() -> Unit) {
        val patch = try {
            ConfigPatch.build(block)
        } catch (e: ConfigValidationException) {
            _notices.tryEmit(DeviceConfigNotice.Problem(e.problem))
            return
        }
        before()
        source.applyConfig(patch, change)
    }

    companion object {
        /** Every board key of [manifest] a form may show. */
        fun boardFields(manifest: SetupManifest): List<PlanField> = SetupPlan.fieldsOf(manifest, manifest.configKeys.keys.toList())

        /** An ISO 3166-1 alpha-2 code, the only country the lookup may fill. */
        private val COUNTRY = Regex("[A-Z]{2}")

        /** The longest phone fix the picker waits for before it says the fix failed. */
        const val FIX_TIMEOUT_MS = 25_000L

        /** The only module the sticker card saves today. The others are listed but not supported. */
        const val SUPPORTED_MODEL = "PMS5003T"
    }
}

/** Page reads in all when one fails, the pause before each new try, and the longest wait for a free link. */
private const val READ_TRIES = 3
private const val READ_RETRY_MS = 400L
private const val BUSY_WAIT_MS = 10_000L

/**
 * Runs [read], and when it fails tries again up to [READ_TRIES] times in all. Before each new try
 * it waits a moment and then until the link is free, because a Refresh starts the page 0 read
 * first and that read holds the link (Android answers "link busy" until it ends).
 */
internal suspend fun <T> DeviceConfigSource.readWhenFree(read: suspend () -> T): T {
    var tries = 1
    while (true) {
        try {
            return read()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (tries >= READ_TRIES) throw e
            tries++
            delay(READ_RETRY_MS)
            withTimeoutOrNull(BUSY_WAIT_MS) { snapshot.first { !it.busy } }
        }
    }
}
