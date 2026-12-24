package space.opensensor.ui.device

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import space.opensensor.data.background.syncsWhenNear
import space.opensensor.data.local.database.KnownDevice

/** Turning wake when nearby on beside a sensor, and off, when the screen closes or the process ends between its two steps. */
@OptIn(ExperimentalCoroutinesApi::class)
class WakeWhenNearbyOffTest {
    @Test
    fun `leaving the screen while the save returns still removes the system association`() = runTest {
        val commit = CompletableDeferred<Unit>()
        var row: Int? = 7
        var associated = true
        val screen = launch(Job()) {
            stopWatching(
                // As the repository does, the save commits on another dispatcher, where a cancel lands on the way back.
                save = {
                    withContext(StandardTestDispatcher(testScheduler, "io")) {
                        row = null
                        commit.await()
                    }
                    true
                },
                disassociate = { associated = false },
            )
        }
        runCurrent()
        assertEquals(null, row)
        val left = async { screen.cancelAndJoin() }
        runCurrent()
        commit.complete(Unit)
        left.await()
        assertFalse(associated)
    }

    @Test
    fun `a save that failed leaves the system association`() = runTest {
        var associated = true
        assertFalse(stopWatching(save = { false }, disassociate = { associated = false }))
        assertTrue(associated)
    }

    /** The system reports a sensor beside the phone as soon as it watches it, and only once. */
    @Test
    fun `a sensor already beside the phone syncs when wake goes on`() = runTest {
        var row: Int? = null
        val syncs = mutableListOf<Int?>()
        assertTrue(startWatching(save = { row = 7; true }, observe = { syncs += row }, disassociate = { fail("it stays") }))
        assertEquals(listOf<Int?>(7), syncs)
    }

    @Test
    fun `a save that failed never starts to watch`() = runTest {
        var associated = true
        assertFalse(startWatching(save = { false }, observe = { fail("no row") }, disassociate = { associated = false }))
        assertFalse(associated)
    }

    @Test
    fun `leaving the screen while the save returns still starts to watch`() = runTest {
        val commit = CompletableDeferred<Unit>()
        var watching = false
        val screen = launch(Job()) {
            startWatching(
                save = {
                    withContext(StandardTestDispatcher(testScheduler, "io")) { commit.await() }
                    true
                },
                observe = { watching = true },
                disassociate = { fail("it stays") },
            )
        }
        runCurrent()
        val left = async { screen.cancelAndJoin() }
        runCurrent()
        commit.complete(Unit)
        left.await()
        assertTrue(watching)
    }

    @Test
    fun `a presence event left over after wake went off starts nothing`() {
        val on = KnownDevice(address = "AA", name = "n", thing = null, deviceId = null, firmware = null, lastSeenEpochMs = 1, lastConnectedEpochMs = 1, autoSync = true, companionAssociationId = 7)
        assertTrue(syncsWhenNear(on))
        assertFalse(syncsWhenNear(on.copy(companionAssociationId = null)))
        assertFalse(syncsWhenNear(on.copy(autoSync = false)))
    }
}
