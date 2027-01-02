package space.opensensor.debug

import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsActions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.uitest.PhonePage
import space.opensensor.uitest.SmallPhones

/** The raw command field is the last thing on the page, so it lies under the keyboard unless the page ends above that. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RawFieldKeyboardTest {
    @Test
    fun theFieldInUseStaysAboveTheKeyboard() {
        for (phone in SmallPhones) {
            PhonePage(phone) {
                val controller = remember { DebugController(CoroutineScope(Dispatchers.Unconfined), FakeSource()) }
                OpenSensorTheme { DebugScreen(controller, "AA:BB:CC:DD:EE:01", developer = true, onBack = {}) }
            }.use { page ->
                page.scrollToEnd()
                page.assertFieldAboveKeyboard(page.nodes().single { it.config.contains(SemanticsActions.SetText) })
            }
        }
    }
}
