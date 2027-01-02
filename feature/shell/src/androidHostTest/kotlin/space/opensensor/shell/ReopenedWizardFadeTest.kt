package space.opensensor.shell

import android.os.Looper
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.storage.DatabaseGate
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertTrue

private class FadingWizard : ViewModel()

/** [ReopenedWizardTest] with the change of pages as Android draws it, where the page before fades for 0.7 seconds. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ReopenedWizardFadeTest {
    private val drawn = mutableListOf<FadingWizard>()

    private fun pass(ms: Long) = repeat((ms / FRAME_MS).toInt()) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(FRAME_MS)) }

    @Test
    fun aWizardOpenedWhileTheLastOneFadesOutIsANewOne() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(FRAME_MS))
        Settings.Global.putFloat(RuntimeEnvironment.getApplication().contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        lateinit var nav: TabNavigator
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        activity.get().setContent {
            OpenSensorTheme {
                AppShell(
                    database = DatabaseGate(open = {}, context = Dispatchers.Unconfined),
                    startTab = TopTab.MY_DEVICES,
                    entries = {
                        nav = it
                        entry<DiscoverKey> { Text("the map") }
                        entry<ScanKey> { Text("the sensors") }
                        entry<SettingsKey> { Text("the settings") }
                        entry<SetupKey> {
                            val wizard = viewModel { FadingWizard() }
                            DisposableEffect(wizard) {
                                drawn += wizard
                                onDispose { drawn -= wizard }
                            }
                        }
                    },
                )
            }
        }
        pass(SETTLED_MS)
        for (gap in listOf(0L, 160L, 480L)) {
            nav.openSetup(ScanKey)
            pass(SETTLED_MS)
            val left = drawn.single()
            nav.pop()
            pass(gap)
            assertTrue(left in drawn, "the page before is gone after $gap ms, so this proves nothing")
            nav.openSetup(ScanKey)
            pass(SETTLED_MS)
            assertNotSame(left, drawn.single(), "the page opened $gap ms after Back is the one that was left")
            nav.pop()
            pass(SETTLED_MS)
            assertEquals(ScanKey, nav.top)
            assertTrue(drawn.isEmpty(), "no wizard stays behind")
        }
        activity.pause().stop().destroy()
    }

    private companion object {
        const val FRAME_MS = 16L

        /** Longer than any change of pages. */
        const val SETTLED_MS = 2_000L
    }
}
