package space.opensensor.devices

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.permissions.AccessHooks
import space.opensensor.permissions.AccessKind
import space.opensensor.permissions.RuntimeAccess
import space.opensensor.settings.DetailLevel
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Why no sensor is near. My devices tells a missing permission, a radio that is off, a search without a result and an open link apart. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-rUS-w360dp-h900dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NearbyGuideTest {
    private var granted = true
    private var radioOn = true
    private val asked = mutableListOf<String>()

    private val saved = DeviceList(
        known = listOf(DeviceRow("AA:BB:CC:DD:EE:01", "Balcony", thing = null, rssi = null, bonded = true, known = true, wifi = null, lastSeenMs = null, archive = null)),
        knownCount = 1,
    )

    private fun settle() {
        // A write outside a composition is told to the page here, as Compose stops doing so after the first test of a run.
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
    }

    private fun root(view: View): RootForTest? =
        view as? RootForTest ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { root(group.getChildAt(it)) } }

    private fun page(state: DevicesUiState, platform: DevicesPlatform = DevicesPlatform(collectInBackground = true), check: (nodes: () -> List<SemanticsNode>) -> Unit) {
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
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        activity.get().setContent { OpenSensorTheme { MyDevicesScreen(state, DetailLevel.SIMPLE, access, platform, onAction = {}) } }
        settle()
        check {
            checkNotNull(root(activity.get().window.decorView)).semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
        }
        activity.pause().stop().destroy()
        settle()
    }

    private fun List<SemanticsNode>.texts() = flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }

    private fun List<SemanticsNode>.tap(words: String) {
        single { node -> node.config.contains(SemanticsActions.OnClick) && node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == words } }
            .config[SemanticsActions.OnClick].action?.invoke()
        settle()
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
        fun guide(looked: Boolean) = nearbyGuide(DevicesUiState(list = saved, scanning = true), granted = true, radioOn = true, tapped = false, looked = looked)
        assertEquals(NearbyGuide.LOOKING, guide(looked = false))
        assertEquals(NearbyGuide.NOTHING, guide(looked = true))
    }

    /** What the screen knows first and after a while, for scans that start and end as [scans] says. */
    private fun looked(lookMs: Long, vararg scans: Boolean): List<Boolean> {
        var scanning by mutableStateOf(scans.first())
        var looked = false
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        activity.get().setContent { looked = rememberLooked(scanning, lookMs) }
        return scans.map {
            scanning = it
            // The wait of the app runs on the real clock.
            repeat(4) {
                Thread.sleep(50)
                settle()
            }
            looked
        }.also { activity.pause().stop().destroy() }
    }

    @Test
    fun aScanHasLookedAfterItsTimeOrWhenItEnds() {
        assertEquals(listOf(true), looked(lookMs = 20, true))
        assertEquals(listOf(false, false, true), looked(lookMs = 60_000, false, true, false))
    }

    @Test
    fun aConnectedSensorIsNotCalledAbsent() {
        val link = ActiveLink("AA:BB:CC:DD:EE:01", "Balcony", LinkPhase.CONNECTED)
        fun guide(phase: LinkPhase) = nearbyGuide(DevicesUiState(list = saved.copy(active = listOf(link.copy(phase = phase)))), granted = true, radioOn = true, tapped = false, looked = true)
        assertNull(guide(LinkPhase.CONNECTED))
        assertEquals(NearbyGuide.NOTHING, guide(LinkPhase.FAILED))
    }

    @Test
    fun aFailedScanIsNotAnEmptyOne() =
        assertNull(nearbyGuide(DevicesUiState(list = saved, scanProblem = ScanProblem.FAILED), granted = true, radioOn = true, tapped = true, looked = true))

    @Test
    fun aFirstRunIsWelcomedAndHearsAboutBluetoothAfterItsTap() {
        fun guide(tapped: Boolean) = nearbyGuide(DevicesUiState(), granted = false, radioOn = true, tapped = tapped, looked = false)
        assertEquals(NearbyGuide.WELCOME, guide(tapped = false))
        assertEquals(NearbyGuide.NOT_ALLOWED, guide(tapped = true))
    }
}
