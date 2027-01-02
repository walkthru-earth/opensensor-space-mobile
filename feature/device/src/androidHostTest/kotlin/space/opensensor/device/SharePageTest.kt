package space.opensensor.device

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.ble.TransportKind
import space.opensensor.data.history.Metrics
import space.opensensor.data.protocol.CollectionState
import space.opensensor.data.protocol.DeviceConfig
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.S3Target
import space.opensensor.data.protocol.ThingMobility
import space.opensensor.data.protocol.UploadDraft
import space.opensensor.data.protocol.UploadError
import space.opensensor.data.protocol.UploadKind
import space.opensensor.data.protocol.UploadState
import space.opensensor.data.protocol.UploadStatus
import space.opensensor.data.protocol.UploadTarget
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.model.SiteField
import space.opensensor.model.ThingSite
import space.opensensor.uitest.Phone
import space.opensensor.uitest.PhonePage
import space.opensensor.uitest.SmallPhones
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** *Share with everybody* asks for the name first, says plainly when it is closed, and calls a sensor public only when it is. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SharePageTest {
    init {
        Metrics.install(emptyList())
    }

    private val actions = mutableListOf<DeviceConfigAction>()

    /** The last tap. A page that closes also says that the upload is out of sight. */
    private val tapped get() = actions.last { it !is DeviceConfigAction.UploadShown }
    private val tall = Phone(width = 411, height = 2400)

    private fun stored(draft: UploadDraft, on: Boolean) = UploadTarget(
        on = on, complete = true, gen = 3, kind = draft.kind, endpoint = draft.endpoint, publicEndpoint = draft.publicEndpoint, prefix = draft.prefix,
        s3 = S3Target(draft.flavor, region = draft.region, bucket = draft.bucket, style = draft.style, keyIdSet = true, secretSet = true),
        hostName = draft.hostName, hostUrl = draft.hostUrl, sourceUrl = draft.sourceUrl,
    )

    private val free = UploadTarget(on = false, complete = false, gen = 0, publicEndpoint = "")

    private fun state(
        target: UploadTarget = free,
        place: HostedPlaceState = HostedPlaceState(open = true),
        site: ThingSite = ThingSite(),
        status: UploadStatus = UploadStatus(collection = CollectionState.OK),
        used: HostedPlace? = null,
        mobility: ThingMobility = ThingMobility.FIXED,
        page: UploadPage? = UploadPage.SHARE,
    ) = DeviceConfigUiState(
        DeviceConfigSnapshot(connection = ConnectionState.Ready(247), transport = TransportKind.BLE, config = UploadSource().snapshot.value.config, info = DeviceInfo(proto = 3, schema = "waveshare-sim7670g-telemetry-v5", thing = THING)),
        location = DeviceLocationState(supported = true, mobility = mobility, storedCell = "88754e6499fffff", page = DeviceConfig()),
        site = DeviceSiteState(supported = true, stored = site, draft = site),
        upload = DeviceUploadState(supported = true, thing = THING, stored = target, status = status),
        place = place.copy(end = "0c13"),
        stores = StoreChoice(THING, loaded = true, used = used),
        uploadPage = page,
    )

    private val offer = HostedPlaceState(PlaceStep.OFFER, open = true)
    private val shares = stored(HostedPlace.PRODUCTION.draft(THING), on = true)
    private val own = stored(HostedPlace.PRODUCTION.draft(THING).copy(endpoint = "https://s3.example.org", publicEndpoint = "", bucket = "mine", hostName = "", hostUrl = ""), on = true)

    private fun page(state: DeviceConfigUiState, phone: Phone = tall) = PhonePage(phone) { OpenSensorTheme { UploadPageScreen(state, { actions += it }, onReconnect = {}) } }

    private fun entry(state: DeviceConfigUiState, phone: Phone = tall) = PhonePage(phone) { OpenSensorTheme { UploadEntryCard(state, { actions += it }) } }

    private fun SemanticsNode.says() = config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }

    private fun PhonePage.words() = nodes(merged = true).flatMap { it.says() }

    private fun PhonePage.button(label: String) = nodes(merged = true).single { label in it.says() && SemanticsActions.OnClick in it.config }

    private fun PhonePage.press(label: String) {
        button(label).config[SemanticsActions.OnClick].action?.invoke()
        settle()
    }

    private fun words(state: DeviceConfigUiState) = page(state).use { it.words() }

    @Test
    fun theNameComesBeforeThePageInTheBrowser() {
        page(state(place = offer)).use { page ->
            assertTrue("Which name may people see?" in page.words())
            assertFalse("Open the page" in page.words(), "no page before the name")
            assertTrue(SemanticsProperties.Disabled in page.button("Go on").config)
            page.nodes().single { SemanticsActions.SetText in it.config }.config[SemanticsActions.SetText].action?.invoke(AnnotatedString("Our street"))
            assertTrue(DeviceConfigAction.SiteValue(SiteField.PROVIDER, "Our street") in actions)
        }
        actions.clear()
        val typed = state(place = offer).let { it.copy(site = it.site.copy(draft = ThingSite(provider = "Our street"))) }
        page(typed).use { it.press("Go on") }
        assertEquals(DeviceConfigAction.SavePublicName, tapped)
        val named = words(state(place = offer, site = ThingSite(provider = "Our street", title = "Balcony")))
        assertTrue("Open the page" in named && "The id of this sensor ends in 0c13. The page shows the same." in named, "$named")
        assertTrue(named.any { "Our street" in it } && named.any { "Balcony" in it }, "what is public too is said before the yes")
    }

    /** A sensor that somebody started to share is never sent back to the name. */
    @Test
    fun aPersonOnTheWayGoesOn() {
        for (step in listOf(PlaceStep.PAGE, PlaceStep.ASKING, PlaceStep.NEEDS_BLUETOOTH, PlaceStep.KEY_ENDED, PlaceStep.ENDED)) {
            assertEquals(ShareView.WAY, state(place = HostedPlaceState(step, open = true)).shareView, "$step")
            assertEquals(ShareView.WAY, state(shares, place = HostedPlaceState(step, open = true)).shareView, "$step")
        }
    }

    @Test
    fun whileItIsClosedThePageSaysSoAndOwnStorageStaysOpen() {
        page(state(place = HostedPlaceState(open = true, shut = DeskState.CLOSED))).use { page ->
            assertTrue(page.words().any { it.startsWith("Sharing is not open yet.") })
            assertFalse("Which name may people see?" in page.words(), "nobody types a name for nothing")
            page.press("I have my own storage")
        }
        assertEquals(DeviceConfigAction.OpenUploadPage(UploadPage.STORAGE), tapped)
    }

    @Test
    fun whyItCannotBeShared() {
        fun view(state: DeviceConfigUiState) = state.shareView
        assertEquals(ShareView.LOOKING, view(state()))
        assertEquals(ShareView.NO_ANSWER, view(state(place = HostedPlaceState(open = true, shut = DeskState.UNKNOWN))))
        assertEquals(ShareView.INTERNET_OFF, view(state(place = HostedPlaceState(allowed = false))))
        assertEquals(ShareView.NEEDS_UPDATE, view(state(free.copy(publicEndpoint = null))))
        assertEquals(ShareView.NOT_FOR_THIS, view(state(mobility = ThingMobility.MOVING)))
        assertEquals(ShareView.NOT_FOR_THIS, view(state(own)))
        assertEquals(ShareView.AWAY, view(state().let { it.copy(snapshot = it.snapshot.copy(connection = ConnectionState.Disconnected)) }))
        assertEquals(ShareView.NOT_READ, view(state().copy(upload = DeviceUploadState(result = DeviceUploadResult.READ_FAILED))))
    }

    @Test
    fun aSensorIsCalledPublicOnlyAfterItsFirstFile() {
        val name = ThingSite(provider = "Our street")
        val waits = words(state(shares, site = name))
        assertTrue("Waiting for the first data" in waits)
        assertFalse("Your sensor is public" in waits || "See the public list" in waits, "$waits")
        // The time can be the one of a storage before.
        val unsure = words(state(shares, site = name, status = UploadStatus(collection = CollectionState.OK, lastOk = 1)))
        assertTrue("Sharing is on" in unsure && "See the public list" !in unsure, "$unsure")
        val public = words(state(shares, site = name, used = HostedPlace.PRODUCTION))
        assertTrue("Your sensor is public" in public && "See the public list" in public && "Stop sharing" in public, "$public")
        assertTrue(public.any { "once a day" in it && "New sensor ${THING.take(8)}" in it }, "$public")
        assertFalse(public.any { "map" in it.lowercase() }, "no map shows it")
        page(state(shares, site = name, used = HostedPlace.PRODUCTION)).use { it.press("Stop sharing") }
        assertEquals(DeviceConfigAction.UploadOn(false), tapped)
        page(state(shares.copy(on = false), site = name, used = HostedPlace.PRODUCTION)).use { page ->
            assertTrue("Sharing is off" in page.words() && "Your sensor is public" !in page.words())
            page.press("Share again")
        }
        assertEquals(DeviceConfigAction.UploadOn(true), tapped)
    }

    /** Without a name the sensor comes on no list, and the store for tests has none. */
    @Test
    fun theListIsNamedOnlyForASensorThatComesOnIt() {
        val nameless = words(state(shares, used = HostedPlace.PRODUCTION, status = UploadStatus(collection = CollectionState.NO_PROVIDER)))
        assertTrue("Which name may people see?" in nameless && "See the public list" !in nameless, "$nameless")
        val tests = words(state(stored(HostedPlace.DEVELOPMENT.draft(THING), on = true), site = ThingSite(provider = "Our street"), used = HostedPlace.DEVELOPMENT))
        assertTrue("Your sensor is public" in tests && tests.any { it.startsWith("This is the store for tests.") }, "$tests")
        assertFalse("See the public list" in tests)
    }

    @Test
    fun theCardInTheSettingsLeadsToBothPages() {
        entry(state()).use { card ->
            card.press("Share with everybody")
            assertEquals(DeviceConfigAction.OpenUploadPage(UploadPage.SHARE), tapped)
            card.press("I have my own storage")
            assertEquals(DeviceConfigAction.OpenUploadPage(UploadPage.STORAGE), tapped)
        }
        entry(state(own)).use { card ->
            assertFalse("Share with everybody" in card.words())
            assertTrue("Upload is on" in card.words())
            card.press("My own storage")
        }
        entry(state(shares)).use { card ->
            assertTrue("Sharing is on" in card.words() && "I have my own storage" !in card.words(), "${card.words()}")
            assertFalse("Share with everybody" in card.words(), "it shares already")
            card.press("See how it goes")
            assertEquals(DeviceConfigAction.OpenUploadPage(UploadPage.SHARE), tapped)
        }
        // A moving sensor that uploads says what its files show, also before the page is open.
        entry(state(own, mobility = ThingMobility.MOVING)).use { card -> assertTrue(card.words().any { "where a person was" in it }) }
        assertEquals(UploadPage.STORAGE, state(own).pageOfUpload)
        assertEquals(UploadPage.SHARE, state(shares).pageOfUpload)
    }

    /** Somebody who looked at the storage form and came back still has the way to share. */
    @Test
    fun aStorageFormThatIsStillOpenHidesNoStep() {
        val name = ThingSite(provider = "Our street")
        fun DeviceConfigUiState.withForm() = copy(upload = upload.copy(form = UploadForm(UploadPreset.AWS, UploadDraft(kind = UploadKind.S3))))
        assertTrue("Open the page" in words(state(place = offer, site = name).withForm()))
        val trips = state(shares, site = name, mobility = ThingMobility.MOVING).withForm().copy(trips = TripsState(PlaceStep.TRIPS_ON))
        assertTrue(words(trips).any { "To stop, tap Stop sharing above." in it })
    }

    /** What is public stays public, and nobody may think that the button takes it back. */
    @Test
    fun stoppedSharingSaysThatPublicFilesStay() {
        val note = "Nothing new goes up. What is public already stays public."
        val name = ThingSite(provider = "Our street")
        assertTrue(note in words(state(shares.copy(on = false), site = name, used = HostedPlace.PRODUCTION)))
        assertFalse(note in words(state(shares, site = name, used = HostedPlace.PRODUCTION)))
    }

    @Test
    fun aStoppedUploadSaysWhyAndCanGoOnHere() {
        val stopped = UploadStatus(state = UploadState.STOPPED, err = UploadError.AUTH, code = "AccessDenied", collection = CollectionState.OK, lastOk = 1)
        page(state(shares, site = ThingSite(provider = "Our street"), used = HostedPlace.PRODUCTION, status = stopped)).use { page ->
            assertTrue("Last problem" in page.words(), "${page.words()}")
            page.press("Try again now")
        }
        assertEquals(DeviceConfigAction.UploadRetry, tapped)
    }

    @Test
    fun aKeyGivenByHandHasAWayWhileSharingIsClosed() {
        val closed = words(state(place = HostedPlaceState(open = true, shut = DeskState.CLOSED)))
        assertTrue("How to ask for a place and a key" in closed, "$closed")
    }

    /** Everything of the card of a sensor that shares is one tap away. */
    @Test
    fun aSensorThatSharesKeepsAllItsDetails() {
        page(state(shares, used = HostedPlace.PRODUCTION)).use { it.press("Details of the upload") }
        assertEquals(DeviceConfigAction.OpenUploadPage(UploadPage.STORAGE), tapped)
        val details = words(state(shares, used = HostedPlace.PRODUCTION, page = UploadPage.STORAGE))
        assertTrue(listOf("Upload files", "Change storage", "Test upload", "Forget storage").all { it in details }, "$details")
    }

    @Test
    fun theProviderListLeavesOutTheHostedPlaceOnlyWhileThePageOffersOne() {
        fun hosted(state: DeviceConfigUiState) = UploadPreset.HOSTED in state.offeredPresets
        assertFalse(hosted(state(place = offer)))
        assertTrue(hosted(state()), "a key can come by mail")
        assertTrue(hosted(state(place = HostedPlaceState(open = true, shut = DeskState.CLOSED))))
        assertTrue(hosted(state(place = offer).copy(level = space.opensensor.settings.DetailLevel.DEVELOPER)))
        assertTrue(hosted(state(shares)), "a maintainer gives it a new key")
        assertTrue(hosted(state(place = HostedPlaceState(PlaceStep.NEEDS_NEW_KEY))))
    }

    @Test
    fun theStorageOpenedFromSharingLeadsBackThere() {
        var shown by mutableStateOf(state())
        PhonePage(tall) {
            OpenSensorTheme {
                UploadPageScreen(shown, { action -> if (action is DeviceConfigAction.OpenUploadPage) shown = shown.copy(uploadPage = action.page) }, onReconnect = {})
            }
        }.use { page ->
            fun back() {
                page.nodes(merged = true).single { "Back" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }.config[SemanticsActions.OnClick].action?.invoke()
                page.settle()
            }
            page.press("I have my own storage")
            assertEquals(UploadPage.STORAGE, shown.uploadPage)
            back()
            assertEquals(UploadPage.SHARE, shown.uploadPage)
            back()
            assertEquals(null, shown.uploadPage)
        }
    }

    @Test
    fun noWordIsCutOnSmallPhones() {
        val name = ThingSite(provider = "Our street", title = "Balcony")
        val pages = mapOf(
            "closed" to state(place = HostedPlaceState(open = true, shut = DeskState.CLOSED)),
            "name" to state(place = offer),
            "offer" to state(place = offer, site = name),
            "waits" to state(shares, site = name),
            "public" to state(shares, site = name, used = HostedPlace.PRODUCTION),
            "off" to state(shares.copy(on = false), site = name, used = HostedPlace.PRODUCTION),
            "stopped" to state(shares, site = name, used = HostedPlace.PRODUCTION, status = UploadStatus(state = UploadState.STOPPED, err = UploadError.AUTH, code = "AccessDenied", collection = CollectionState.OK, lastOk = 1)),
        )
        for (phone in SmallPhones) {
            for ((what, state) in pages) page(state, phone).use { assertEquals(emptySet<String>(), it.cutTextsOfThePage(), "$what, $phone") }
            entry(state(shares), phone).use { assertEquals(emptyList<String>(), it.cutTexts(), "$phone") }
            entry(state(), phone).use { assertEquals(emptyList<String>(), it.cutTexts(), "$phone") }
        }
    }

    private companion object {
        const val THING = "3f2b9c1e-6a7d-4e58-9b1c-2d4f6a8e0c13"
    }
}
