package space.opensensor.today

import space.opensensor.archive.ArchiveRecord
import space.opensensor.collection.SyncEndReason
import space.opensensor.data.SyncProgress
import space.opensensor.data.sync.FileOutcome
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The one line that says how the files of a sensor stand. */
class SyncLineTest {
    private val archive = TodayArchive(files = 12, lastSyncedMs = 1_000)
    private val done = SyncProgress(finishedAtEpochMs = 2_000, savedAll = true)
    private val minute = 60_000L

    @Test
    fun aListSaysHowManyFilesAreNew() {
        assertEquals(SyncMood.NEW, syncMood(SyncProgress(), archive, newFiles = 12))
        assertEquals(SyncMood.NEW, syncMood(done, archive, newFiles = 1), "files that came after the last sync")
        assertEquals(SyncMood.NEW, syncMood(done, archive, newFiles = 1, allHere = true))
        assertEquals(SyncMood.CAUGHT_UP, syncMood(SyncProgress(), archive, newFiles = 0, allHere = true))
    }

    @Test
    fun aRunOrAListThatIsNotNewSaysOnlyWhenTheLastFileCame() {
        assertEquals(SyncMood.READY, syncMood(done, archive))
        assertEquals(SyncMood.READY, syncMood(SyncProgress(), archive, newFiles = 0))
    }

    @Test
    fun allFilesAreHereForAQuarterOfAnHourAfterAWholeRun() {
        val end = 2_000L
        assertTrue(allFilesHere(done, newFiles = null, listedAtMs = null, nowMs = end + minute))
        assertTrue(allFilesHere(done, newFiles = null, listedAtMs = null, nowMs = end - 900), "the clock of the page ticks once a second")
        assertFalse(allFilesHere(done, newFiles = null, listedAtMs = null, nowMs = end + 15 * minute))
        assertFalse(allFilesHere(done, newFiles = null, listedAtMs = null, nowMs = end + 24 * 60 * minute), "the next day a day of files waits")
        assertFalse(allFilesHere(done, newFiles = null, listedAtMs = null, nowMs = end - 60 * minute), "the clock of the phone was set back")
    }

    @Test
    fun aRunOfOneFileOrWithFilesLeftOutSaysNothingAboutTheRest() {
        assertFalse(allFilesHere(done.copy(savedAll = false), newFiles = null, listedAtMs = null, nowMs = 3_000))
        assertFalse(allFilesHere(done.copy(running = true), newFiles = null, listedAtMs = null, nowMs = 3_000))
        assertFalse(allFilesHere(SyncProgress(savedAll = true), newFiles = null, listedAtMs = null, nowMs = 3_000))
    }

    @Test
    fun aListSaysItForAQuarterOfAnHourToo() {
        assertTrue(allFilesHere(SyncProgress(), newFiles = 0, listedAtMs = 1_000, nowMs = 1_000 + 14 * minute))
        assertFalse(allFilesHere(SyncProgress(), newFiles = 0, listedAtMs = 1_000, nowMs = 1_000 + 15 * minute), "connected for hours")
        assertFalse(allFilesHere(SyncProgress(), newFiles = null, listedAtMs = 1_000, nowMs = 2_000), "the list did not prove it")
        assertFalse(allFilesHere(SyncProgress(), newFiles = 2, listedAtMs = 1_000, nowMs = 2_000))
        assertFalse(allFilesHere(SyncProgress(), newFiles = 0, listedAtMs = null, nowMs = 2_000))
    }

    @Test
    fun filesThatCouldNotBeSavedStayReadableWhenTheSensorIsAway() {
        val some = done.copy(savedAll = false, outcomes = listOf(FileOutcome.Failed("a", "crc")))
        assertEquals(SyncMood.SOME_FAILED, syncMood(some, archive, away = true))
    }

    @Test
    fun withoutAListItNeverSaysThatAllFilesAreHere() {
        assertEquals(SyncMood.READY, syncMood(SyncProgress(), archive))
        assertEquals(SyncMood.EMPTY, syncMood(SyncProgress(), TodayArchive()))
    }

    @Test
    fun aListOfBeforeSaysNothingWhenTheSensorIsAway() {
        assertEquals(SyncMood.AWAY, syncMood(SyncProgress(), archive, newFiles = 0, away = true))
        assertEquals(SyncMood.AWAY, syncMood(done, archive, newFiles = 3, away = true))
        val lost = SyncProgress(endReason = SyncEndReason.LINK_LOST)
        assertEquals(SyncMood.FAILED, syncMood(lost, archive, away = true), "why the last one ended stays readable")
    }

    @Test
    fun theLastSyncIsTheNewestFileOfThisPhone() {
        assertNull(TodayArchive.of(emptyList()).lastSyncedMs)
        assertEquals(20, TodayArchive.of(listOf(record("a", 10), record("b", 20))).lastSyncedMs)
    }

    @Test
    fun aFileAPersonAddedByHandIsNoSync() {
        assertEquals(10, TodayArchive.of(listOf(record("a", 10), record("b", 20, ArchiveRecord.IMPORTED))).lastSyncedMs)
        assertNull(TodayArchive.of(listOf(record("b", 20, ArchiveRecord.IMPORTED))).lastSyncedMs)
    }

    private fun record(name: String, syncedAt: Long, source: String = "AA:01") = ArchiveRecord("st-1", name, 100, 1, "sha", syncedAt, source)
}
