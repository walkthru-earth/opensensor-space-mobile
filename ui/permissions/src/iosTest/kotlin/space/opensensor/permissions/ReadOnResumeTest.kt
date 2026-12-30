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
        var status = AccessStatus.DENIED
        var shown = emptyMap<AccessKind, AccessStatus>()
        setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                shown = readOnResume { it(mapOf(AccessKind.BLUETOOTH to status)) }
            }
        }
        runOnUiThread { owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME) }
        waitForIdle()
        assertEquals(mapOf(AccessKind.BLUETOOTH to AccessStatus.DENIED), shown)
        runOnUiThread { owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE) }
        status = AccessStatus.GRANTED
        runOnUiThread { owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME) }
        waitForIdle()
        assertEquals(mapOf(AccessKind.BLUETOOTH to AccessStatus.GRANTED), shown)
    }
}
