package space.opensensor.storage

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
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
    private class NoRoom : Exception()
    private class Damaged : Exception()
    private class Busy : Exception()

    private val opens = ArrayList<Boolean>()
    private val logged = ArrayList<String>()
    private var broken = true
    private var busy = false
    private val gate = DatabaseGate(
        open = { opens += it; if (busy) throw Busy(); if (broken) throw Unreadable() },
        problemOf = { DatabaseProblem.STORAGE_FULL },
        failureOf = {
            when (it) {
                is Unreadable, is NoRoom -> DatabaseFailure.OTHER
                is Damaged -> DatabaseFailure.DAMAGE
                is Busy -> DatabaseFailure.BUSY
                else -> null
            }
        },
        log = { logged += it },
    )

    private suspend fun DatabaseGate.attemptRead(block: suspend () -> Unit) = attempt { read(block) }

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

    @Test
    fun aCallOpensFirstAndNeverRunsWhileClosed() = runTest {
        var ran = 0
        assertFailsWith<DatabaseNotOpenException> { gate.read { ran++ } }
        assertFalse(gate.attemptRead { ran++ })
        assertEquals(0 to 1, ran to opens.size, "only the first call tries, the person tries again")
        broken = false
        gate.tryOpen()
        assertTrue(gate.attemptRead { ran++ })
        assertEquals(1, ran)
    }

    @Test
    fun aCallThatFailsLaterClosesTheGateAndReachesTheCaller() = runTest {
        broken = false
        assertFailsWith<Unreadable> { gate.read { throw Unreadable() } }
        assertEquals(failed, gate.state.value)
        gate.tryOpen()
        assertFalse(gate.attemptRead { throw Unreadable() })
        assertEquals(failed, gate.state.value)
        gate.tryOpen()
        assertFailsWith<IllegalArgumentException> { gate.attempt { throw IllegalArgumentException() } }
        assertEquals(DatabaseState.Open, gate.state.value)
    }

    @Test
    fun aFailureFromBeforeTheLastOpenDoesNotCloseIt() = runTest {
        broken = false
        val hold = CompletableDeferred<Unit>()
        val slow = launch { gate.attemptRead { hold.await(); throw Unreadable() } }
        runCurrent()
        gate.attemptRead { throw Unreadable() }
        assertTrue(gate.tryOpen())
        hold.complete(Unit)
        slow.join()
        assertEquals(DatabaseState.Open, gate.state.value)
    }

    @Test
    fun aFlowWaitsWhenACallInsideItFindsTheGateClosed() = runTest {
        broken = false
        var damaged = true
        var rows = emptyList<Int>()
        launch { rows = gate.whileOpen(flow { emit(gate.read { if (damaged) throw Unreadable() else 1 }) }).toList() }
        runCurrent()
        assertEquals(failed, gate.state.value)
        damaged = false
        gate.tryOpen()
        runCurrent()
        assertEquals(listOf(1), rows)
    }

    @Test
    fun aWriteWithNoRoomLeavesTheGateOpen() = runTest {
        broken = false
        assertFailsWith<NoRoom> { gate.write { throw NoRoom() } }
        assertFalse(gate.attempt { gate.write { throw NoRoom() } })
        assertEquals(DatabaseState.Open, gate.state.value)
        assertEquals(1, opens.size, "nothing to check")
    }

    @Test
    fun aWriteThatFindsDamageLetsOneCheckDecide() = runTest {
        broken = false
        repeat(3) { assertFailsWith<Damaged> { gate.write { throw Damaged() } } }
        assertEquals(DatabaseState.Open, gate.state.value, "the file passed the check")
        assertEquals(listOf(false, true), opens, "checked once")

        assertFalse(gate.attemptRead { throw Unreadable() })
        assertTrue(gate.tryOpen())
        broken = true
        assertFailsWith<Damaged> { gate.write { throw Damaged() } }
        assertEquals(failed, gate.state.value)
    }

    @Test
    fun aBusyDatabaseNeverShowsTheMessage() = runTest {
        busy = true
        broken = false
        assertFalse(gate.tryOpen())
        assertEquals(DatabaseState.Opening, gate.state.value)
        var rows = emptyList<Int>()
        var reads = 0
        launch { rows = gate.whileOpen(flow { if (++reads == 1) throw Busy() else emit(1) }).toList() }
        runCurrent()
        busy = false
        advanceUntilIdle()
        assertEquals(listOf(1), rows, "the reader waits and tries again by itself")
        assertFailsWith<Busy> { gate.read { throw Busy() } }
        assertFailsWith<Busy> { gate.write { throw Busy() } }
        assertEquals(DatabaseState.Open, gate.state.value)
    }
}
