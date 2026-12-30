@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.storage

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

actual val ioDispatcher: CoroutineDispatcher get() = Dispatchers.Default

/** A timer and not `yield`, since the dispatcher runs several of its own tasks before it returns to the browser. */
actual suspend fun letThePageRun() = suspendCancellableCoroutine { continuation ->
    val timer = setTimer { continuation.resume(Unit) }
    continuation.invokeOnCancellation { clearTimer(timer) }
}

private fun setTimer(callback: () -> Unit): Int = js("setTimeout(callback, 0)")

private fun clearTimer(timer: Int) {
    js("clearTimeout(timer)")
}
