package space.opensensor.storage

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class DatabaseGateTest {
    private class Unreadable : Exception("/private/path")

    private val opens = ArrayList<Boolean>()
    private val logged = ArrayList<String>()
    private var broken = true
    private val gate = DatabaseGate(
        open = { opens += it; if (broken) throw Unreadable() },
        problemOf = { DatabaseProblem.STORAGE_FULL },
        isDatabaseError = { it is Unreadable },
        log = { logged += it },
    )
    private val failed = DatabaseState.Failed(DatabaseProblem.STORAGE_FULL)

    @Test
    fun aSecondTryOpensAndChecksTheWholeFile() = runTest {
        assertEquals(DatabaseState.Opening, gate.state.value)
        assertFalse(gate.tryOpen())
        assertEquals(failed, gate.state.value)
        broken = false
        assertTrue(gate.tryOpen())
        assertEquals(DatabaseState.Open, gate.state.value)
        assertTrue(gate.tryOpen(), "an open database is not opened again")
        assertEquals(listOf(false, true), opens)
        assertTrue(logged.none { "/" in it }, "the log names no file, got $logged")
    }

    @Test
    fun aWaiterOpensOnceAndNeverLoops() = runTest {
        var rows = emptyList<Int>()
        launch { rows = gate.whileOpen(flow { emit(1) }).toList() }
        runCurrent()
        assertEquals(1, opens.size, "a reader does not try again by itself")
        broken = false
        gate.tryOpen()
        runCurrent()
        assertEquals(listOf(1), rows)
    }

    @Test
    fun aReadThatFailsLaterClosesTheGateAndStartsAgainAfterTheNextOpen() = runTest {
        broken = false
        var damaged = true
        var rows = emptyList<Int>()
        launch { rows = gate.whileOpen(flow { emit(1); if (damaged) throw Unreadable(); emit(2) }).toList() }
        runCurrent()
        assertEquals(failed, gate.state.value)
        damaged = false
        gate.tryOpen()
        runCurrent()
        assertEquals(listOf(1, 1, 2), rows)
    }

    @Test
    fun anotherErrorStillReachesTheCollector() = runTest {
        broken = false
        assertFailsWith<IllegalArgumentException> { gate.whileOpen(flow<Int> { throw IllegalArgumentException() }).toList() }
        assertEquals(DatabaseState.Open, gate.state.value)
    }

    @Test
    fun aCancelledTryLeavesTheMessageReadyForAnother() = runTest {
        val hold = CompletableDeferred<Unit>()
        var first = true
        val slow = DatabaseGate(open = { if (first) throw Unreadable() else hold.await() })
        slow.tryOpen()
        first = false
        val job = launch { slow.tryOpen() }
        runCurrent()
        assertEquals(DatabaseState.Failed(DatabaseProblem.OTHER, retrying = true), slow.state.value)
        job.cancelAndJoin()
        assertEquals(DatabaseState.Failed(DatabaseProblem.OTHER), slow.state.value)
    }
}
