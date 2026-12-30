package space.opensensor.device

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
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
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
import space.opensensor.data.ble.ConfigSnapshot
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.history.OpenSensorFooter
import space.opensensor.data.protocol.DeviceConfig
import space.opensensor.data.protocol.S3Flavor
import space.opensensor.data.protocol.S3Style
import space.opensensor.data.protocol.S3Target
import space.opensensor.data.protocol.UploadKind
import space.opensensor.data.protocol.UploadTarget
import space.opensensor.data.protocol.WifiConfig
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.model.ThingSite
import space.opensensor.settings.DetailLevel
import space.opensensor.stac.CollectionPreview
import space.opensensor.stac.ThingOwner
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A network name and the summary file keep their order on an Arabic page. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "ar-rEG-w411dp-h2000dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ArabicCodesTest {
    /** The test activity has Arabic words but not their direction, which the app sets from its manifest. */
    @Composable
    private fun ArabicPage(content: @Composable () -> Unit) =
        OpenSensorTheme { CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl, content = content) }

    private fun root(view: View): RootForTest? =
        view as? RootForTest ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { root(group.getChildAt(it)) } }

    /** The layout of every text of [content] on an Arabic phone. */
    private fun layouts(tap: Boolean = false, content: @Composable () -> Unit): List<TextLayoutResult> {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent { ArabicPage { content() } }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        if (tap) {
            checkNotNull(root(activity.window.decorView)).semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
                .last { it.config.contains(SemanticsActions.OnClick) && it.config.contains(SemanticsProperties.Text) }.config[SemanticsActions.OnClick].action?.invoke()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        }
        val out = mutableListOf<TextLayoutResult>()
        checkNotNull(root(activity.window.decorView)).semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
            .forEach { it.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(out) }
        return out
    }

    private val TextLayoutResult.text get() = layoutInput.text.text

    /**
     * How often a text with [code] in it stands on the page with marks that keep its order (`UnitDirectionTest`). Such a
     * text reads plain, which hides its layout, and a text without marks shows its layout.
     */
    private fun SemanticsOwner.marked(code: String): Int = getAllSemanticsNodes(mergingEnabled = false).count { node ->
        node.config.getOrNull(SemanticsProperties.Text)?.any { code in it.text } == true && !node.config.contains(SemanticsActions.GetTextLayoutResult)
    }

    private fun wifi(ssid: String) = DeviceConfigUiState(
        DeviceConfigSnapshot(
            address = "AA",
            connection = ConnectionState.Ready(247),
            config = ConfigSnapshot(DeviceConfig(wifi = WifiConfig(on = 1, ssid = ssid, state = "connected")), rebootRequired = false, rawJson = "", atEpochMs = 1),
        ),
        level = DetailLevel.DETAILED,
    )

    @Test
    fun aNetworkNameKeepsItsOwnOrder() {
        for (ssid in listOf("5 GHz-Lab 2", "12:AB:34", "\u0628\u064a\u062a-\u0633\u0645\u0627")) {
            val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
            activity.setContent { ArabicPage { WifiCard(wifi(ssid), onToggleWifi = {}, onScan = {}, onClearScan = {}, onJoin = {}) } }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
            assertEquals(2, checkNotNull(root(activity.window.decorView)).semanticsOwner.marked(ssid), "the state line and the network line of $ssid")
        }
    }

    @Test
    fun theSummaryFileKeepsItsIndents() {
        val target = UploadTarget(
            kind = UploadKind.S3,
            s3 = S3Target(flavor = S3Flavor.AWS, region = "eu-central-1", bucket = "osu-air", style = S3Style.VIRTUAL),
            endpoint = "",
            prefix = "dev",
        )
        val site = ThingSite(title = "Osu roof", provider = "Osu school", url = "https://example.org/osu", description = "Air on the roof.")
        val preview = CollectionPreview.of(checkNotNull(ThingOwner.of(site, target)), "3f2b9c1e-6a7d-4e58-9b1c-2d4f6a8e0c13", OpenSensorFooter.Mobility.FIXED)
        val json = layouts(tap = true) { PublishPreviewPanel(preview) }.single { it.text.startsWith("{") }
        val first = json.text.indexOf('"')
        assertEquals(0f, json.getBoundingBox(0).left)
        assertTrue(json.getBoundingBox(first).left > 0f, "the first key is indented")
    }
}
