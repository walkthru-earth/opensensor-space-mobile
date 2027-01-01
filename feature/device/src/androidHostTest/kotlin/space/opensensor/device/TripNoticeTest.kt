package space.opensensor.device

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import space.opensensor.data.protocol.S3Flavor
import space.opensensor.data.protocol.S3Target
import space.opensensor.data.protocol.SourceCoopTarget
import space.opensensor.data.protocol.UploadKind
import space.opensensor.data.protocol.UploadTarget
import space.opensensor.designsystem.OpenSensorTheme
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The notice before a moving sensor publishes, on a 360 dp phone. Publishing waits for the tick, *Keep private* never does. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TripNoticeTest {
    private fun root(view: View): RootForTest? =
        view as? RootForTest ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { root(group.getChildAt(it)) } }

    /** Both states are drawn on their own. The way from the tick to the button is in `HostedUploadCardTest`, which has a test clock. */
    private fun publishesOnlyWithTheTick(private: String, publish: String, atTheGateway: List<String>, names: String) {
        val gateway = UploadTarget(kind = UploadKind.S3, s3 = S3Target(S3Flavor.GENERIC, bucket = "walkthru-earth"), endpoint = UploadPreset.HOST_ENDPOINT, hostName = "", hostUrl = "")
        val product = UploadTarget(kind = UploadKind.SOURCE_COOP, sourceCoop = SourceCoopTarget(account = "walkthru-earth"), hostName = "", hostUrl = "")
        for (scale in listOf(1f, 1.5f, 2f)) {
            for (ticked in listOf(false, true)) {
                val case = "ticked $ticked at $scale"
                RuntimeEnvironment.setFontScale(scale)
                val calls = mutableListOf<String>()
                val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
                activity.get().setContent {
                    OpenSensorTheme { TripNotice(DeviceConfigDialog.PublishTrips(if (ticked) gateway else product), ticked, { calls += "tick $it" }, onPublish = { calls += "publish" }, onKeepPrivate = { calls += "private" }) }
                }
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
                val dialog = checkNotNull(root(checkNotNull(ShadowDialog.getLatestDialog().window).decorView))
                val nodes = dialog.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
                val button = { text: String -> nodes.single { node -> node.config.contains(SemanticsActions.OnClick) && node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } } }
                val tick = nodes.single { it.config.contains(SemanticsProperties.ToggleableState) }

                val says = { words: String -> nodes.any { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { words in it.text } } }
                for (words in atTheGateway) assertEquals(ticked, says(words), "$words, $case")
                assertTrue(says(names), case)
                assertFalse(button(private).boundsInRoot.overlaps(button(publish).boundsInRoot), case)
                assertEquals(ToggleableState(ticked), tick.config[SemanticsProperties.ToggleableState], case)
                assertEquals(Role.Checkbox, tick.config[SemanticsProperties.Role])
                assertEquals(!ticked, button(publish).config.contains(SemanticsProperties.Disabled), case)
                assertFalse(button(private).config.contains(SemanticsProperties.Disabled), case)
                tick.config[SemanticsActions.OnClick].action?.invoke()
                button(private).config[SemanticsActions.OnClick].action?.invoke()
                if (ticked) button(publish).config[SemanticsActions.OnClick].action?.invoke()
                assertEquals(listOfNotNull("tick ${!ticked}", "private", "publish".takeIf { ticked }), calls, case)
                activity.pause().stop().destroy()
                shadowOf(Looper.getMainLooper()).idle()
            }
        }
    }

    @Test
    @Config(qualifiers = "en-rUS-w360dp-h760dp-xhdpi")
    fun inEnglish() = publishesOnlyWithTheTick("Keep private", "Publish its trips", listOf("Ask Walkthru.Earth first. Set the sensor to Moving only when", "stops all uploads at the first file without an active yes"), "sensor serial number and deployment ID")

    @Test
    @Config(qualifiers = "ar-rEG-w360dp-h760dp-xhdpi")
    fun inArabic() = publishesOnlyWithTheTick("يفضل خاص", "نشر المشاوير", listOf("لازم الأول تتطلب موافقة", "بيوقّف كل الرفع عند أول ملف"), "والرقم التسلسلي للحساس ومعرّف النشر")

    /** Upload is on before the question and after it, so the words do not promise that the trips stay private. */
    private fun saysThatUploadStaysOn(private: String, leave: String, staysOn: String, unknown: String) {
        val target = UploadTarget(on = true, kind = UploadKind.S3, s3 = S3Target(S3Flavor.GENERIC, bucket = "things"), endpoint = "https://s3.example.org")
        for ((start, on) in listOf(null to false, UploadStart.ON to false, UploadStart.RETRY to true)) {
            val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            activity.get().setContent { OpenSensorTheme { TripNotice(DeviceConfigDialog.PublishTrips(target, start), false, {}, {}, {}) } }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
            val dialog = checkNotNull(root(checkNotNull(ShadowDialog.getLatestDialog().window).decorView))
            val words = dialog.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true).flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
            assertEquals(listOf(!on, on, on), listOf(private in words, leave in words, words.any { staysOn in it }), "$start")
            assertTrue(words.any { unknown in it }, "the app cannot place this target")
            activity.pause().stop().destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    @Config(qualifiers = "en-rUS-w360dp-h760dp-xhdpi")
    fun anotherOfferInEnglish() = saysThatUploadStaysOn("Keep private", "Leave it as it is", "Upload is on for this sensor and stays on", "The app cannot tell where this sensor sends its files")

    @Test
    @Config(qualifiers = "ar-rEG-w360dp-h760dp-xhdpi")
    fun anotherOfferInArabic() = saysThatUploadStaysOn("يفضل خاص", "يفضل زي ما هو", "وهيفضل شغال بعد قفل الرسالة دي", "التطبيق مش قادر يعرف الحساس ده بيبعت ملفاته فين")
}
