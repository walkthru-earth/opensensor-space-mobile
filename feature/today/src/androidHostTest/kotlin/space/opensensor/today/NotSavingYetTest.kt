package space.opensensor.today

import androidx.compose.ui.semantics.SemanticsActions
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import space.opensensor.data.protocol.StatusNotice
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.uitest.PhonePage
import space.opensensor.uitest.SmallPhones
import kotlin.test.assertEquals

/** A sensor that waits for its setup says so on its page, with the button that goes on with it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NotSavingYetTest {
    @Test
    fun theNoticeHasItsButtonWholeOnEachSmallPhone() {
        for (phone in SmallPhones) {
            var taps = 0
            PhonePage(phone) {
                OpenSensorTheme { NoticeBanner(StatusNotice.SETUP_NEEDED, onFinishSetup = { taps++ }) }
            }.use { page ->
                page.settle()
                val button = page.nodes(merged = true).single { it.config.contains(SemanticsActions.OnClick) }
                page.assertSeen(button)
                assertEquals(emptyList(), page.cutTexts())
                page.tap(button.boundsInRoot.center)
                page.settle()
                assertEquals(1, taps)
            }
        }
    }

    @Test
    fun anotherFaultHasNoButton() {
        PhonePage(SmallPhones.first()) {
            OpenSensorTheme { NoticeBanner(StatusNotice.BATTERY_LOW, onFinishSetup = {}) }
        }.use { page ->
            page.settle()
            assertEquals(0, page.nodes(merged = true).count { it.config.contains(SemanticsActions.OnClick) })
        }
    }
}
