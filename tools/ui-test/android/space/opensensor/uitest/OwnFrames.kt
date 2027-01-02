package space.opensensor.uitest

import android.os.Looper
import android.view.Choreographer
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.compositionContext
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

/**
 * Shows [content] with frames straight from Android. The frame dispatcher of Compose lives as long as the process, and a
 * test before this one can leave it waiting for a frame that Robolectric threw away, after which no page changes any more.
 */
fun ComponentActivity.showWithOwnFrames(content: @Composable () -> Unit) {
    pauseFrames()
    val decor = window.decorView
    decor.compositionContext = decor.createLifecycleAwareWindowRecomposer(Dispatchers.Main + OwnFrames, lifecycle)
    setContent(content = content)
}

/** A frame every 16 ms of the time the test lets pass, else an endless animation never lets it rest. */
internal fun pauseFrames() {
    ShadowChoreographer.setPaused(true)
    ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
}

/** The first Compose root under [view]. */
fun composeRoot(view: View): RootForTest? =
    view as? RootForTest ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { composeRoot(group.getChildAt(it)) } }

/** Lets [ms] pass frame by frame and lays out every window after each, a dialog too, as a phone does. Robolectric skips that for most frames. */
fun settleFrames(ms: Long = 500) = repeat((ms / 16).toInt().coerceAtLeast(1)) {
    // A write outside a composition is told to the page here, since Compose starts to do so once for a whole run.
    Snapshot.sendApplyNotifications()
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
    WindowInspector.getGlobalWindowViews().forEach { composeRoot(it)?.measureAndLayoutForTest() }
}

internal object OwnFrames : MonotonicFrameClock {
    override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R = suspendCancellableCoroutine { waiting ->
        val callback = Choreographer.FrameCallback { now -> waiting.resumeWith(runCatching { onFrame(now) }) }
        Choreographer.getInstance().postFrameCallback(callback)
        waiting.invokeOnCancellation { Choreographer.getInstance().removeFrameCallback(callback) }
    }
}
