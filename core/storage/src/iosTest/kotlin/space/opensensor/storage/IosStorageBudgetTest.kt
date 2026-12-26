package space.opensensor.storage

import kotlinx.coroutines.test.runTest
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURLResourceKey
import platform.Foundation.NSURLVolumeAvailableCapacityForImportantUsageKey
import platform.Foundation.NSURLVolumeAvailableCapacityForOpportunisticUsageKey
import platform.Foundation.NSURLVolumeAvailableCapacityKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Which free space figure of iOS each class reads, and that a missing one never reads as a full phone. */
class IosStorageBudgetTest {
    private val tmp = NSTemporaryDirectory().trimEnd('/')
    private val roots = StorageRoots(
        mapOf(StorageRole.Archive to "$tmp/budget-test/archive", StorageRole.FeedBlocks to "$tmp/budget-test/feed"),
    )

    private fun budget(vararg figures: Pair<NSURLResourceKey, Long>) = IosStorageBudget(roots, space = IosVolumeSpace { _, key -> figures.toMap()[key] })

    @Test
    fun eachClassReadsTheFigureOfItsUse() = runTest {
        val budget = budget(NSURLVolumeAvailableCapacityForImportantUsageKey to 500L, NSURLVolumeAvailableCapacityForOpportunisticUsageKey to 0L)
        assertEquals(500L, budget.freeBytes(StorageClass.Durable))
        assertEquals(0L, budget.freeBytes(StorageClass.Rebuildable))
        budget.reserve(StorageClass.Durable, 500L)
        assertTrue(assertFailsWith<StorageException> { budget.reserve(StorageClass.Durable, 501L) }.outOfSpace)
    }

    @Test
    fun aMissingFigureFallsBackToThePlainFreeSpace() = runTest {
        assertEquals(300L, budget(NSURLVolumeAvailableCapacityKey to 300L).freeBytes(StorageClass.Durable))
    }

    @Test
    fun noFigureAtAllIsAnErrorAndNeverAFullPhone() = runTest {
        assertFalse(assertFailsWith<StorageException> { budget().freeBytes(StorageClass.Durable) }.outOfSpace)
        assertFalse(assertFailsWith<StorageException> { budget().reserve(StorageClass.Durable, 1L) }.outOfSpace)
    }

    @Test
    fun theSystemAnswersForAFolderThatDoesNotExistYet() {
        assertNotNull(IosVolumeSpace().freeBytes("$tmp/budget-test/not/there", IosSpaceUse.IMPORTANT))
    }
}
