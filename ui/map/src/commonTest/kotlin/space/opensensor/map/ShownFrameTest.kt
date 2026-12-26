package space.opensensor.map

import androidx.compose.runtime.BroadcastFrameClock
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** When the cover of a new map lifts, from the order of the engine's events and the app's own frames. */
class ShownFrameTest {
    /** What lifts the cover after each of [frames] drawn frames of the app, the first entry before any. */
    private fun TestScope.lifts(frames: Int, vararg events: String): List<String?> {
        val clock = BroadcastFrameClock()
        var lifted: List<String> = emptyList()
        val job = launch(clock) {
            shown(flowOf(*events), { it.startsWith("frame") }, { it.startsWith("idle") }).toList(mutableListOf<String>().also { lifted = it })
        }
        runCurrent()
        val out = mutableListOf(lifted.firstOrNull())
        repeat(frames) {
            clock.sendFrame(it.toLong())
            runCurrent()
            out += lifted.firstOrNull()
        }
        job.cancel()
        return out
    }

    @Test
    fun aMapThatKeepsDrawingShowsAtItsSecondFrame() = runTest {
        assertEquals(listOf<String?>("frame 2"), lifts(0, "style", "frame 1", "camera", "frame 2"))
    }

    @Test
    fun aMapThatDrawsOnceShowsTwoAppFramesAfterItIsIdle() = runTest {
        assertEquals(listOf(null, null, "idle"), lifts(2, "style", "frame 1", "idle"))
    }

    @Test
    fun nothingBeforeTheFirstFrameCounts() = runTest {
        assertEquals(listOf<String?>(null, null, null, null), lifts(3, "idle early", "style", "frame 1"))
    }
}
