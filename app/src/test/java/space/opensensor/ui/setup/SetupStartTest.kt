package space.opensensor.ui.setup

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import org.junit.Assert.assertEquals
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
    private val tapped = SetupStart(resume = null, pick = "B", pickName = "OS-2")
    private val resumed = SetupStart(resume = "B", pick = null, pickName = null)

    @Test
    fun `a wizard that had paired a sensor takes it up again`() {
        assertEquals(resumed, tapped.restored(paired = "B", walking = false))
        assertEquals("it goes on with the steps left", resumed.copy(goesOn = true), tapped.restored(paired = "B", walking = true))
        assertEquals("one that had not starts the same way", tapped, tapped.restored(paired = null, walking = false))
    }

    @Test
    fun `how far the wizard came is there after Android ended the app`() {
        val paired = SetupUiState(selected = SetupCandidate("B", "OS-2"), paired = true)
        var (run, saved) = shown(tapped, process = "1", saved = null) { it.note(SetupUiState()) }
        assertEquals(tapped, run.start)
        assertEquals("nothing was paired", tapped, shown(tapped, "2", saved).first.start)

        saved = shown(tapped, "1", saved = null) { it.note(paired) }.second
        assertEquals(resumed, shown(tapped, "2", saved).first.start)

        saved = shown(tapped, "1", saved = null) {
            it.note(paired)
            it.note(paired.copy(plan = SetupPlan(emptyList(), version = null)))
        }.second
        assertEquals("the same process keeps its wizard", tapped, shown(tapped, "1", saved).first.start)
        val (second, savedAgain) = shown(tapped, "2", saved) { it.note(paired) }
        assertEquals(resumed.copy(goesOn = true), second.start)
        assertEquals("also when it ends before page 1 is read again", second.start, shown(tapped, "3", savedAgain).first.start)
    }

    @Test
    fun `a name that was typed on the last page is there after Android ended the app`() {
        val walking = SetupUiState(selected = SetupCandidate("B", "OS-2"), paired = true, plan = SetupPlan(emptyList(), version = null))
        val typed = resumed.copy(goesOn = true, typed = "Kitchen")
        val (first, saved) = shown(tapped, "1", saved = null) { it.note(walking.copy(nickname = "Kitchen", named = true)) }
        assertEquals(tapped, first.start)
        val (second, savedAgain) = shown(tapped, "2", saved) { it.note(walking) }
        assertEquals(typed, second.start)
        assertEquals("also when it ends again", typed, shown(tapped, "3", savedAgain).first.start)
        val (_, read) = shown(tapped, "1", saved = null) { it.note(walking.copy(nickname = "Kitchen")) }
        assertEquals("a name that was only read is not typed", typed.copy(typed = null), shown(tapped, "2", read).first.start)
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
