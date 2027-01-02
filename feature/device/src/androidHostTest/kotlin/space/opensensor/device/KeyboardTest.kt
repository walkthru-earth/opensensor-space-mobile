package space.opensensor.device

import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import space.opensensor.data.history.Metrics
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.model.ThingSite
import space.opensensor.settings.DetailLevel
import space.opensensor.uitest.PhonePage
import space.opensensor.uitest.SmallPhones
import kotlin.test.assertTrue

/** The field a person types in stays in sight above the keyboard, on a small phone at any text size. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KeyboardTest {
    private val keyboard = 260

    private fun PhonePage.fields(): List<SemanticsNode> = nodes().filter { it.config.contains(SemanticsActions.SetText) && it.boundsInRoot.height > 0 }

    @Test
    fun theFieldInUseStaysAboveTheKeyboard() {
        Metrics.install(emptyList())
        for (phone in SmallPhones) {
            val source = UploadSource().apply { site = ThingSite(title = "Roof") }
            PhonePage(phone) {
                val controller = remember { DeviceConfigController(CoroutineScope(Dispatchers.Unconfined), source, MutableStateFlow(DetailLevel.SIMPLE), templates = MutableStateFlow(emptyList())) }
                OpenSensorTheme { DeviceConfigScreen(controller, LanAccess(granted = true, requestable = false), onBack = {}, onPlatformAction = {}) }
            }.use { page ->
                val top = (phone.height - keyboard) * 2f

                // Down to a field that the keyboard is going to cover, far enough up that a finger reaches it.
                fun covered() = page.fields().firstOrNull { it.boundsInRoot.center.y > top && it.boundsInRoot.height >= it.size.height / 2 }
                while (covered() == null) assertTrue(page.scroll(40f), "$phone has no field")
                page.assertFieldAboveKeyboard(checkNotNull(covered()), keyboard)
            }
        }
    }
}
