package space.opensensor.map

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** When the cover of a new map lifts, from the order of the engine's events. */
class ShownFrameTest {
    private suspend fun lifts(vararg events: String) =
        shown(flowOf(*events), { it.startsWith("frame") }, { it.startsWith("idle") }).toList().firstOrNull()

    @Test
    fun aMapThatKeepsDrawingShowsAtItsSecondFrame() = runTest {
        assertEquals("frame 2", lifts("style", "frame 1", "camera", "frame 2", "idle"))
    }

    @Test
    fun aMapThatDrawsOnceShowsWhenItIsIdle() = runTest {
        assertEquals("idle", lifts("style", "frame 1", "idle"))
    }

    @Test
    fun nothingBeforeTheFirstFrameCounts() = runTest {
        assertEquals(null, lifts("idle early", "style", "frame 1"))
    }
}
