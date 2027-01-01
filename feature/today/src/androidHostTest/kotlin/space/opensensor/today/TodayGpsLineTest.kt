package space.opensensor.today

import android.os.Looper
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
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
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.protocol.DeviceConfig
import space.opensensor.data.sync.GpsSight
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.units.UnitFormatter
import space.opensensor.units.UnitSystem
import java.time.Duration
import kotlin.test.assertEquals

/** What the GPS line above the cards of Today says, and for which sensor it adds what to do. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-rUS-w411dp-h2000dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TodayGpsLineTest {
    init {
        installAir()
    }

    private val minute = 60_000L
    private val now = System.currentTimeMillis()

    /** The sight after reads of a position (true) or none, each so many minutes ago, on a board that started an hour ago. */
    private fun sight(mobility: String, vararg reads: Pair<Int, Boolean>): GpsSight? = reads.fold(null as GpsSight?) { before, (minutesAgo, found) ->
        val cell = if (found) "8828308281fffff" else ""
        val page = DeviceConfig.parse("""{"location":{"gnss_cell":"$cell"},"thing":{"mobility":"$mobility"}}""")
        GpsSight.next(before, page, now - minutesAgo * minute, now - 60 * minute)
    }

    private fun lines(gps: GpsSight?): List<String> {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        activity.get().setContent {
            OpenSensorTheme {
                TodayContent(
                    TodayUiState(TodaySnapshot(connection = ConnectionState.Ready(247)), gps = gps),
                    units = UnitFormatter(UnitSystem.METRIC),
                    onAction = {},
                    onRequestFlush = {},
                )
            }
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        val view = activity.get().findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ComposeView
        val texts = (view.getChildAt(0) as RootForTest).semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
            .flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text.replace('\u00A0', ' ') } }
        view.disposeComposition()
        activity.pause().stop().destroy()
        shadowOf(Looper.getMainLooper()).idle()
        return texts.filter { "GPS" in it || "antenna" in it }
    }

    private val hint = "Put the antenna up and give it open sky. The first position can take up to 15 minutes."

    @Test
    fun theLineSaysWhetherThereIsAPositionAndHowOldItIs() {
        assertEquals(listOf("GPS position found, 1 min ago"), lines(sight("moving", 1 to true)))
        assertEquals(listOf("Last GPS position 40 min ago"), lines(sight("moving", 40 to true)), "a long sync stopped the reads")
        assertEquals(listOf("GPS searching, last position 5 min ago"), lines(sight("moving", 5 to true, 1 to false)))
        assertEquals(emptyList(), lines(null), "no receiver")
    }

    @Test
    fun aMovingSensorWithNoPositionForLongIsToldWhatToDoAndAFixedOneIsNot() {
        assertEquals(listOf("GPS has no position", hint), lines(sight("moving", 1 to false)))
        assertEquals(listOf("GPS has no position, last one 20 min ago", hint), lines(sight("moving", 20 to true, 1 to false)))
        assertEquals(listOf("GPS has no position"), lines(sight("fixed", 1 to false)))
    }
}
