package space.opensensor.data.sync

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import space.opensensor.data.protocol.DeviceConfig
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val CELL = "881f1d4881fffff"
private const val MINUTE = 60_000L
private const val THING = "00000000-0000-4000-8000-000000000001"

private val found = DeviceConfig.parse("""{"location":{"gnss_cell":"$CELL"},"thing":{"mobility":"moving"}}""")
private val empty = DeviceConfig.parse("""{"location":{"gnss_cell":""},"thing":{"mobility":"fixed"}}""")
private val noReceiver = DeviceConfig.parse("""{"location":{"cell":"$CELL"},"thing":{"mobility":"moving"}}""")

class GpsSightTest {
    private val sights = GpsSights()
    private val sight: GpsSight? get() = sights.all.value[THING]

    /** One read at [minute], on a board that started at minute 0 unless [up] says another uptime. */
    private fun read(page: DeviceConfig, minute: Long, up: Long? = minute * 60) =
        sights.record(THING, page, minute * MINUTE, up, (minute * MINUTE).takeIf { up != null })

    @Test
    fun aPositionIsFoundAtTheReadThatHadIt() {
        read(found, 3)
        assertEquals(GpsState.FOUND to 3 * MINUTE, sight?.let { it.state to it.foundEpochMs })
        assertTrue(sight!!.moving)
        read(found, 5)
        assertEquals(5 * MINUTE, sight?.foundEpochMs)
    }

    @Test
    fun aPositionNotReadAgainForThreeMinutesIsOnlyTheLastOne() {
        read(found, 3)
        assertTrue(sight!!.hasPosition(6 * MINUTE))
        assertFalse(sight!!.hasPosition(6 * MINUTE + 1))
        read(empty, 4)
        assertFalse(sight!!.hasPosition(4 * MINUTE))
    }

    @Test
    fun aBoardWithNoPositionSearchesForFifteenMinutesFromItsStart() {
        read(empty, 2)
        assertEquals(GpsState.SEARCHING, sight?.state)
        assertNull(sight?.foundEpochMs)
        assertFalse(sight!!.moving)
        read(empty, 14)
        assertEquals(GpsState.SEARCHING, sight?.state)
        read(empty, 15)
        assertEquals(GpsState.NONE, sight?.state)
    }

    @Test
    fun aBoardThatRanForLongBeforeTheFirstReadHasNone() {
        read(empty, minute = 100, up = 3 * 3600)
        assertEquals(GpsState.NONE, sight?.state)
    }

    @Test
    fun withoutAnUptimeTheWaitBeginsAtTheFirstRead() {
        read(empty, 100, up = null)
        assertEquals(GpsState.SEARCHING, sight?.state)
        read(empty, 115, up = null)
        assertEquals(GpsState.NONE, sight?.state)
    }

    @Test
    fun aLostPositionKeepsItsTimeAndStartsTheWait() {
        read(found, 60)
        read(empty, 61)
        assertEquals(GpsState.SEARCHING to 60 * MINUTE, sight?.let { it.state to it.foundEpochMs })
        read(empty, 74)
        assertEquals(GpsState.SEARCHING, sight?.state)
        read(empty, 75)
        assertEquals(GpsState.NONE to 60 * MINUTE, sight?.let { it.state to it.foundEpochMs })
        read(found, 76)
        assertEquals(GpsState.FOUND to 76 * MINUTE, sight?.let { it.state to it.foundEpochMs })
    }

    @Test
    fun aRestartBeginsTheWaitAgain() {
        read(empty, 20)
        assertEquals(GpsState.NONE, sight?.state)
        read(empty, minute = 22, up = 60)
        assertEquals(GpsState.SEARCHING, sight?.state)
    }

    @Test
    fun aBoardWithoutAReceiverHasNoLine() {
        read(found, 1)
        read(noReceiver, 2)
        assertNull(sight)
        read(DeviceConfig(), 3)
        assertNull(sight)
    }

    @Test
    fun noCellIsHeld() {
        read(found, 1)
        assertFalse(CELL in sights.all.value.toString())
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class GpsFollowerTest {
    private val ready = MutableStateFlow(true)
    private val reads = mutableListOf<Long>()
    private var answer: () -> DeviceConfig? = { empty }

    private fun TestScope.follower(free: suspend () -> Unit = {}) = GpsFollower(backgroundScope, ready, free) {
        reads += testScheduler.currentTime / 1000
        answer()
    }

    private fun TestScope.at(second: Long) {
        advanceTimeBy(second * 1000 - testScheduler.currentTime)
        runCurrent()
    }

    @Test
    fun itReadsOnlyWhileShownOnAReadyLink() = runTest {
        ready.value = false
        val f = follower()
        at(10)
        ready.value = true
        at(20)
        assertEquals(emptyList(), reads)
        f.show(true)
        at(55)
        assertEquals(listOf(20L, 50L), reads)
        f.show(false)
        at(200)
        assertEquals(2, reads.size, "the line left the screen")
        f.show(true)
        at(201)
        ready.value = false
        at(400)
        assertEquals(listOf(20L, 50L, 200L), reads, "the link closed")
    }

    @Test
    fun aFoundPositionIsReadLessOften() = runTest {
        answer = { found }
        follower().show(true)
        at(125)
        assertEquals(listOf(0L, 60L, 120L), reads)
    }

    @Test
    fun aBoardWithoutAReceiverIsReadOnceForEachLink() = runTest {
        answer = { noReceiver }
        follower().show(true)
        at(600)
        assertEquals(listOf(0L), reads)
        ready.value = false
        at(601)
        ready.value = true
        at(900)
        assertEquals(listOf(0L, 601L), reads)
    }

    @Test
    fun aReadThatFailsIsTriedAgainLessAndLessOften() = runTest {
        answer = { if (reads.size == 1) null else throw IllegalStateException("closed") }
        follower().show(true)
        at(140)
        assertEquals(listOf(0L, 5L, 15L, 35L, 75L, 135L), reads)
    }

    @Test
    fun itWaitsUntilNothingElseUsesTheLink() = runTest {
        val free = CompletableDeferred<Unit>()
        follower { free.await() }.show(true)
        at(90)
        assertEquals(emptyList(), reads)
        free.complete(Unit)
        at(91)
        assertEquals(listOf(90L), reads)
    }
}
