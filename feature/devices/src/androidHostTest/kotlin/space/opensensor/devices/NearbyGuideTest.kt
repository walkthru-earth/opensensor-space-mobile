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
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Why no sensor is near. My devices tells a missing permission, a radio that is off, a search without a result and an open link apart. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NearbyGuideTest {
    private var granted = true
    private var radioOn = true
    private val asked = mutableListOf<String>()

    private val saved = DeviceList(
        known = listOf(DeviceRow("AA:BB:CC:DD:EE:01", "Balcony", thing = null, rssi = null, bonded = true, known = true, wifi = null, lastSeenMs = null, archive = null)),
        knownCount = 1,
    )

    private var settle: (Long) -> Unit = {}

    private fun page(state: DevicesUiState, platform: DevicesPlatform = DevicesPlatform(collectInBackground = true), check: (nodes: () -> List<SemanticsNode>) -> Unit) = page({ state }, platform, check)

    private fun page(state: () -> DevicesUiState, platform: DevicesPlatform = DevicesPlatform(collectInBackground = true), check: (nodes: () -> List<SemanticsNode>) -> Unit) {
        val access = RuntimeAccess(AccessKind.BLUETOOTH)
        access.bind(
            AccessHooks.rationaleBased(
                granted = { granted },
                rationaleDue = { false },
                requestPermission = { asked += "permission" },
                openSettings = {},
                radioOn = { radioOn },
                requestTurnOn = { asked += "radio" },
            ),
        )
        PhonePage(Phone(width = 360, height = 900)) { OpenSensorTheme { MyDevicesScreen(state(), DetailLevel.SIMPLE, access, platform, onAction = {}) } }.use { page ->
            settle = page::settle
            check { page.nodes(merged = true) }
        }
    }

    private fun List<SemanticsNode>.texts() = flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }

    private fun List<SemanticsNode>.tap(words: String) {
        single { node -> node.config.contains(SemanticsActions.OnClick) && node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == words } }
            .config[SemanticsActions.OnClick].action?.invoke()
        settle(500)
    }

    @Test
    fun withoutThePermissionItSaysSoAndAsksFromTheButton() {
        granted = false
        page(DevicesUiState(list = saved)) { nodes ->
            assertTrue("Bluetooth is not allowed yet" in nodes().texts())
            assertFalse("Nothing nearby yet" in nodes().texts())
            assertEquals(emptyList(), asked, "nothing is asked before the tap")
            nodes().tap("Allow Bluetooth")
            assertEquals(listOf("permission"), asked)
        }
    }

    @Test
    fun withTheRadioOffItSaysSoOnceAndTurnsItOnFromTheButton() {
        radioOn = false
        page(DevicesUiState(list = saved, scanProblem = ScanProblem.BLUETOOTH_OFF)) { nodes ->
            assertEquals(1, nodes().texts().count { it.startsWith("Bluetooth is off") })
            nodes().tap("Turn on Bluetooth")
            assertEquals(listOf("radio"), asked)
        }
    }

    @Test
    fun aPhoneThatCannotTurnItOnSaysWhereToDoIt() {
        radioOn = false
        page(DevicesUiState(list = saved), DevicesPlatform(collectInBackground = false, turnsBluetoothOn = false)) { nodes ->
            assertTrue("Open the Control Center and tap the Bluetooth sign." in nodes().texts())
            assertFalse("Turn on Bluetooth" in nodes().texts())
        }
    }

    @Test
    fun nothingIsNearbyOnlyAfterTheAppHasLooked() {
        fun guide(looked: Boolean, scanning: Boolean = true) = nearbyGuide(DevicesUiState(list = saved, scanning = scanning), granted = true, radioOn = true, looked = looked)
        assertEquals(NearbyGuide.LOOKING, guide(looked = false))
        assertEquals(NearbyGuide.NOTHING, guide(looked = true))
        assertEquals(NearbyGuide.ENDED, guide(looked = true, scanning = false))
    }

    @Test
    fun aSearchThatEndedSaysHowToStartTheNextOne() {
        var state by mutableStateOf(DevicesUiState(list = saved, scanning = true))
        page({ state }) { nodes ->
            val next = "Switch the sensor on, hold this phone close to it and tap Scan."
            assertFalse(next in nodes().texts())
            state = state.copy(scanning = false)
            settle(500)
            assertTrue(next in nodes().texts())
            assertTrue("Scan" in nodes().texts())
        }
    }

    /** What the screen knows first and after a while, for scans that start and end as [scans] says. */
    private fun looked(lookMs: Long, vararg scans: Boolean): List<Boolean> {
        var scanning by mutableStateOf(scans.first())
        var looked = false
        return PhonePage(Phone()) { looked = rememberLooked(scanning, lookMs) }.use { page ->
            scans.map {
                scanning = it
                // The wait of the app runs on the real clock.
                repeat(4) {
                    Thread.sleep(50)
                    page.settle()
                }
                looked
            }
        }
    }

    @Test
    fun aScanHasLookedAfterItsTimeOrWhenItEnds() {
        assertEquals(listOf(true), looked(lookMs = 20, true))
        assertEquals(listOf(false, false, true), looked(lookMs = 60_000, false, true, false))
    }

    private val near = saved.known.single().copy(rssi = -50)
    private val stranger = near.copy(id = "AA:BB:CC:DD:EE:02", name = "Attic", known = false)

    private fun guide(list: DeviceList, granted: Boolean = true, radioOn: Boolean = true, looked: Boolean = true, scanning: Boolean = false) =
        nearbyGuide(DevicesUiState(list = list, scanning = scanning), granted, radioOn, looked)

    @Test
    fun aSensorOfThisPhoneDoesNotSilenceTheSearchForANewOne() {
        val link = ActiveLink("AA:BB:CC:DD:EE:01", "Balcony", LinkPhase.CONNECTED)
        for (list in listOf(saved.copy(active = listOf(link)), saved.copy(known = emptyList(), nearby = listOf(near)))) {
            assertEquals(NearbyGuide.NO_NEW, guide(list))
            assertNull(guide(list, scanning = true), "the search is still on")
            assertNull(guide(list, looked = false))
            assertEquals(NearbyGuide.BLUETOOTH_OFF, guide(list, radioOn = false))
            assertEquals(NearbyGuide.NOT_ALLOWED, guide(list, granted = false))
        }
        assertEquals(NearbyGuide.ENDED, guide(saved.copy(active = listOf(link.copy(phase = LinkPhase.FAILED)))))
    }

    @Test
    fun whoAddsASecondSensorReadsWhatToDo() {
        var state by mutableStateOf(DevicesUiState(list = saved.copy(known = emptyList(), nearby = listOf(near)), scanning = true))
        page({ state }) { nodes ->
            state = state.copy(scanning = false)
            settle(500)
            assertTrue("No new sensor nearby. To add one, switch it on, hold this phone close to it and tap Scan." in nodes().texts())
            assertFalse("Nothing nearby yet" in nodes().texts())
        }
    }

    @Test
    fun rowsOfAnEarlierScanDoNotHideThatBluetoothIsOff() {
        val list = saved.copy(nearby = listOf(stranger))
        assertNull(guide(list))
        assertEquals(NearbyGuide.BLUETOOTH_OFF, guide(list, radioOn = false))
        assertEquals(NearbyGuide.NOT_ALLOWED, guide(list, granted = false))
    }

    @Test
    fun aFailedScanIsNotAnEmptyOne() =
        assertNull(nearbyGuide(DevicesUiState(list = saved, scanProblem = ScanProblem.FAILED), granted = true, radioOn = true, looked = true))

    @Test
    fun aFirstRunHasTheSameFourCasesAndSearchesAtOnce() {
        fun guide(granted: Boolean = true, radioOn: Boolean = true, looked: Boolean = false) = nearbyGuide(DevicesUiState(), granted, radioOn, looked)
        assertEquals(NearbyGuide.NOT_ALLOWED, guide(granted = false))
        assertEquals(NearbyGuide.BLUETOOTH_OFF, guide(radioOn = false))
        assertEquals(NearbyGuide.LOOKING, guide())
        assertEquals(NearbyGuide.ENDED, guide(looked = true))
    }
}
