package space.opensensor.storage

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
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
    private var opening: suspend () -> Unit = {}
    private val dispatcher = StandardTestDispatcher()
    private val gate = DatabaseGate(
        context = dispatcher,
        open = { opens += it; opening(); if (busy) throw Busy(); if (broken) throw Unreadable() },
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
    fun aSecondTryOpensAndChecksTheWholeFile() = runTest(dispatcher) {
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

    /** A look that found nothing out must not repeat what an earlier one proved. */
    @Test
    fun onlyATryThatEndedProvesDamage() = runTest(dispatcher) {
        var tab = 1
        var found: suspend () -> Unit = { throw Damaged() }
        val gate = DatabaseGate(context = dispatcher, open = { found() }, failureOf = { if (it is Damaged) DatabaseFailure.DAMAGE else DatabaseFailure.BUSY }, era = { tab })
        assertEquals(DatabaseAnswer(DatabaseProblem.OTHER, isDamaged = true, era = 1), gate.look())
        found = { throw Busy() }
        assertEquals(null, gate.look(), "busy")
        assertTrue(gate.isDamaged, "the state still says what the first try found")
        found = { delay(60_000) }
        assertEquals(null, gate.look(), "longer than a caller waits")
        advanceUntilIdle()
        assertEquals(DatabaseAnswer(null, isDamaged = false, era = 1), gate.look())
    }

    /** The page asks as here, a look and then a second. A check that ended in that second was lost, and the next one began at the start. */
    @Test
    fun aCheckThatEndsBetweenTwoLooksIsHeard() {
        val never = ArrayList<Long>()
        for (takes in listOf(1_000L, 7_900L, 8_000L, 8_100L, 8_500L, 8_900L, 9_000L, 9_500L, 12_000L, 16_900L, 17_500L, 20_000L)) {
            val dispatcher = StandardTestDispatcher()
            runTest(dispatcher) {
                val gate = DatabaseGate(context = dispatcher, open = { delay(takes); throw Damaged() }, failureOf = { DatabaseFailure.DAMAGE })
                var rounds = 0
                var answer: DatabaseAnswer? = null
                while (answer == null && rounds < 200) {
                    rounds++
                    answer = gate.look()
                    if (answer == null) delay(1_000)
                }
                if (answer?.isDamaged != true) never += takes
            }
        }
        assertEquals(emptyList(), never, "how long the checks take that nobody hears of")
    }

    @Test
    fun aLateAnswerIsGivenOnceAndOnlyForItsFile() = runTest(dispatcher) {
        var tab = 1
        var tries = 0
        val gate = DatabaseGate(context = dispatcher, open = { tries++; delay(8_500); throw Damaged() }, failureOf = { DatabaseFailure.DAMAGE }, era = { tab })
        val damaged = DatabaseAnswer(DatabaseProblem.OTHER, isDamaged = true, era = 1)
        assertEquals(null, gate.look())
        delay(1_000)
        assertEquals(damaged, gate.look())
        assertEquals(1, tries)

        assertEquals(null, gate.look(), "a new try, since the answer was given")
        assertEquals(damaged, gate.look(), "heard while it still ran")
        assertEquals(null, gate.look(), "so nothing is kept of it")
        assertEquals(3, tries)
        delay(1_000)
        tab = 2
        assertEquals(null, gate.look(), "that one was about another file")
        assertEquals(4, tries)
    }

    @Test
    fun damageFoundBeforeTheFileChangedHandsIsNoAnswer() = runTest(dispatcher) {
        var tab = 1
        val gate = DatabaseGate(context = dispatcher, open = { tab++; throw Damaged() }, failureOf = { DatabaseFailure.DAMAGE }, era = { tab })
        assertEquals(null, gate.look())
    }

    @Test
    fun aWaiterOpensOnceAndNeverLoops() = runTest(dispatcher) {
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
    fun aReadThatFailsLaterClosesTheGateAndStartsAgainAfterTheNextOpen() = runTest(dispatcher) {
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
    fun anotherErrorStillReachesTheCollector() = runTest(dispatcher) {
        broken = false
        assertFailsWith<IllegalArgumentException> { gate.whileOpen(flow<Int> { throw IllegalArgumentException() }).toList() }
        assertEquals(DatabaseState.Open, gate.state.value)
    }

    @Test
    fun aCancelledCallerLeavesTheTryRunning() = runTest(dispatcher) {
        gate.tryOpen()
        broken = false
        val hold = CompletableDeferred<Unit>()
        opening = { hold.await() }
        val job = launch { gate.tryOpen() }
        runCurrent()
        assertEquals(DatabaseState.Failed(DatabaseProblem.STORAGE_FULL, retrying = true), gate.state.value)
        job.cancelAndJoin()
        hold.complete(Unit)
        runCurrent()
        assertEquals(DatabaseState.Open, gate.state.value)
    }

    @Test
    fun aCallOpensFirstAndNeverRunsWhileClosed() = runTest(dispatcher) {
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
    fun aCallThatFailsLaterClosesTheGateAndReachesTheCaller() = runTest(dispatcher) {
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
    fun aFailureFromBeforeTheLastOpenDoesNotCloseIt() = runTest(dispatcher) {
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
    fun aFlowWaitsWhenACallInsideItFindsTheGateClosed() = runTest(dispatcher) {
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
    fun aWriteWithNoRoomLeavesTheGateOpen() = runTest(dispatcher) {
        broken = false
        assertFailsWith<NoRoom> { gate.write { throw NoRoom() } }
        assertFalse(gate.attempt { gate.write { throw NoRoom() } })
        assertEquals(DatabaseState.Open, gate.state.value)
        assertEquals(1, opens.size, "nothing to check")
    }

    @Test
    fun aWriteThatFindsDamageLetsOneCheckDecide() = runTest(dispatcher) {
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
    fun aBusyDatabaseNeverShowsTheMessage() = runTest(dispatcher) {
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

    @Test
    fun everyoneWhoWaitsTakesTheResultOfOneOpen() = runTest(dispatcher) {
        opening = { delay(100) }
        repeat(12) { launch { gate.whileOpen(flow { emit(1) }).toList() } }
        repeat(3) { launch { gate.attemptRead {} } }
        advanceTimeBy(1_000)
        assertEquals(listOf(false), opens, "one failed open for all, and no full check")
        assertEquals(failed, gate.state.value)
        val answers = List(4) { async { gate.tryOpen() } }.awaitAll()
        assertEquals(List(4) { false }, answers)
        assertEquals(listOf(false, true), opens, "four taps make one full check")
        broken = false
        gate.tryOpen()
        advanceUntilIdle()
    }

    @Test
    fun oneCallerWaitsForALockedFileOnlySoLong() = runTest(dispatcher) {
        broken = false
        opening = { delay(56_000) }
        val start = testScheduler.currentTime
        assertFalse(gate.tryOpen())
        assertTrue(testScheduler.currentTime - start <= 10_000, "waited ${testScheduler.currentTime - start} ms")
        assertFailsWith<DatabaseNotOpenException> { gate.read {} }
        assertEquals(DatabaseState.Opening, gate.state.value, "slow is no problem to show")
        assertEquals(1, opens.size)
        gate.awaitOpen()
        assertEquals(1, opens.size, "the first open went on")
    }

    @Test
    fun waitersOfALockedFilePauseLongerEachTime() = runTest(dispatcher) {
        busy = true
        broken = false
        repeat(12) { launch { gate.awaitOpen() } }
        advanceTimeBy(5 * 60_000)
        assertTrue(opens.size in 5..20, "${opens.size} opens in five minutes")
        busy = false
        assertTrue(gate.tryOpen(), "a person does not wait for the pause")
        runCurrent()
        assertEquals(0, coroutineContext.job.children.count { it.isActive })
    }

    @Test
    fun aReaderThatArrivesAsTheOpenFailsStartsNoOther() = runTest(dispatcher) {
        val hold = CompletableDeferred<Unit>()
        opening = { hold.await() }
        launch { gate.tryOpen() }
        runCurrent()
        // The open fails first in the queue. The reader saw it running, and gets its turn right after.
        hold.complete(Unit)
        var refused = false
        launch(UnconfinedTestDispatcher(testScheduler)) { refused = !gate.attemptRead {} }
        assertEquals(DatabaseState.Opening, gate.state.value)
        runCurrent()
        assertTrue(refused)
        assertEquals(listOf(false), opens)
        assertEquals(failed, gate.state.value)
    }
}
