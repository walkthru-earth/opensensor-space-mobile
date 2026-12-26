package space.opensensor.map

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

/** When a map that has not opened yet counts as slow. */
@OptIn(ExperimentalCoroutinesApi::class)
class MapOpeningTest {
    @Test
    fun aMapThatOpensInTimeIsNeverSlow() = runTest {
        val opened = CompletableDeferred<Unit>()
        val said = mutableListOf<Boolean>()
        val watch = launch { slowTo { opened.await() }.collect(said::add) }
        advanceTimeBy(SlowToOpen - 1.seconds)
        opened.complete(Unit)
        watch.join()
        assertEquals(emptyList(), said)
    }

    @Test
    fun aSlowMapIsSaidAndTakenBackOnceItOpens() = runTest {
        val opened = CompletableDeferred<Unit>()
        val said = mutableListOf<Boolean>()
        val watch = launch { slowTo { opened.await() }.collect(said::add) }
        advanceTimeBy(SlowToOpen + 1.seconds)
        runCurrent()
        assertEquals(listOf(true), said)
        opened.complete(Unit)
        watch.join()
        assertEquals(listOf(true, false), said)
    }
}
