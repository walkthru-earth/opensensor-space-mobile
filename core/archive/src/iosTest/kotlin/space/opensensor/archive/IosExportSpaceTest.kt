@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package space.opensensor.archive

import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURLVolumeAvailableCapacityForImportantUsageKey
import platform.Foundation.NSURLVolumeAvailableCapacityForOpportunisticUsageKey
import platform.Foundation.NSURLVolumeAvailableCapacityKey
import platform.Foundation.NSUUID
import platform.posix.EIO
import platform.posix.ENOSPC
import space.opensensor.archive.IosFiles.Kind
import space.opensensor.storage.IosVolumeSpace
import space.opensensor.storage.StorageException
import space.opensensor.storage.isOutOfSpace
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Export runs coexist, leased runs survive the age sweep, and released runs age out from the hand over (#161). */
class IosExportSpaceTest {
    private val base = NSTemporaryDirectory().trimEnd('/') + "/export-space-test-" + NSUUID().UUIDString()
    private val exports = "$base/export"
    private val hour = ExportRuns.MAX_AGE_MS
    private var now = 1_800_000_000_000L
    private val runs = mutableListOf<ExportRun>()

    @AfterTest
    fun cleanUp() {
        // Ends every lease this test took, the registry is shared by the process.
        runs.forEach { it.delete() }
        NSFileManager.defaultManager.removeItemAtPath(base, null)
    }

    private fun space() = IosExportSpace(exports) { now }

    /** A run with one staged file, the path of that file. */
    private fun stage(space: ExportSpace, name: String): String {
        val run = space.newRun().also { runs += it }
        run.create(name).use { it.write(byteArrayOf(1, 2, 3), 0, 3) }
        return run.path(name)
    }

    private fun exists(path: String) = IosFiles.kind(path) == Kind.FILE

    private fun dirOf(path: String) = path.substringBeforeLast('/')

    /** The file system keeps the time as a double of seconds, so allow a millisecond of rounding. */
    private fun assertNear(expected: Long, actual: Long?) =
        assertTrue(actual != null && kotlin.math.abs(actual - expected) <= 1, "time $actual, expected $expected")

    @Test
    fun onlyAFullDiskWhileWritingTheExportIsOutOfSpace() {
        for ((errno, full) in listOf(ENOSPC to true, EIO to false)) {
            val sink = PosixSink(-1) { _, _, _ -> -errno.toLong() }
            val failure = assertFailsWith<StorageException> { sink.write(ByteArray(3), 0, 3) }
            assertEquals(full, isOutOfSpace(failure), "errno $errno")
        }
        // The real call, on a descriptor that is not open.
        assertFalse(isOutOfSpace(assertFailsWith<StorageException> { PosixSink(-1).write(ByteArray(3), 0, 3) }))
    }

    /** A phone can have no space for optional data and plenty for data the person asked for, and an export is the second (#390). */
    @Test
    fun anExportIsMeasuredAgainstTheSpaceForDataThePersonAskedFor() {
        fun free(important: Long?, plain: Long? = null) = IosExportSpace(
            exports,
            IosVolumeSpace { _, key ->
                when (key) {
                    NSURLVolumeAvailableCapacityForOpportunisticUsageKey -> 0L
                    NSURLVolumeAvailableCapacityForImportantUsageKey -> important
                    NSURLVolumeAvailableCapacityKey -> plain
                    else -> null
                }
            },
        ).freeBytes()
        assertEquals(5_000_000_000L, free(important = 5_000_000_000L))
        assertEquals(5_000_000_000L, free(important = 5_000_000_000L, plain = 10L))
        assertEquals(5_000_000_000L, free(important = 0L, plain = 5_000_000_000L), "one wrong 0 refuses nothing")
        assertEquals(10L, free(important = 0L, plain = 10L), "a full phone still says so")
        assertEquals(null, free(important = null), "no figure is not a full phone")
    }

    /** The folder of a run is made first, so a full phone can show up there. Its own error tells it. */
    @Test
    fun anExportFolderThatCannotBeMadeIsAStorageError() {
        IosFiles.mkdirs(base)
        IosFiles.createEmpty("$base/file")
        val failure = assertFailsWith<StorageException> { IosExportSpace("$base/file/export").newRun() }
        assertFalse(failure.outOfSpace)
    }

    @Test
    fun aSecondRunKeepsTheFirstRunsStagedFile() {
        val space = space()
        val first = stage(space, "one.zip")
        runs.last().release()
        val second = stage(space, "two.zip")
        assertTrue(exists(first), "a new export removed a file an earlier share still offers")
        assertTrue(exists(second))
        assertEquals(2, IosFiles.children(exports).size)
    }

    @Test
    fun aRunStillStagingIsNeverSweptByAge() {
        val first = stage(space(), "one.zip")
        IosFiles.setModified(dirOf(first), now - 2 * hour)
        now += 2 * hour
        stage(space(), "two.zip")
        assertTrue(exists(first), "a leased run was swept")
    }

    @Test
    fun releaseCountsTheAgeFromTheHandOver() {
        val first = stage(space(), "one.zip")
        // The directory was written long ago, the sheet opened now.
        IosFiles.setModified(dirOf(first), now - 2 * hour)
        assertNear(now - 2 * hour, IosFiles.modifiedEpochMs(dirOf(first)))
        runs.last().release()
        assertNear(now, IosFiles.modifiedEpochMs(dirOf(first)))
        stage(space(), "two.zip")
        assertTrue(exists(first), "a released run was judged by its staging time")
        now += hour
        stage(space(), "three.zip")
        assertEquals(Kind.ABSENT, IosFiles.kind(dirOf(first)))
    }
}
