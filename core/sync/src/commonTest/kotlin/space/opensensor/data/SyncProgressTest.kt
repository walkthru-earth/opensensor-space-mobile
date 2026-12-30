package space.opensensor.data

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A running sync has no count to show until its file list is read. */
class SyncProgressTest {
    @Test
    fun aRunWithoutATotalStillReadsTheFileList() {
        assertTrue(SyncProgress(running = true).listing)
        assertFalse(SyncProgress(running = true, filesTotal = 53).listing)
    }

    @Test
    fun anEndedRunOrNoRunReadsNoList() {
        assertFalse(SyncProgress().listing)
        assertFalse(SyncProgress(finishedAtEpochMs = 1).listing)
    }
}
