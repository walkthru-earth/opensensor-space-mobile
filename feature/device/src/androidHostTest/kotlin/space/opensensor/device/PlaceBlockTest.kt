package space.opensensor.device

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.ble.TransportKind
import space.opensensor.data.history.Metrics
import space.opensensor.data.protocol.UploadState
import space.opensensor.data.protocol.UploadStatus
import space.opensensor.data.protocol.UploadTarget
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.model.ThingSite
import java.io.File
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Every step of the way to a hosted place has its own words and a way on, in both languages. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlaceBlockTest {
    init {
        Metrics.install(emptyList())
    }

    private val actions = mutableListOf<DeviceConfigAction>()

    private fun state(step: PlaceStep?, upload: DeviceUploadState = DeviceUploadState(supported = true, stored = UploadTarget(on = false, complete = false, gen = 0, publicEndpoint = ""), status = UploadStatus()), transport: TransportKind = TransportKind.BLE) =
        DeviceConfigUiState(DeviceConfigSnapshot(connection = ConnectionState.Ready(247), transport = transport), upload = upload, place = HostedPlaceState(step, "0c13"), site = DeviceSiteState(supported = true, stored = ThingSite(provider = "Our street")))

    /** The bar of a running step never ends, so without this each of its frames asks for the next at once. */
    @Before
    fun framesTakeTime() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
    }

    private fun root(view: View): RootForTest? =
        view as? RootForTest ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { root(group.getChildAt(it)) } }

    private fun List<SemanticsNode>.words() = flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }

    private fun <T> drawn(state: DeviceConfigUiState, picture: String? = null, details: Boolean = false, use: (List<SemanticsNode>) -> T): T {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        activity.setContent { OpenSensorTheme { Column { if (details) CloudUploadCard(state, onAction = { actions += it }) else ShareCard(state, onAction = { actions += it }) } } }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        val view = activity.window.decorView
        System.getenv("PLACE_PICTURES")?.takeIf { picture != null }?.let { folder ->
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
            File(folder, "$picture.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        val answer = use(checkNotNull(root(view)).semanticsOwner.getAllSemanticsNodes(mergingEnabled = true))
        // An activity left open can stop the recompositions of the next test in this JVM.
        controller.pause().stop().destroy()
        shadowOf(Looper.getMainLooper()).idle()
        return answer
    }

    private fun trips(step: PlaceStep?, from: Long? = System.currentTimeMillis() / 1000, stays: Boolean = false) = state(null).copy(snapshot = UploadSource().snapshot.value, trips = TripsState(step, "0c13", stays, from))

    private fun everyStepHasWords(language: String) {
        everyStepHasWords(PlaceStep.entries.filter { !it.tripsAlone }, language) { state(it) }
        everyStepHasWords(PlaceStep.entries - setOf(PlaceStep.ON, PlaceStep.TESTS_CLOSED), "$language-trips") { trips(it) }
    }

    private fun everyStepHasWords(steps: List<PlaceStep>, language: String, state: (PlaceStep) -> DeviceConfigUiState) {
        val plain = drawn(state(null)) { it.words() }
        val said = steps.associateWith { step ->
            drawn(state(step), "$language-$step") { nodes ->
                val words = nodes.words() - plain.toSet()
                assertTrue(words.size >= 2, "$step says $words")
                assertFalse(words.any { '%' in it || "null" in it }, "$step says $words")
                words
            }
        }
        assertEquals(said.size, said.values.toSet().size, "no two steps look the same")
        for (step in listOf(PlaceStep.REFUSED, PlaceStep.FAULT, PlaceStep.ENDED, PlaceStep.NEEDS_NEW_KEY)) assertTrue(said.getValue(step).any { PLACE_EMAIL in it }, "$step")
        for (step in listOf(PlaceStep.OFFER, PlaceStep.PAGE, PlaceStep.REFUSED)) assertTrue(said.getValue(step).any { "0c13" in it }, "$step")
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h1400dp-xhdpi")
    fun everyStepHasWordsInEnglish() = everyStepHasWords("en")

    @Test
    @Config(qualifiers = "ar-rEG-w411dp-h1400dp-xhdpi")
    fun everyStepHasWordsInArabic() = everyStepHasWords("ar")

    /** A step with no button ends by itself, or nobody here can change it. */
    @Test
    fun whatAPersonCanChangeHasAButton() {
        val none = PlaceStep.entries.filter { !it.tripsAlone && placeWords(it).taps.isEmpty() }.toSet()
        assertEquals(setOf(PlaceStep.FULL, PlaceStep.TESTS_CLOSED, PlaceStep.ASKING, PlaceStep.SLOW, PlaceStep.FAULT, PlaceStep.SENDING, PlaceStep.NOT_FOR_THIS, PlaceStep.PAGE_CLOSED, PlaceStep.ENDED, PlaceStep.NEEDS_NEW_KEY, PlaceStep.ON), none)
        val trips = PlaceStep.entries.filter { it.tripsAlone && tripsWords(it).taps.isEmpty() }.toSet()
        assertEquals(setOf(PlaceStep.NEEDS_UPDATE, PlaceStep.OTHER_PHONE, PlaceStep.TRIPS_SETTING, PlaceStep.TRIPS_ON, PlaceStep.TRIPS_HELD), trips)
    }

    private fun tap(nodes: List<SemanticsNode>, words: String) {
        nodes.single { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == words } && SemanticsActions.OnClick in node.config }.config[SemanticsActions.OnClick].action?.invoke()
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h1400dp-xhdpi")
    fun theButtonsDoWhatTheySay() {
        drawn(state(PlaceStep.OFFER)) { tap(it, "Open the page") }
        assertEquals(PlaceLanguage.ENGLISH, assertIs<DeviceConfigAction.PlaceOpenPage>(actions.single()).language)
        actions.clear()
        drawn(state(PlaceStep.PAGE)) { tap(it, "I said yes, go on") }
        assertEquals(listOf<DeviceConfigAction>(DeviceConfigAction.PlaceGoOn), actions)
        actions.clear()
        drawn(state(PlaceStep.NEEDS_BLUETOOTH, transport = TransportKind.LAN)) { tap(it, "Reconnect over Bluetooth") }
        assertEquals(listOf<DeviceConfigAction>(DeviceConfigAction.ReconnectOverBluetooth), actions)
        drawn(state(PlaceStep.NEEDS_BLUETOOTH)) { assertFalse("Reconnect over Bluetooth" in it.words()) }
    }

    /** The hour of a visit can end while the card is open. */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h1400dp-xhdpi")
    fun afterAnHourTheCardSaysFromWhenOnThePageComesBack() {
        val nowS = System.currentTimeMillis() / 1000
        fun words(visitAt: Long, often: Boolean = false) = drawn(state(null).copy(place = HostedPlaceState(PlaceStep.PAGE, "0c13", visitAt = visitAt, often = often)), "en-LATER-$often".takeIf { visitAt < nowS }) { it.words() }
        assertTrue("Open the page again" in words(nowS))
        val later = words(nowS - 7_200)
        assertFalse("Open the page again" in later)
        val at = formatEpoch(nowS + 79_200, kotlinx.datetime.TimeZone.currentSystemDefault(), "EEE d MMM HH:mm")
        assertTrue(later.any { at in it }, "$later")
        assertFalse(later.any { PLACE_EMAIL in it })
        assertTrue(words(nowS - 7_200, often = true).any { PLACE_EMAIL in it })
    }

    /** The same for trips, where *Not now* leads back to the other way as long as there was no yes. */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h1400dp-xhdpi")
    fun afterAnHourTheCardForTripsSaysItToo() {
        val nowS = System.currentTimeMillis() / 1000
        fun words(visitAt: Long, often: Boolean = false, leaves: Boolean = false) =
            drawn(trips(PlaceStep.PAGE, from = null).let { it.copy(trips = it.trips.copy(visitAt = visitAt, often = often, leaves = leaves)) }) { it.words() }
        assertTrue("Open the page again" in words(nowS))
        val later = words(nowS - 7_200)
        assertFalse("Open the page again" in later || "Not now" in later, "$later")
        val at = formatEpoch(nowS + 79_200, kotlinx.datetime.TimeZone.currentSystemDefault(), "EEE d MMM HH:mm")
        assertTrue(later.any { at in it }, "$later")
        assertFalse(later.any { PLACE_EMAIL in it })
        assertTrue(words(nowS - 7_200, often = true).any { PLACE_EMAIL in it })
        assertTrue("Not now" in words(nowS - 7_200, leaves = true))
    }

    /** Files made while Moving before the time of a yes are refused, and that is no fault of the sensor. */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h1400dp-xhdpi")
    fun refusedFilesAreNoFaultWithAYesForTrips() {
        fun with(from: Long?): DeviceConfigUiState = trips(if (from == null) null else PlaceStep.TRIPS_ON, from).let {
            it.copy(refusedConfirmed = 0, upload = it.upload.copy(status = UploadStatus(state = UploadState.IDLE, refused = 37)))
        }
        val plain = with(System.currentTimeMillis() / 1000)
        assertFalse(plain.warnsOfRefused)
        drawn(plain, details = true) { nodes ->
            val words = nodes.words()
            assertTrue(words.any { it.startsWith("Some files did not go up.") }, "$words")
            assertFalse(words.any { "37" in it } || "Got it" in words, "$words")
        }
        assertTrue(with(null).warnsOfRefused)
        drawn(with(null), details = true) { nodes -> assertTrue(nodes.words().any { it.startsWith("The storage did not accept 37 files") } && "Got it" in nodes.words()) }
    }

    /** A yes that ended is said as that and not as something that does not work. */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h1400dp-xhdpi")
    fun aYesThatEndedIsSaidWithTheTimeOfTheNextPage() {
        val nowS = System.currentTimeMillis() / 1000
        val words = drawn(trips(PlaceStep.LATER, from = null).let { it.copy(trips = it.trips.copy(visitAt = nowS - 7_200, asks = true, over = true)) }) { it.words() }
        val at = formatEpoch(nowS + 79_200, kotlinx.datetime.TimeZone.currentSystemDefault(), "EEE d MMM HH:mm")
        assertTrue(words.any { it.startsWith("There is no yes for trips any more") && at in it }, "$words")
        assertFalse(words.any { "do not work" in it })
    }

    /** Only somebody who opened the page can have a yes there, so nobody else gets the button. */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h1400dp-xhdpi")
    fun aFullOrClosedDeskStillTakesAYesThatWasSaid() {
        for (step in listOf(PlaceStep.FULL, PlaceStep.PAGE_CLOSED)) {
            fun with(asks: Boolean) = trips(step, from = null).let { it.copy(trips = it.trips.copy(asks = asks, leaves = asks)) }
            drawn(with(false)) { assertFalse("I said yes, go on" in it.words() || "Not now" in it.words(), "$step") }
            actions.clear()
            drawn(with(true)) {
                assertTrue("Not now" in it.words())
                tap(it, "I said yes, go on")
            }
            assertEquals(listOf<DeviceConfigAction>(DeviceConfigAction.TripsGoOn), actions)
        }
    }

    /** With a time there nobody needs the page, so no answer has no button for it. */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h1400dp-xhdpi")
    fun noAnswerWithATimeOpensNoPage() {
        val page = "Open the page again"
        assertFalse(drawn(trips(PlaceStep.NO_ANSWER)) { page in it.words() })
        assertTrue(drawn(trips(PlaceStep.NO_ANSWER, from = null).let { it.copy(trips = it.trips.copy(visitAt = System.currentTimeMillis() / 1000)) }) { page in it.words() })
    }

    /** With no answer the card names the time of the next page only while that is ahead. */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h1400dp-xhdpi")
    fun noAnswerNamesNoTimeThatIsOver() {
        val nowS = System.currentTimeMillis() / 1000
        fun words(visitAt: Long) = drawn(state(null).copy(place = HostedPlaceState(PlaceStep.NO_ANSWER, "0c13", visitAt = visitAt))) { it.words() }
        assertTrue("Try again" in words(nowS) && "Open the page again" in words(nowS))
        assertTrue(words(nowS - 7_200).any { "Please try again from" in it })
        val over = words(nowS - 90_000)
        assertFalse(over.any { "Please try again from" in it } || "Open the page again" in over, "$over")
        assertTrue("Try again" in over)
        val trips = drawn(trips(PlaceStep.NO_ANSWER, from = null).let { it.copy(trips = it.trips.copy(visitAt = nowS - 90_000, asks = true, leaves = true)) }) { it.words() }
        assertFalse(trips.any { "Please try again from" in it } || "Open the page again" in trips, "$trips")
        assertTrue("Try again" in trips && "Not now" in trips)
    }

    @Test
    @Config(qualifiers = "ar-rEG-w411dp-h1400dp-xhdpi")
    fun theArabicAppOpensTheArabicPage() {
        drawn(state(PlaceStep.OFFER)) { tap(it, "فتح الصفحة") }
        assertEquals(PlaceLanguage.ARABIC, assertIs<DeviceConfigAction.PlaceOpenPage>(actions.single()).language)
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h1400dp-xhdpi")
    fun theFormOfOnesOwnStoreHidesItAndALostLinkDoesNot() {
        val title = "A place for your sensor"
        val open = state(PlaceStep.OFFER)
        drawn(open) { assertTrue(title in it.words()) }
        drawn(open.copy(upload = open.upload.copy(form = UploadForm(null, null)))) { assertFalse(title in it.words()) }
        drawn(state(PlaceStep.NEEDS_BLUETOOTH, upload = DeviceUploadState())) { assertTrue(title in it.words()) }
        assertTrue(DeviceSection.Upload in state(PlaceStep.NEEDS_BLUETOOTH, upload = DeviceUploadState()).sections)
        assertFalse(DeviceSection.Upload in state(null, upload = DeviceUploadState()).sections)
    }

    /** Both ways to the other place are taps, and the card says what the key of a fixed place ends before its page opens. */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h1400dp-xhdpi")
    fun aPersonWithAYesForTripsCanChooseAFixedPlace() {
        val button = "Only a fixed place instead"
        val open = trips(PlaceStep.LATER).let { it.copy(place = it.place.copy(open = true)) }
        drawn(open, "en-trips-or-fixed") { tap(it, button) }
        assertEquals(listOf<DeviceConfigAction>(DeviceConfigAction.TripsStayFixed), actions)
        assertFalse(drawn(trips(PlaceStep.LATER)) { button in it.words() }, "no place for this sensor, as on Moving")
        assertFalse(drawn(open.copy(trips = open.trips.copy(from = null, asks = true, leaves = true))) { button in it.words() }, "Not now is enough")
        drawn(open.copy(trips = open.trips.copy(from = null, asks = true, leaves = true, known = true))) { assertTrue(button in it.words() && "Not now" !in it.words(), "both would do the same") }
        assertFalse(drawn(open.copy(trips = open.trips.copy(step = PlaceStep.NEEDS_NEW_KEY))) { button in it.words() })

        actions.clear()
        val ends = "Its key ends a yes to public trips"
        fun place(step: PlaceStep) = state(step).let { it.copy(place = it.place.copy(endsTrips = true, leadsBack = true)) }
        drawn(place(PlaceStep.OFFER), "en-fixed-ends-trips") { nodes ->
            assertTrue(nodes.words().any { ends in it } && "Open the page" in nodes.words())
            tap(nodes, "Back to public trips")
        }
        assertEquals(listOf<DeviceConfigAction>(DeviceConfigAction.PlaceBackToTrips), actions)
        // After Not now there is no tap to take back.
        drawn(place(PlaceStep.OFFER).let { it.copy(place = it.place.copy(leadsBack = false)) }) { nodes -> assertTrue(nodes.words().any { ends in it } && "Back to public trips" !in nodes.words()) }
        drawn(place(PlaceStep.ASKING)) { nodes -> assertTrue(nodes.words().any { ends in it } && "Back to public trips" !in nodes.words()) }
        drawn(state(PlaceStep.OFFER)) { nodes -> assertFalse(nodes.words().any { ends in it } || "Back to public trips" in nodes.words()) }
    }

    private fun canTap(nodes: List<SemanticsNode>, words: String) =
        nodes.single { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == words } && SemanticsActions.OnClick in node.config }.config.getOrNull(SemanticsProperties.Disabled) == null

    /** The words follow the switch and the time, so none says that files go up while upload is off. */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h1400dp-xhdpi")
    fun theWordsFollowTheUploadAndTheTime() {
        val now = System.currentTimeMillis() / 1000
        fun says(state: DeviceConfigUiState, words: String) = drawn(state) { nodes -> nodes.words().any { words in it } }
        fun with(step: PlaceStep, from: Long, on: Boolean) = trips(step, from).let { it.copy(trips = it.trips.copy(on = on)) }
        assertTrue(says(with(PlaceStep.TRIPS_FIXED, now - 9_000, on = false), "upload is off, so no trip goes up"))
        assertTrue(says(with(PlaceStep.TRIPS_FIXED, now - 9_000, on = true), "still go up"))
        for (step in listOf(PlaceStep.TRIPS_ON, PlaceStep.TRIPS_FIXED)) {
            assertTrue(says(with(step, now + 600, on = true), "Trips count from"), "$step")
            assertFalse(says(with(step, now - 9_000, on = true), "Trips count from"), "$step")
        }
        assertTrue(says(with(PlaceStep.TRIPS_OFF, now + 600, on = false), "Trips count from"))
        drawn(with(PlaceStep.TRIPS_OFF, now - 9_000, on = false)) { tap(it, "Turn upload on") }
        assertEquals(listOf<DeviceConfigAction>(DeviceConfigAction.TripsMove), actions)
    }

    /** A Fixed sensor writes where it stood into its file of 15 minutes, so nobody can set it to Moving before that. */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h1400dp-xhdpi")
    fun theButtonForMovingWaitsForItsTime() {
        val now = System.currentTimeMillis() / 1000
        drawn(trips(PlaceStep.TRIPS_AGREED, now - 600)) { assertFalse(canTap(it, "Set to Moving now")) }
        drawn(trips(PlaceStep.TRIPS_AGREED, now - 901)) {
            assertTrue(canTap(it, "Set to Moving now"))
            tap(it, "Set to Moving now")
        }
        assertEquals(listOf<DeviceConfigAction>(DeviceConfigAction.TripsMove), actions)
        actions.clear()
        drawn(trips(PlaceStep.OFFER)) { tap(it, "Open the page") }
        assertIs<DeviceConfigAction.TripsOpenPage>(actions.single())
        actions.clear()
        drawn(trips(PlaceStep.PAGE)) { tap(it, "Not now") }
        assertEquals(listOf<DeviceConfigAction>(DeviceConfigAction.TripsLeave), actions)
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h1400dp-xhdpi")
    fun aSensorWithAPublicPlaceIsToldThatItStays() {
        val stays = "This sensor has a public place already"
        drawn(trips(PlaceStep.OFFER, stays = true)) { nodes -> assertTrue(nodes.words().any { it.startsWith(stays) }) }
        drawn(trips(PlaceStep.OFFER)) { nodes -> assertFalse(nodes.words().any { it.startsWith(stays) }) }
        // A way under way to a place for a fixed sensor is the only one on the card.
        drawn(trips(PlaceStep.OFFER).copy(place = HostedPlaceState(PlaceStep.PAGE, "0c13"))) { assertFalse("Public trips" in it.words()) }
        assertTrue(DeviceSection.Upload in trips(PlaceStep.NEEDS_BLUETOOTH).copy(upload = DeviceUploadState()).sections)
    }
}
