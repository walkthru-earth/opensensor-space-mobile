package space.opensensor.archive

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FileIdentityTest {
    private val thing = "53315f5f-cb85-4d8d-b623-d56266084189"
    private val name = "thing=$thing/year=2026/month=09/day=15/data_1000.parquet"
    private val sha = "ab".repeat(32)

    @Test
    fun theItemIdStartsWithTheDateOfItsFolder() {
        val day = "thing=$thing/year=2026/month=10/day=24"
        assertEquals("2026-10-24_data_1300", FileIdentity.itemIdOf("$day/data_1300.parquet"))
        assertEquals("2026-10-24_data_1300_02", FileIdentity.itemIdOf("$day/data_1300_02.parquet"))
        // Without its day a slot name is no id, and so no identity.
        assertNull(FileIdentity.itemIdOf("data_1300.parquet"))
        assertNull(FileIdentity.itemIdOf("$day/data_1300_b41d37a48c04031e9397e28ce48c2f43_0-59-1.parquet"), "an ignored name")
        assertNull(FileIdentity.of(thing, "data_1300.parquet", sha))
        assertNotEquals(FileIdentity.of(thing, "$day/data_1300.parquet", sha), FileIdentity.of(thing, "${day.replace("day=24", "day=25")}/data_1300.parquet", sha))
    }

    @Test
    fun theChecksumIsTheSha256Multihash() {
        assertEquals("1220$sha", FileIdentity.of(thing, name, sha)?.checksum)
    }

    @Test
    fun aRecordWithoutSha256HasNoIdentity() {
        assertNull(FileIdentity.of(thing, name, ""))
        assertNull(FileIdentity.of(thing, name, sha.uppercase()))
        assertNull(FileIdentity.of("", name, sha))
        assertFailsWith<IllegalArgumentException> { FileIdentity(thing, "a/b", sha) }
    }

    @Test
    fun aRecordHasTheIdentityOfItsPath() {
        val record = ArchiveRecord(thing, name, 10, 1, sha, syncedAtEpochMs = 1, sourceDevice = "ble")
        assertEquals(FileIdentity.of(thing, name, sha), record.identity)
        assertFalse(record.isUploaded)
        assertTrue(record.copy(uploadedAtEpochMs = 5).isUploaded)
    }

    @Test
    fun theDefaultSameFileNeedsTheSameSha256() = runTest {
        val index = InMemoryArchiveIndex()
        val record = ArchiveRecord(thing, name, 1000, crc32 = 1, sha256 = sha, syncedAtEpochMs = 1, sourceDevice = "ble")
        index.put(record)
        val identity = FileIdentity.of(thing, name, sha)!!
        assertEquals(record, index.sameFile(identity))
        val otherBytes = identity.copy(sha256 = "cd".repeat(32))
        assertNull(index.sameFile(otherBytes))
        assertFalse(index.markUploaded(otherBytes, atEpochMs = 9))
        assertNull(index.get(record.key)?.uploadedAtEpochMs)
        assertTrue(index.markUploaded(identity, atEpochMs = 9))
        assertEquals(9L, index.get(record.key)?.uploadedAtEpochMs)
    }
}
