package space.opensensor.data.sync

import space.opensensor.archive.HivePartition
import space.opensensor.archive.PrunedFile
import space.opensensor.data.protocol.Frame
import space.opensensor.data.protocol.SafeName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SyncPlannerTest {
    private val thing = "53315f5f-cb85-4d8d-b623-d56266084189"
    private val dated = "thing=$thing/year=2026/month=09/day=16/data_1800.parquet"
    private val unsynced = "thing=$thing/unsynced/boot=b41d37a48c04031e9397e28ce48c2f43/rows.parquet"
    private val bench = "benchmarks/boot=e452563e96c72ca057a48924550779b6/lz4_raw_e452563e96c72ca057a48924550779b6_0-59-1.parquet"
    private val legacy = "legacy-parquet/f1179d54856fa20c31038836e5ec177e-0-6-0.parquet"

    @Test
    fun hivePartitionsAreRecognisedFromRealDeviceNames() {
        val d = HivePartition.of(dated) as HivePartition.Dated
        assertEquals("2026-09-16", d.isoDate)
        assertEquals(thing, d.thing)
        val u = HivePartition.of(unsynced) as HivePartition.Unsynced
        assertEquals("b41d37a48c04031e9397e28ce48c2f43", u.boot)
        assertEquals("e452563e96c72ca057a48924550779b6", (HivePartition.of(bench) as HivePartition.Benchmarks).boot)
        assertEquals(HivePartition.Legacy, HivePartition.of(legacy))
    }

    @Test
    fun singleDigitMonthAndDayArePaddedInTheIsoDate() {
        val d = HivePartition.of("thing=$thing/year=2026/month=3/day=7/data.parquet") as HivePartition.Dated
        assertEquals("2026-03-07", d.isoDate)
    }

    @Test
    fun safeNameMirrorsTheFirmwareWhitelist() {
        assertTrue(SafeName.isValid(dated))
        assertTrue(SafeName.isValid(legacy))
        assertFalse(SafeName.isValid("../etc/passwd.parquet"))
        assertFalse(SafeName.isValid("/absolute.parquet"))
        assertFalse(SafeName.isValid("a//b.parquet"))
        assertFalse(SafeName.isValid("Upper.parquet"))
        assertFalse(SafeName.isValid("notes.txt"))
    }

    @Test
    fun safeNameAccepts399BytesAndRejects400PerTheContract() {
        val suffix = ".parquet"
        // Segments stay within the 241-byte phone limit (#60), so only the total length is tested.
        val at399 = "a".repeat(200) + "/" + "a".repeat(198 - suffix.length) + suffix
        val at400 = "a".repeat(200) + "/" + "a".repeat(199 - suffix.length) + suffix
        assertEquals(399, at399.encodeToByteArray().size)
        assertTrue(SafeName.isValid(at399))
        assertFalse(SafeName.isValid(at400))
        assertFalse(SafeName.isValid("a".repeat(512 - suffix.length) + suffix), "the old 512 limit must not come back")
    }

    @Test
    fun aFileRemovedFromThePhoneIsSkippedWhileTheDeviceListsItAtTheSameSize() {
        val manifest = listOf(Frame.File(100, dated), Frame.File(200, unsynced))
        val pruned = listOf(PrunedFile(thing, dated, 100, 7, 1))
        val plan = SyncPlanner.plan(thing, manifest, emptyList(), pruned = pruned)
        assertEquals(FileSyncState.REMOVED, plan.entries.first { it.name == dated }.state)
        assertEquals(listOf(unsynced), plan.toDownload.map { it.name })

        // A file that grew on the device is a new file, so it downloads again.
        val grown = SyncPlanner.plan(thing, listOf(Frame.File(150, dated)), emptyList(), pruned = pruned)
        assertEquals(listOf(dated), grown.toDownload.map { it.name })

        // A copy on the phone wins over the removed mark.
        val held = SyncPlanner.plan(thing, listOf(Frame.File(100, dated)), listOf(ArchivedIdentity(thing, dated, 100, 7)), pruned = pruned)
        assertEquals(FileSyncState.SYNCED, held.entries.single().state)

        // Another thing's mark does not apply, and clearing the marks downloads the file again.
        val other = listOf(PrunedFile("other-thing", dated, 100, 7, 1))
        assertEquals(listOf(dated), SyncPlanner.plan(thing, listOf(Frame.File(100, dated)), emptyList(), pruned = other).toDownload.map { it.name })
        assertEquals(listOf(dated), SyncPlanner.plan(thing, listOf(Frame.File(100, dated)), emptyList()).toDownload.map { it.name })
    }

    @Test
    fun aRemovedMarkWhoseNameTheDeviceNoLongerListsIsReportedForForgetting() {
        val pruned = listOf(PrunedFile(thing, dated, 100, 7, 1), PrunedFile(thing, bench, 50, 7, 1), PrunedFile("other-thing", unsynced, 1, 1, 1))
        val plan = SyncPlanner.plan(thing, listOf(Frame.File(100, dated)), emptyList(), pruned = pruned)
        assertEquals(listOf(bench), plan.unlistedRemoved.map { it.name })

        // After a board reset the name comes back at the same size. With the mark forgotten it is a new file.
        val reused = SyncPlanner.plan(thing, listOf(Frame.File(50, bench)), emptyList(), pruned = pruned - plan.unlistedRemoved.toSet())
        assertEquals(listOf(bench), reused.toDownload.map { it.name })
    }

    @Test
    fun planDownloadsOnlyWhatTheArchiveLacksAndOrdersDatedFilesFirst() {
        val manifest = listOf(
            Frame.File(14_080, bench),
            Frame.File(18_745, unsynced),
            Frame.File(9_427, dated),
            Frame.File(7_741, legacy),
        )
        val archived = listOf(ArchivedIdentity(thing, legacy, 7_741, null))
        val plan = SyncPlanner.plan(thing, manifest, archived)

        assertEquals(4, plan.entries.size)
        assertEquals(1, plan.entries.count { it.state == FileSyncState.SYNCED })
        assertEquals(3, plan.missingCount)
        assertEquals(14_080L + 18_745L + 9_427L, plan.missingBytes)
        assertEquals(dated, plan.toDownload.first().name)
        assertEquals(FileSyncState.SYNCED, plan.entries.first { it.name == legacy }.state)
    }

    @Test
    fun sizeDriftOnAnImmutableFileIsAMismatchNotAReDownload() {
        val plan = SyncPlanner.plan(
            thing,
            listOf(Frame.File(9_427, dated)),
            listOf(ArchivedIdentity(thing, dated, 9_000, null)),
        )
        val entry = plan.entries.single()
        assertEquals(FileSyncState.MISMATCH, entry.state)
        assertTrue(plan.toDownload.isEmpty())
    }

    @Test
    fun partialDownloadResumesAndCountsOnlyTheRemainingBytes() {
        val plan = SyncPlanner.plan(
            thing,
            listOf(Frame.File(41_986, unsynced)),
            emptyList(),
            partials = mapOf(unsynced to 16_384L),
        )
        val entry = plan.entries.single()
        assertEquals(FileSyncState.PARTIAL, entry.state)
        assertEquals(16_384L, entry.partialBytes)
        assertEquals(41_986L - 16_384L, plan.missingBytes)
    }

    @Test
    fun unsafeNamesAreNeverStored() {
        val plan = SyncPlanner.plan(thing, listOf(Frame.File(10, "../x.parquet")), emptyList())
        assertEquals(FileSyncState.INVALID_NAME, plan.entries.single().state)
        assertTrue(plan.toDownload.isEmpty())
    }

    @Test
    fun archiveIdentityIsScopedToTheThing() {
        val plan = SyncPlanner.plan(
            thing,
            listOf(Frame.File(9_427, dated)),
            listOf(ArchivedIdentity("other-thing", dated, 9_427, null)),
        )
        assertEquals(FileSyncState.NOT_SYNCED, plan.entries.single().state)
    }

    @Test
    fun filesListedUnderAnotherThingAreLeftOutOfThePlan() {
        val old = "0f1e2d3c-4b5a-4978-8695-a4b3c2d1e0f0"
        val oldDated = "thing=$old/year=2026/month=09/day=15/data_1800.parquet"
        val oldUnsynced = "thing=$old/unsynced/boot=b41d37a48c04031e9397e28ce48c2f43/rows.parquet"
        val listed = listOf(Frame.File(10, oldDated), Frame.File(20, dated), Frame.File(30, oldUnsynced), Frame.File(40, bench), Frame.File(50, legacy))
        // Held under the old Thing, and under the new one with the old path from before this rule.
        val archived = listOf(ArchivedIdentity(old, oldDated, 10, null))
        val plan = SyncPlanner.plan(thing, listed, archived)
        assertEquals(listOf(dated, bench, legacy), plan.entries.map { it.name })
        assertEquals(listOf(dated, bench, legacy), plan.toDownload.map { it.name })
        assertEquals(listOf(oldDated, oldUnsynced), plan.otherThing)
        assertTrue(plan.entries.none { it.state == FileSyncState.INVALID_NAME || it.state == FileSyncState.MISMATCH })
    }

    @Test
    fun onlyAHivePathNamesAThing() {
        assertTrue(SyncPlanner.namesOtherThing(thing, "thing=other/year=2026/month=09/day=15/a.parquet"))
        assertTrue(SyncPlanner.namesOtherThing(thing, "thing=other/unsynced/boot=b/a.parquet"))
        assertFalse(SyncPlanner.namesOtherThing(thing, dated))
        assertFalse(SyncPlanner.namesOtherThing(thing, unsynced))
        assertFalse(SyncPlanner.namesOtherThing(thing, bench))
        assertFalse(SyncPlanner.namesOtherThing(thing, legacy))
    }

    /** Decision 0007. `data_1300` comes back every day, so a held copy, a partial or a removal of one day says nothing of another. */
    @Test
    fun oneSlotNameOnTwoDaysIsTwoFiles() {
        fun name(day: Int, stem: String) = "thing=$thing/year=2026/month=10/day=$day/$stem.parquet"
        for (stem in listOf("data_1300", "data_1300_02")) {
            val listed = listOf(24, 25, 26, 27).map { Frame.File(1000, name(it, stem)) }
            val plan = SyncPlanner.plan(
                thing,
                listed,
                archived = listOf(ArchivedIdentity(thing, name(24, stem), 1000, 1)),
                partials = mapOf(name(25, stem) to 400L),
                pruned = listOf(PrunedFile(thing, name(26, stem), 1000, 1, 5)),
            )
            assertEquals(listOf(FileSyncState.SYNCED, FileSyncState.PARTIAL, FileSyncState.REMOVED, FileSyncState.NOT_SYNCED), plan.entries.map { it.state }, stem)
            assertEquals(listOf(name(25, stem), name(27, stem)), plan.toDownload.map { it.name })
        }
    }

    @Test
    fun theFilesOfOneFolderSyncInTimeOrder() {
        val day = "thing=$thing/year=2026/month=10/day=24"
        val names = listOf("$day/data_1245.parquet", "$day/data_1300.parquet", "$day/data_1300_02.parquet", "$day/data_1315.parquet")
        val plan = SyncPlanner.plan(thing, names.reversed().map { Frame.File(1000, it) }, archived = emptyList())
        assertEquals(names, plan.toDownload.map { it.name })
    }

    @Test
    fun aDataFileWithoutASlotNameIsLeftOutAndCounted() {
        val day = "thing=$thing/year=2026/month=10/day=24"
        val old = "$day/data_1300_b41d37a48c04031e9397e28ce48c2f43_1-90-0.parquet"
        val undated = "thing=$thing/unsynced/boot=b41d/data_unsynced_b41d_0-26-0.parquet"
        val pruned = listOf(PrunedFile(thing, old, 1000, 1, 5))
        val plan = SyncPlanner.plan(thing, listOf(old, "$day/data_1300.parquet", undated).map { Frame.File(1000, it) }, emptyList(), pruned = pruned)
        assertEquals(listOf("$day/data_1300.parquet"), plan.entries.map { it.name })
        assertEquals(listOf("$day/data_1300.parquet"), plan.toDownload.map { it.name })
        assertEquals(listOf(old, undated), plan.ignored)
        // The device still lists it, so its removed record stays.
        assertTrue(plan.unlistedRemoved.isEmpty())
    }

    /** A board with STAC on lists `data_1300.json` beside each file. That is a good file, not a wrong name. */
    @Test
    fun aStacItemBesideADataFileIsNeitherAnEntryNorAWrongName() {
        val day = "thing=$thing/year=2026/month=10/day=24"
        val names = listOf("$day/data_1300.json", "$day/data_1300.parquet", "$day/data_1300_02.json", "$day/data_1300_02.parquet", "$day/data_1310.parquet")
        val plan = SyncPlanner.plan(thing, names.map { Frame.File(1000, it) }, archived = emptyList())
        assertEquals(listOf("$day/data_1300.parquet", "$day/data_1300_02.parquet"), plan.entries.map { it.name })
        assertEquals(listOf("$day/data_1310.parquet"), plan.ignored)
        assertEquals(listOf("$day/data_1300.json", "$day/data_1300_02.json"), plan.sidecars)
        assertEquals(3, plan.unread.size)
    }
}
