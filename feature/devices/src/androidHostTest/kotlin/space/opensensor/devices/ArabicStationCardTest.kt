package space.opensensor.devices

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import space.opensensor.data.history.LatestDay
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.designsystem.nowEpochMillis
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics
import space.opensensor.settings.DetailLevel
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The archive line of a station card in Arabic, as the screen joins it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "ar-rEG-w411dp-h2000dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ArabicStationCardTest {
    /** The test activity has Arabic words but not their direction, which the app sets from its manifest. */
    @Composable
    private fun ArabicPage(content: @Composable () -> Unit) =
        OpenSensorTheme { CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl, content = content) }

    private fun root(view: View): RootForTest? =
        view as? RootForTest ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { root(group.getChildAt(it)) } }

    /** The layout of every text of [content] on an Arabic phone. */
    private fun layouts(content: @Composable () -> Unit): List<TextLayoutResult> {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent { ArabicPage { content() } }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        val out = mutableListOf<TextLayoutResult>()
        checkNotNull(root(activity.window.decorView)).semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
            .forEach { it.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(out) }
        return out
    }

    private val TextLayoutResult.text get() = layoutInput.text.text

    @Test
    fun theLineUsesTheArabicComma() {
        AirFamily.install()
        // The age ticks from the system clock, so the sync sits three and a half hours back and reads as 3 on any day.
        val syncedMs = nowEpochMillis() - 3 * 3_600_000L - 1_800_000L
        val glance = ArchiveGlance(files = 7, lastSyncedMs = syncedMs, lastDataUtcNs = 1L, lastDay = LatestDay(86_400, 12.34f, 1f, AirMetrics.PM25_CORRECTED))
        val row = DeviceRow("AA:BB:CC:DD:EE:01", "Balcony", null, rssi = null, bonded = true, known = true, wifi = null, lastSeenMs = null, archive = glance)
        val line = layouts { OwnSensorCard(row, DetailLevel.DETAILED, onClick = {}) }.map { it.text }.single { "12.3" in it }
        assertTrue(line.count { it == '،' } >= 3, line)
        assertFalse(',' in line, line)
        assertEquals(1, line.split("7").size - 1, line)
        assertTrue("متوسط 2 يناير" in line, "the number of a day says that it is an average: $line")
    }
}
