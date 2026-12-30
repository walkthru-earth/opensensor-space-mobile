package space.opensensor.uitest

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.ExperimentalResourceApi
import org.jetbrains.compose.resources.awaitPendingResourceStateLoads
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * Waits until the screen is idle with its strings, fonts and pictures on it. A phone reads them while it
 * composes. A browser fetches them and composes again, and `waitForIdle` alone does not wait for that.
 * A file that is still loading after [timeout] fails the test.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalResourceApi::class)
suspend fun ComposeUiTest.awaitContent(timeout: Duration = 30.seconds) {
    val start = TimeSource.Monotonic.markNow()
    waitForIdle()
    // Words that arrive can bring in a part of the screen with words of its own.
    repeat(3) {
        // Compose lets one loader at a time have a file. That can be an effect of the screen, which only goes on
        // in `waitForIdle`. The loop stays on the thread of the test, as iOS needs for `waitForIdle`.
        coroutineScope {
            val loads = launch(start = CoroutineStart.UNDISPATCHED) { awaitPendingResourceStateLoads() }
            while (loads.isActive) {
                if (start.elapsedNow() > timeout) throw AssertionError("a string, font or picture is still loading after $timeout")
                withContext(Dispatchers.Default) { delay(10) }
                waitForIdle()
            }
        }
        waitForIdle()
    }
}

/** `waitUntil` that lets other work go on while it waits. A browser has one thread, and `waitUntil` holds it. */
@OptIn(ExperimentalTestApi::class)
suspend fun ComposeUiTest.awaitUntil(timeout: Duration = 10.seconds, condition: () -> Boolean) {
    val start = TimeSource.Monotonic.markNow()
    while (!condition()) {
        if (start.elapsedNow() > timeout) throw AssertionError("not true after $timeout")
        withContext(Dispatchers.Default) { delay(10) }
        awaitContent()
    }
}

/**
 * Renders one screen of a test that renders several, inside [renderTests]. The next one starts when this
 * one is done, also in a browser, where a rendering that nobody waits for cannot fail its test.
 */
@OptIn(ExperimentalTestApi::class)
suspend fun render(test: suspend ComposeUiTest.() -> Unit) = runComposeUiTest(test).finish()

/** [render] in a window of [size] px. */
@OptIn(ExperimentalTestApi::class)
suspend fun render(size: Size, test: suspend SkikoComposeUiTest.() -> Unit) = runSkikoComposeUiTest(size, block = test).finish()
