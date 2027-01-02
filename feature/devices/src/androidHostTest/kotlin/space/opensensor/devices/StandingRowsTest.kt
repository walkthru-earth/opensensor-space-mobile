package space.opensensor.devices

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.permissions.AccessHooks
import space.opensensor.permissions.AccessKind
import space.opensensor.permissions.RuntimeAccess
import space.opensensor.settings.DetailLevel
import space.opensensor.uitest.Phone
import space.opensensor.uitest.PhonePage
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A row of My devices stays under the finger while a search starts, finds and ends, and while a sensor connects. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StandingRowsTest {
    private val saved = listOf(known("kitchen", 2), known("balcony", 1))
    private var state by mutableStateOf(DevicesUiState())
    private val sent = mutableListOf<DevicesAction>()

    private fun known(id: String, seen: Long) = KnownSensor(id, id, thing = "t-$id", lastSeenMs = seen, hasWifiAccess = true)

    private fun near(id: String, rssi: Int, flags: Int? = null, bonded: Boolean = false) = NearbySensor(id, id, rssi, bonded, advertFlags = flags)

    private fun list(vararg nearby: NearbySensor, setup: Set<String> = emptySet(), saved: List<KnownSensor> = this.saved, wifi: List<WifiSensor> = emptyList(), active: List<ActiveLink> = emptyList()) =
        DeviceListMerge.merge(nearby.toList(), saved, wifi = wifi, active = active, archive = emptyMap(), setup = setup)

    private fun page(phone: Phone = Phone(width = 360, height = 1400), level: DetailLevel = DetailLevel.SIMPLE, check: PhonePage.(nodes: () -> List<SemanticsNode>) -> Unit) {
        val access = RuntimeAccess(AccessKind.BLUETOOTH)
        access.bind(
            AccessHooks.rationaleBased(
                granted = { true },
                rationaleDue = { false },
                requestPermission = {},
                openSettings = {},
                radioOn = { true },
                requestTurnOn = {},
            ),
        )
        PhonePage(phone) { OpenSensorTheme { MyDevicesScreen(state, level, access, DevicesPlatform(collectInBackground = true), onAction = { sent += it }) } }
            .use { page -> page.check { page.nodes(merged = true) } }
    }

    private fun List<SemanticsNode>.row(name: String) =
        single { node -> node.config.contains(SemanticsActions.OnClick) && node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == name } }

    private fun PhonePage.show(next: DevicesUiState) {
        state = next
        settle()
    }

    @Test
    fun aSearchMovesNoRow() {
        state = DevicesUiState(list = list())
        page { nodes ->
            fun tops() = listOf("kitchen", "balcony").map { nodes().row(it).positionInRoot.y }
            val first = tops()
            assertTrue(first[0] < first[1])
            show(DevicesUiState(list = list(), scanning = true))
            assertEquals(first, tops(), "the search starts")
            show(DevicesUiState(list = list(near("attic", -40)), scanning = true))
            assertEquals(first, tops(), "a new sensor is heard")
            show(DevicesUiState(list = list(near("attic", -40), near("cellar", -30)), scanning = false))
            assertEquals(first, tops(), "the search ends")
            assertTrue(nodes().row("attic").positionInRoot.y < nodes().row("cellar").positionInRoot.y, "the stronger one came later")
            show(DevicesUiState(list = list(near("attic", -40), near("balcony", -20))))
            assertTrue(nodes().row("kitchen").positionInRoot.y < nodes().row("balcony").positionInRoot.y, "a sensor of this phone comes near")
        }
    }

    @Test
    fun aNewSensorSaysWhatItIsAndOpensTheWizard() {
        state = DevicesUiState(list = list(near("attic", -40, flags = 64), near("cellar", -50, flags = 0), near("porch", -60), setup = setOf("attic")))
        page { nodes ->
            fun words(name: String) = nodes().row(name).config[SemanticsProperties.Text].map { it.text }
            assertTrue("new" in words("attic"))
            assertTrue("set up already" in words("cellar"))
            assertTrue(words("porch").none { it == "new" || it == "set up already" })
            nodes().row("attic").config[SemanticsActions.OnClick].action?.invoke()
            nodes().row("kitchen").config[SemanticsActions.OnClick].action?.invoke()
            val taps = sent.filter { it is DevicesAction.Add || it is DevicesAction.Open }
            assertEquals(listOf(DevicesAction.Add("attic", "attic"), DevicesAction.Open("kitchen", "kitchen", connect = true)), taps)
        }
    }

    /** What a saved sensor goes through in the first seconds of a search, with two new ones below it. */
    @Test
    fun aSensorOfThisPhoneKeepsItsHeightWhileItIsHeardAndConnects() {
        val long = "the kitchen window"
        val saved = listOf(known(long, 2), known("balcony", 1))
        val new = arrayOf(near("attic", -40, flags = 64), near("cellar", -50))
        val link = ActiveLink(long, long, LinkPhase.CONNECTING)
        val onWifi = listOf(WifiSensor("x", "t-$long"))
        val heard = near(long, -60, bonded = true)
        for (phone in listOf(false, true).flatMap { arabic -> listOf(1f to 360, 2f to 360, 2f to 320).map { (font, width) -> Phone(arabic, font, width, height = 2600) } }) {
            for (level in DetailLevel.entries) {
                state = DevicesUiState(list = list(*new, saved = saved), scanning = true)
                page(phone, level) { nodes ->
                    fun tops() = listOf(long, "balcony", "attic", "cellar").map { nodes().row(it).positionInRoot.y }
                    val first = tops()
                    fun stands(moment: String, next: DeviceList) {
                        show(state.copy(list = next))
                        assertEquals(first, tops(), "$phone, $level, $moment")
                    }
                    stands("it is on the Wi-Fi", list(*new, saved = saved, wifi = onWifi))
                    stands("it is heard", list(*new, heard, saved = saved))
                    stands("it is heard and on the Wi-Fi", list(*new, heard, saved = saved, wifi = onWifi))
                    stands("both are heard", list(*new, heard, near("balcony", -90), saved = saved))
                    stands("it connects", list(*new, heard, saved = saved, active = listOf(link)))
                    val open = link.copy(phase = LinkPhase.CONNECTED)
                    stands("it is connected", list(*new, saved = saved, wifi = onWifi, active = listOf(open)))
                    stands("it reads its files", list(*new, saved = saved, active = listOf(open.copy(collecting = true))))
                    stands("files arrive", list(*new, saved = saved, active = listOf(open.copy(collecting = true, filesDone = 3, filesTotal = 120))))
                    val broken = open.copy(phase = LinkPhase.RECONNECTING)
                    stands("the link breaks under the sync", list(*new, saved = saved, active = listOf(broken.copy(collecting = true, filesDone = 3, filesTotal = 120))))
                    stands("the link breaks", list(*new, saved = saved, active = listOf(broken)))
                    stands("it is away again", list(*new, saved = saved))
                }
            }
        }
    }

    private fun List<SemanticsNode>.hasNewButton() = any { it.config.getOrNull(SemanticsProperties.TestTag) == NEW_BUTTON_TAG }

    @Test
    fun aNewSensorBelowTheScreenIsNamedBesideScanAndATapGoesToIt() {
        val many = (1..4).map { known("saved $it", 9L - it) }
        for (arabic in listOf(false, true)) {
            for ((font, count) in listOf(1f to 4, 2f to 2)) {
                val phone = Phone(arabic, font, width = 360, height = 640)
                val saved = many.take(count)
                state = DevicesUiState(list = list(saved = saved), scanning = true)
                page(phone) { nodes ->
                    val top = nodes().row("saved 1").positionInRoot.y
                    assertTrue(!nodes().hasNewButton(), "$phone, nothing is new")
                    show(state.copy(list = list(near("cellar", -50, flags = 0), saved = saved)))
                    assertTrue(!nodes().hasNewButton(), "$phone, this one is set up already")
                    show(state.copy(list = list(near("cellar", -50, flags = 0), near("attic", -60, flags = 64), saved = saved, setup = setOf("attic"))))
                    assertEquals(top, nodes().row("saved 1").positionInRoot.y, "$phone, the button moves no row")
                    val button = nodes().single { it.config.getOrNull(SemanticsProperties.TestTag) == NEW_BUTTON_TAG }
                    assertEquals(if (arabic) "فيه حساس جديد" else "1 new sensor", button.config[SemanticsProperties.Text].single().text)
                    assertSeen(button)
                    assertEquals(emptyList(), cutTexts().filter { "new" in it || "جديد" in it })
                    tap(button.boundsInRoot.center)
                    settle(1500)
                    val row = nodes().row("attic").boundsInRoot
                    val scan = tagged(SCAN_BUTTON_TAG).boundsInRoot
                    assertTrue(row.center.y > 0 && row.center.y < scan.top, "$phone, the new sensor is at $row, Scan at $scan")
                    assertTrue(!nodes().hasNewButton(), "$phone, it is in sight")
                }
            }
        }
    }

    @Test
    fun aNewSensorInSightHasNoButton() {
        state = DevicesUiState(list = list(near("attic", -40, flags = 64), saved = saved.take(1)))
        page(Phone(width = 360, height = 640)) { nodes -> assertTrue(!nodes().hasNewButton()) }
    }
}
