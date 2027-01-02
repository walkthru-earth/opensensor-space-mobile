package space.opensensor.device

import android.content.ClipboardManager
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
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
import space.opensensor.data.history.OpenSensorFooter
import space.opensensor.data.protocol.S3Flavor
import space.opensensor.data.protocol.S3Style
import space.opensensor.data.protocol.S3Target
import space.opensensor.data.protocol.UploadKind
import space.opensensor.data.protocol.UploadTarget
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.model.ThingSite
import space.opensensor.stac.CollectionPreview
import space.opensensor.stac.ThingOwner
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The hint copies the address the form asks for and opens the form, and does neither by itself. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RegistryHintTest {
    private val address = "https://osu-air.s3.eu-central-1.amazonaws.com/dev/thing=3f2b9c1e-6a7d-4e58-9b1c-2d4f6a8e0c13/collection.json"

    private val target = UploadTarget(
        kind = UploadKind.S3,
        s3 = S3Target(flavor = S3Flavor.AWS, region = "eu-central-1", bucket = "osu-air", style = S3Style.VIRTUAL),
        endpoint = "",
        prefix = "dev",
    )
    private val site = ThingSite(title = "Osu roof air", provider = "Osu school", url = "https://example.org/osu", description = "Air on the school roof.")

    private fun ComponentActivity.nodes(): List<SemanticsNode> = checkNotNull(composeRoot(window.decorView)).semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)

    private fun ComponentActivity.tap(words: String) {
        val button = nodes().single { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == words } && SemanticsActions.OnClick in node.config }
        button.config[SemanticsActions.OnClick].action?.invoke()
        settleFrames(200)
    }

    private fun on(address: String?, check: (ComponentActivity) -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val preview = CollectionPreview.of(assertNotNull(ThingOwner.of(site, target)), null, OpenSensorFooter.Mobility.FIXED)
            controller.get().showWithOwnFrames { OpenSensorTheme { Column(Modifier.verticalScroll(rememberScrollState())) { PublishPreviewPanel(preview, registryAddress = address) } } }
            settleFrames()
            check(controller.get())
        } finally {
            controller.pause().stop().destroy()
            settleFrames()
        }
    }

    private fun copiesAndOpens(copy: String, open: String) = on(address) { activity ->
        val clipboard = activity.getSystemService(ClipboardManager::class.java)
        assertNull(clipboard.primaryClip)
        assertNull(shadowOf(activity).nextStartedActivity)
        activity.tap(copy)
        assertEquals(address, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        activity.tap(open)
        val opened = assertNotNull(shadowOf(activity).nextStartedActivity)
        assertEquals(Intent.ACTION_VIEW, opened.action)
        assertEquals(REGISTRY_FORM, opened.dataString)
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun inEnglish() = copiesAndOpens("Copy the address", "Open the form")

    @Test
    @Config(qualifiers = "ar-rEG-w320dp-h568dp-xhdpi", fontScale = 2f)
    fun inArabicWithLargeTextOnASmallPhone() = copiesAndOpens("نسخ العنوان", "فتح الاستمارة")

    @Test
    fun withoutAnAddressNothingIsSaid() = on(null) { activity ->
        assertEquals(0, activity.nodes().count { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "Open the form" } })
    }
}
