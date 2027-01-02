package space.opensensor.shell

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import kotlinx.coroutines.Dispatchers
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.storage.DatabaseGate
import space.opensensor.uitest.settleFrames
import space.opensensor.uitest.showWithOwnFrames
import kotlin.test.assertEquals

/** The first page of an app that Android kept for days. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FirstPageAgainTest {
    private var sensors = 0
    private var reads = 0
    private lateinit var nav: TabNavigator

    private fun settle() = settleFrames()

    private suspend fun hasSensor(): Boolean {
        reads++
        return sensors > 0
    }

    private fun ActivityController<ComponentActivity>.show() = apply {
        get().showWithOwnFrames {
            val home = rememberFirstTab(::hasSensor) ?: return@showWithOwnFrames
            OpenSensorTheme {
                AppShell(
                    database = DatabaseGate(open = {}, context = Dispatchers.Unconfined),
                    home = home,
                    hasSensor = ::hasSensor,
                    entries = {
                        nav = it
                        entry<DiscoverKey> { Text("the map") }
                        entry<ScanKey> { Text("the sensors") }
                        entry<SettingsKey> { Text("the settings") }
                    },
                )
            }
        }
        settle()
    }

    private fun ActivityController<ComponentActivity>.leaveAndReturn() {
        pause().stop()
        settle()
        // Without restart() Robolectric takes the activity for stopped and skips the next stop.
        restart().resume()
        settle()
    }

    private fun app(check: (ActivityController<ComponentActivity>) -> Unit) {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().show()
        check(activity)
        activity.pause().stop().destroy()
    }

    @Test
    fun theFirstSensorIsThereWhenTheAppComesBackToTheMap() = app { activity ->
        assertEquals(TopTab.DISCOVER, nav.tab)
        assertEquals(1, reads, "the start asks once")
        sensors = 1
        settle()
        assertEquals(TopTab.DISCOVER, nav.tab, "nothing moves while the app is in use")
        activity.leaveAndReturn()
        assertEquals(TopTab.MY_DEVICES, nav.tab)
        assertEquals(listOf(TopTab.MY_DEVICES), nav.visibleTabs, "Back closes the app there")
        nav.select(TopTab.DISCOVER)
        activity.leaveAndReturn()
        assertEquals(TopTab.DISCOVER, nav.tab, "the map somebody opened stays")
    }

    @Test
    fun anotherPageStaysAsItWasLeft() = app { activity ->
        nav.select(TopTab.SETTINGS)
        settle()
        sensors = 1
        activity.leaveAndReturn()
        assertEquals(TopTab.SETTINGS, nav.tab)
        nav.select(TopTab.DISCOVER)
        activity.leaveAndReturn()
        assertEquals(TopTab.MY_DEVICES, nav.tab, "the next return to the map asks again")
    }

    /** Android ended the process and gives the saved pages to a new activity. */
    @Test
    fun restoredPagesAskAgainToo() {
        val state = Bundle()
        val old = Robolectric.buildActivity(ComponentActivity::class.java).setup().show()
        assertEquals(TopTab.DISCOVER, nav.tab)
        old.pause().stop().saveInstanceState(state).destroy()
        sensors = 1
        val new = Robolectric.buildActivity(ComponentActivity::class.java).create(state).start().restoreInstanceState(state).resume().visible().show()
        assertEquals(TopTab.MY_DEVICES, nav.tab)
        new.pause().stop().destroy()
    }
}
