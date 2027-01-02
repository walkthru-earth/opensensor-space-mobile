package space.opensensor.ui.setup

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import space.opensensor.data.sync.SetupPlan
import space.opensensor.setup.SetupCandidate
import space.opensensor.setup.SetupUiState

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class SetupStartTest {
    private val byHand = SetupStart(resume = null, pick = null, pickName = null, offer = false)
    private val byItself = SetupStart(resume = null, pick = "A", pickName = "OS-1", offer = true)

    @Test
    fun `a wizard that had paired a sensor takes it up again`() {
        val resumed = SetupStart(resume = "B", pick = null, pickName = null, offer = false)
        assertEquals(resumed, byHand.restored(paired = "B", walking = false))
        assertEquals("the offer is over, so closing dismisses nothing", resumed, byItself.restored(paired = "B", walking = false))
        assertEquals("it goes on with the steps left", resumed.copy(goesOn = true), byHand.restored(paired = "B", walking = true))
    }

    @Test
    fun `a page that opened by itself and was never used stays closed`() {
        assertNull(byItself.restored(paired = null, walking = false))
        assertEquals(byHand, byHand.restored(paired = null, walking = false))
    }

    @Test
    fun `how far the wizard came is there after Android ended the app`() {
        val paired = SetupUiState(selected = SetupCandidate("B", "OS-2", added = false), paired = true)
        var (run, saved) = shown(byHand, process = "1", saved = null) { it.note(SetupUiState()) }
        assertEquals(byHand, run.start)
        assertEquals("nothing was paired", byHand, shown(byHand, "2", saved).first.start)

        saved = shown(byHand, "1", saved = null) { it.note(paired) }.second
        assertEquals(byHand.copy(resume = "B"), shown(byHand, "2", saved).first.start)

        saved = shown(byHand, "1", saved = null) {
            it.note(paired)
            it.note(paired.copy(plan = SetupPlan(emptyList(), version = null)))
        }.second
        assertEquals("the same process keeps its wizard", byHand, shown(byHand, "1", saved).first.start)
        val (second, savedAgain) = shown(byHand, "2", saved) { it.note(paired) }
        assertEquals(byHand.copy(resume = "B", goesOn = true), second.start)
        assertEquals("also when it ends before page 1 is read again", second.start, shown(byHand, "3", savedAgain).first.start)
    }

    /** Draws the run of [asked] in [process] over what an earlier one [saved], and returns it with what Android would save. */
    private fun shown(asked: SetupStart, process: String, saved: Map<String, List<Any?>>?, use: (SetupRun) -> Unit = {}): Pair<SetupRun, Map<String, List<Any?>>> {
        val registry = SaveableStateRegistry(saved) { true }
        lateinit var run: SetupRun
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        activity.get().setContent {
            CompositionLocalProvider(LocalSaveableStateRegistry provides registry) { run = rememberSetupRun(asked, process) }
        }
        shadowOf(Looper.getMainLooper()).idle()
        use(run)
        val kept = registry.performSave()
        activity.pause().stop().destroy()
        return run to kept
    }
}
