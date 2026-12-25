package space.opensensor

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SyncOutcomeTest {
    @Test fun onlyAUsableLinkStaysOpenAndOnlyALostLinkResumes() {
        // A storage or protocol fault leaves the link usable. A lost link, a refused token or a busy sensor does not.
        val dropsLink = setOf(SyncEnd.STOPPED, SyncEnd.LINK_LOST, SyncEnd.AUTH_FAILED, SyncEnd.BUSY)
        for (end in SyncEnd.entries) {
            val result = SyncResult(end, 0, 0, 0)
            assertEquals(end !in dropsLink, result.keepsLink, end.name)
            assertEquals(end == SyncEnd.LINK_LOST, result.resumable)
        }
    }

    @Test fun lanSyncFinishedKeepsTheCounts() {
        val state = CompanionState()
        state.lanSessionNoticed("a", true, true, CompanionNotice.LAN_SYNCING, 2, 4, 4096, 1024.0)
        state.lanSyncFinished("a", true, SyncResult(SyncEnd.COMPLETE, 4, 2, 0))
        val session = state.lanSessions.getValue("a")
        assertEquals(2, session.filesDone)
        assertEquals(4, session.filesTotal)
        assertEquals(4096L, session.bytesDone)
        assertEquals(0.0, session.bytesPerSecond)
        assertFalse(session.busy)
    }

    @Test fun bluetoothSyncNeedsAConnection() {
        val state = CompanionState()
        state.bluetoothSyncAvailable(true)
        assertFalse(state.syncAvailable)
        state.connectionStarted("device")
        assertTrue(state.receiveInfo("{\"proto\":3,\"dev\":\"112233445566\"}"))
        state.bluetoothSyncAvailable(true)
        assertTrue(state.syncAvailable)

        state.bluetoothSyncStarted()
        assertTrue(state.syncBusy)
        state.bluetoothSyncProgressed(SyncProgress(1, 3, 10, 10, 5.0))
        assertEquals(1, state.syncProgress?.filesDone)
        state.bluetoothSyncFinished(SyncResult(SyncEnd.STOPPED, 3, 0, 0))
        assertFalse(state.syncBusy)
        // A late update never brings back a finished sync.
        state.bluetoothSyncProgressed(SyncProgress(2, 3, 10, 10, 5.0))
        assertEquals(1, state.syncProgress?.filesDone)
    }

    @Test fun aLostBluetoothSyncClosesTheConnection() {
        val state = CompanionState()
        state.connectionStarted("device")
        assertTrue(state.receiveInfo("{\"proto\":3,\"dev\":\"112233445566\"}"))
        state.bluetoothSyncAvailable(true)
        state.bluetoothSyncStarted()
        state.bluetoothSyncClosed(SyncResult(SyncEnd.LINK_LOST, 3, 0, 0))
        assertFalse(state.connected)
        assertFalse(state.syncAvailable)
        assertFalse(state.syncBusy)
        assertNull(state.syncProgress)
    }
}
