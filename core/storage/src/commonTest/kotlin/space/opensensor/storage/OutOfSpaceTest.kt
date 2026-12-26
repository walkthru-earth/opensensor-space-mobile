package space.opensensor.storage

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Only a full storage is out of space, however the platform says it. */
class OutOfSpaceTest {
    @Test
    fun aStorageErrorAloneIsNotAFullStorage() {
        assertFalse(isOutOfSpace(StorageException("cannot rename into place")))
        assertFalse(isOutOfSpace(StorageException("cannot write", IllegalStateException("permission denied"))))
        assertFalse(isOutOfSpace(AlreadyCommitted()))
    }

    @Test
    fun aFullStorageIsKnownByTheFlagOrTheCause() {
        assertTrue(isOutOfSpace(StorageException("not enough free space", outOfSpace = true)))
        assertTrue(isOutOfSpace(IllegalStateException("export", StorageException("cannot write", outOfSpace = true))))
        val byCause = StorageException("cannot write", IllegalStateException("write failed: ENOSPC (No space left on device)"))
        assertTrue(byCause.outOfSpace)
        assertTrue(isOutOfSpace(byCause))
    }
}
