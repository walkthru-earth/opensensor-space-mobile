package space.opensensor.permissions

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.test.Test
import kotlin.test.assertEquals

/** The Permissions row reads again each time the person returns to the app. */
@OptIn(ExperimentalTestApi::class)
class ReadOnResumeTest {
    private class Owner : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this)
    }

    @Test
    fun aReturnReadsAgain() = runComposeUiTest {
        val owner = Owner()
        var allowed = false
        var shown = emptyMap<AccessKind, Boolean>()
        setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                shown = readOnResume { it(mapOf(AccessKind.BLUETOOTH to allowed)) }
            }
        }
        runOnUiThread { owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME) }
        waitForIdle()
        assertEquals(mapOf(AccessKind.BLUETOOTH to false), shown)
        runOnUiThread { owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE) }
        allowed = true
        runOnUiThread { owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME) }
        waitForIdle()
        assertEquals(mapOf(AccessKind.BLUETOOTH to true), shown)
    }
}
