package space.opensensor.shell

import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.storage.DatabaseGate
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What a page keeps while its entry is on the stack. A wizard that was left is [closed] for good. */
private class Wizard : ViewModel() {
    var closed = false
}

/**
 * Add sensor opened again while the page before it still fades out. That page is closed, so the new one needs
 * a wizard of its own. Otherwise its search finds nothing and its arrow does nothing.
 */
@OptIn(ExperimentalTestApi::class)
class ReopenedWizardTest {
    private val made = mutableListOf<Wizard>()
    private val drawn = mutableListOf<Wizard>()

    private suspend fun ComposeUiTest.show(): TabNavigator {
        lateinit var nav: TabNavigator
        mainClock.autoAdvance = false
        setContent {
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
                            val wizard = viewModel { Wizard().also(made::add) }
                            DisposableEffect(wizard) {
                                drawn += wizard
                                onDispose { drawn -= wizard }
                            }
                        }
                    },
                )
            }
        }
        awaitContent()
        mainClock.advanceTimeBy(SETTLED_MS)
        return nav
    }

    private fun reopensAlive(pick: String?) = renderTests {
        for (gap in listOf(0L, 150L, 300L)) {
            made.clear()
            drawn.clear()
            render {
                val nav = show()
                nav.openSetup(ScanKey, pick = pick)
                mainClock.advanceTimeBy(SETTLED_MS)
                val first = made.single()

                first.closed = true
                nav.pop()
                // An iPhone still slides the page before away after the longer gaps, a browser has removed it by then.
                mainClock.advanceTimeBy(gap)
                nav.openSetup(ScanKey, pick = pick)
                mainClock.advanceTimeBy(SETTLED_MS)

                assertEquals(1, drawn.size, "after $gap ms")
                assertFalse(drawn.single().closed, "the page opened $gap ms after Back is a closed one")
                nav.pop()
                mainClock.advanceTimeBy(SETTLED_MS)
                assertEquals(ScanKey, nav.top)
                assertTrue(drawn.isEmpty(), "no wizard stays behind")
            }
        }
    }

    @Test
    fun addSensorTappedAgainRightAfterBackIsANewPage() = reopensAlive(pick = null)

    @Test
    fun theSameNewSensorTappedAgainRightAfterBackIsANewPage() = reopensAlive(pick = "AA:BB")

    private companion object {
        /** Longer than any change of pages. */
        const val SETTLED_MS = 3_000L
    }
}
