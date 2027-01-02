package space.opensensor.device

import android.app.Application
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.ble.TransportKind
import space.opensensor.data.history.Metrics
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.designsystem.PageWidth
import space.opensensor.uitest.Phone
import space.opensensor.uitest.PhonePage
import space.opensensor.uitest.SmallPhones
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val THING = "53315f5f-cb85-4d8d-b623-d56266084189"

/** The page *Give away* on small phones in both languages and at the largest text, in every place it can be in. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GiveAwayPageTest {
    init {
        Metrics.install(emptyList())
    }

    private val there = GiveAwayPart.entries.associateWith { GiveAwayFound.THERE }
    private val empty = GiveAwayPart.entries.associateWith { GiveAwayFound.EMPTY }
    private val base = GiveAwayState(open = true, thing = THING, found = there)

    /** Each place of the page, and how many buttons it offers besides Back, the reset guide and the mail. */
    private val places = mapOf(
        "first" to (base to 1),
        "pin" to (base.copy(fixedPin = true) to 1),
        "clearing" to (base.copy(working = true, agreed = true, at = GiveAwayPart.NAME, found = there + (GiveAwayPart.UPLOAD to GiveAwayFound.EMPTY), cleared = setOf(GiveAwayPart.UPLOAD)) to 0),
        "failed" to (base.copy(agreed = true, failed = GiveAwayPart.WIFI) to 1),
        "asked" to (base.copy(found = empty + (GiveAwayPart.PHONES to GiveAwayFound.UNKNOWN), phonesAsked = true) to 2),
        "done" to (base.copy(found = empty + (GiveAwayPart.UPLOAD to GiveAwayFound.NOT_SHOWN), cleared = GiveAwayPart.entries.toSet() - GiveAwayPart.UPLOAD, phonesAsked = true) to 1),
    )

    private fun ui(page: GiveAwayState, linked: Boolean = true, transport: TransportKind = TransportKind.BLE) = DeviceConfigUiState(
        DeviceConfigSnapshot(address = "AA", connection = if (linked) ConnectionState.Ready(247) else ConnectionState.Disconnected, transport = transport, info = DeviceInfo(proto = 3, thing = THING).takeIf { linked }),
        giveAway = page,
    )

    private val SemanticsNode.words: String get() = config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString { it.text }

    private fun PhonePage.words() = nodes().map { it.words }.filter { it.isNotBlank() }

    /** The buttons with words, so not Back. */
    private fun PhonePage.buttons() = nodes(merged = true).filter { it.config.contains(SemanticsActions.OnClick) && it.words.isNotBlank() }

    private fun page(phone: Phone, state: DeviceConfigUiState, forget: () -> Unit = {}, onAction: (DeviceConfigAction) -> Unit = {}) =
        PhonePage(phone) { OpenSensorTheme { GiveAwayPage(state, "Kitchen", onAction, onReconnect = {}, onForget = forget) } }

    @Test
    fun theCardsStandInTheMiddleOfATablet() {
        for (arabic in listOf(false, true)) {
            page(Phone(arabic, width = 1000, height = 1400), ui(base)).use { shown ->
                val room = (1000 - PageWidth.value) / 2 * 2
                val bar = shown.nodes().first { "Kitchen" in it.words }.boundsInRoot.bottom
                val below = shown.nodes().filter { it.words.isNotBlank() && it.boundsInRoot.top > bar }
                assertTrue(below.isNotEmpty())
                for (text in below) assertTrue(text.boundsInRoot.left >= room && text.boundsInRoot.right <= shown.width - room, "${text.words} at ${text.boundsInRoot}")
            }
        }
    }

    @Test
    fun everyPlaceOfThePageFitsASmallPhone() {
        for (phone in SmallPhones) {
            val all = places.mapValues { ui(it.value.first) to it.value.second } +
                ("lost" to (ui(base.copy(agreed = true, cleared = setOf(GiveAwayPart.UPLOAD)), linked = false) to 1)) +
                ("wifi" to (ui(base, transport = TransportKind.LAN) to 1))
            for ((place, case) in all) {
                page(phone, case.first).use { shown ->
                    assertEquals(case.second + 2, shown.buttons().size, "$place on $phone: ${shown.buttons().map { it.words }}")
                    assertEquals(emptySet(), shown.cutTextsOfThePage(), "$place on $phone")
                    // The end of the page is its last button, or its last words while it works, whole above the edge.
                    shown.assertSeen(shown.nodes().filter { it.words.isNotBlank() }.maxBy { it.positionInRoot.y })
                }
            }
        }
    }

    @Test
    fun onlyAPartThatWasReadBackIsCalledCleared() {
        page(Phone(), ui(places.getValue("done").first)).use { shown ->
            assertEquals(4, shown.words().count { it == "Cleared, and the sensor confirms it" })
            assertEquals(1, shown.words().count { it == "The sensor does not say" })
            assertTrue(shown.words().any { "does not say whether this is cleared (The upload" in it })
        }
        page(Phone(), ui(places.getValue("asked").first)).use { shown ->
            assertTrue("Asked for, not confirmed" in shown.words())
            assertFalse(shown.words().any { it.startsWith("The sensor is cleared") || it.startsWith("Cleared") })
        }
    }

    @Test
    fun itSaysWhatStaysAndThePinOnlyWhenThereIsOne() {
        for ((place, pin) in listOf("first" to false, "pin" to true)) {
            page(Phone(), ui(places.getValue(place).first)).use { shown ->
                val said = shown.words().joinToString("\n")
                for (word in listOf("stays public", "on its card", "can go up too and become public", "recordings on this phone", "ID of the sensor stays", PLACE_EMAIL)) assertTrue(word in said, word)
                assertEquals(pin, "Its PIN stays" in said)
            }
        }
    }

    @Test
    fun theButtonOnlyAsksAndTheQuestionNamesTheSensor() {
        for (phone in SmallPhones) {
            val taps = mutableListOf<DeviceConfigAction>()
            page(phone, ui(base), onAction = { taps += it }).use { shown ->
                shown.scrollToEnd()
                shown.tap(shown.buttons().last().boundsInRoot.center)
                assertEquals(listOf<DeviceConfigAction>(DeviceConfigAction.GiveAwayAsk), taps)
            }
            page(phone, ui(base.copy(asking = true))).use {
                val question = checkNotNull(rootOf(checkNotNull(ShadowDialog.getLatestDialog().window).decorView))
                question.measureAndLayoutForTest()
                val nodes = question.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
                assertTrue(nodes.any { "Kitchen" in it.words }, "$phone")
                val buttons = nodes.filter { it.config.contains(SemanticsActions.OnClick) }
                assertEquals(2, buttons.size)
                assertTrue(buttons.all { it.boundsInRoot.height >= it.size.height - 1 }, "$phone")
            }
        }
    }

    private fun rootOf(view: android.view.View): RootForTest? =
        view as? RootForTest ?: (view as? android.view.ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { rootOf(group.getChildAt(it)) } }

    @Test
    fun theMailButtonOpensAMailWithTheId() {
        page(Phone(), ui(base)).use { shown ->
            val mail = shown.buttons().single { it.words == "Write the mail" }
            mail.config[SemanticsActions.OnClick].action?.invoke()
            shown.settle()
            val started = shadowOf(RuntimeEnvironment.getApplication() as Application).nextStartedActivity
            val link = started.dataString.orEmpty()
            assertTrue(link.startsWith("mailto:$PLACE_EMAIL?") && THING in link, link)
        }
    }

    @Test
    fun phonesThatWereAskedForWithNoAnswerOfferTheNextTry() {
        val asked = places.getValue("asked").first
        val taps = mutableListOf<DeviceConfigAction>()
        page(Phone(), ui(asked), onAction = { taps += it }).use { shown ->
            shown.buttons().single { it.words == "Try again" }.config[SemanticsActions.OnClick].action?.invoke()
            assertEquals(listOf<DeviceConfigAction>(DeviceConfigAction.GiveAwayAgain), taps)
        }
        page(Phone(), ui(asked, linked = false)).use { shown -> assertEquals(1, shown.buttons().count { it.words == "Reconnect" }) }
    }

    @Test
    fun takingItOffThePhoneComesOnlyAtTheEnd() {
        var gone = 0
        for ((place, offered) in listOf("first" to 0, "clearing" to 0, "failed" to 0, "asked" to 1, "done" to 1)) {
            page(Phone(), ui(places.getValue(place).first), forget = { gone++ }).use { shown ->
                val button = shown.buttons().filter { it.words == "Take it off this phone" }
                assertEquals(offered, button.size, place)
                button.forEach { it.config[SemanticsActions.OnClick].action?.invoke() }
            }
        }
        assertEquals(2, gone)
    }

    @Test
    fun itsCardIsTheLastOneAndOnlyOpensThePage() {
        val taps = mutableListOf<DeviceConfigAction>()
        for (phone in SmallPhones) {
            PhonePage(phone) {
                OpenSensorTheme {
                    LazyColumn(Modifier.fillMaxSize()) { deviceSettingsItems(ui(GiveAwayState()), LanAccess(granted = true, requestable = false), null, canScan = false) { taps += it } }
                }
            }.use { shown ->
                shown.scrollToEnd()
                assertEquals(emptyList(), shown.cutTexts())
                val last = shown.buttons().maxBy { it.positionInRoot.y }
                last.config[SemanticsActions.OnClick].action?.invoke()
            }
        }
        assertEquals(List(SmallPhones.size) { DeviceConfigAction.GiveAwayOpen }, taps.filter { it !is DeviceConfigAction.UploadShown })
    }
}
