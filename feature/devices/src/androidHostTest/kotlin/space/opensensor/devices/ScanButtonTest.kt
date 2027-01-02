package space.opensensor.devices

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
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
import space.opensensor.permissions.AccessKind
import space.opensensor.permissions.RuntimeAccess
import space.opensensor.settings.DetailLevel
import space.opensensor.uitest.Phone
import space.opensensor.uitest.PhonePage
import space.opensensor.uitest.SidePhones
import space.opensensor.uitest.SmallPhones
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Scan floats over the list and takes no more than its own place, and the end of the list scrolls clear of it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScanButtonTest {
    private val rows = (1..9).map { DeviceRow("AA:BB:CC:DD:EE:0$it", "OS-$it", null, rssi = null, bonded = true, known = true, wifi = null, lastSeenMs = null, archive = null) }

    private fun page(phone: Phone, known: Int, onAction: (DevicesAction) -> Unit = {}) = PhonePage(phone) {
        OpenSensorTheme {
            MyDevicesScreen(
                state = DevicesUiState(list = DeviceList(known = rows.take(known), knownCount = known)),
                level = DetailLevel.SIMPLE,
                bluetooth = RuntimeAccess(AccessKind.BLUETOOTH),
                platform = DevicesPlatform(collectInBackground = true),
                onAction = onAction,
            )
        }
    }

    private fun PhonePage.scan(): Rect = tagged(SCAN_BUTTON_TAG).boundsInRoot

    private fun PhonePage.list(): SemanticsNode = nodes().single { it.config.contains(SemanticsActions.ScrollToIndex) }

    @Test
    fun theListGoesOnBesideTheButton() {
        for (phone in SmallPhones) {
            page(phone, known = 9).use { page ->
                val scan = page.scan()
                assertEquals(page.height.toFloat(), page.list().boundsInRoot.bottom, "$phone, the list ends above Scan at $scan")
                assertTrue(scan.width < page.width * 0.75f, "$phone, Scan is ${scan.width} px wide")
                val free = if (phone.arabic) page.width - scan.right else scan.left
                assertTrue(free > page.width / 4f, "$phone, only $free px beside Scan")
            }
        }
    }

    @Test
    fun aTapBesideTheButtonReachesTheSensorThere() {
        for (phone in SmallPhones) {
            val actions = mutableListOf<DevicesAction>()
            page(phone, known = 9) { actions += it }.use { page ->
                actions.clear()
                val scan = page.scan()
                // Somewhere on the way down a card stands beside the button, whatever the text size.
                val x = if (phone.arabic) page.width - 60f else 60f
                do page.tap(Offset(x, scan.center.y)) while (actions.isEmpty() && page.scroll(page.height / 8f))
                assertTrue(actions.firstOrNull() is DevicesAction.Open, "$phone, a tap beside Scan gave $actions")
            }
        }
    }

    @Test
    fun theEndOfTheListScrollsClearOfTheButton() {
        for (phone in SmallPhones) {
            page(phone, known = 9).use { page ->
                page.scrollToEnd()
                val scan = page.scan()
                val last = page.nodes(merged = true).filter { it.config.getOrNull(SemanticsProperties.Role) != null && it.boundsInRoot != scan && it.positionInRoot.y > 200 }
                    .maxBy { it.boundsInRoot.bottom }
                assertTrue(last.boundsInRoot.height > 0 && last.boundsInRoot.bottom <= scan.top, "$phone, the last entry ${last.boundsInRoot} is under Scan $scan")
            }
        }
    }

    /** The cards stand in the middle there, 688 dp wide, and lose no word. */
    @Test
    fun aPhoneOnItsSideKeepsTheCardsInTheMiddleAndEveryWordWhole() {
        for (phone in SidePhones) {
            page(phone, known = 3).use { page ->
                assertEquals(emptySet<String>(), page.cutTextsOfThePage(), "$phone")
                val card = page.nodes(merged = true).first { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "OS-3" } }
                assertEquals(688 * 2, card.size.width, "$phone")
                assertEquals((page.width - card.size.width) / 2f, card.positionInRoot.x, "$phone")
            }
        }
    }
}
