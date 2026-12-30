package space.opensensor.data.local.database

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The name of a sensor whose hardware id was pinned again after a reflash. */
class KnownDeviceRepinTest {
    private val address = "aa:bb:cc:dd:ee:01"

    private suspend fun KnownDeviceDao.savedUnder(name: String?, lastConnectedEpochMs: Long? = 1) =
        upsert(KnownDevice(address, name, "thing", "aabbccddeeff", "1.0", 1, lastConnectedEpochMs, autoSync = true))

    private suspend fun KnownDeviceDao.repin(linkName: String?) =
        recordRepinnedConnection(address, linkName, "thing", "ffeeddccbbaa", "1.1", 5)

    @Test
    fun aNameAScanSavesRightBeforeTheWriteStays() = runTest {
        val db = inMemoryAppDatabase()
        try {
            val devices = db.knownDeviceDao()
            devices.savedUnder("OS-old")
            // The owner read the row here before, and a scan saves the new name before the connection is written.
            devices.touch(address, "OS-new", 3)
            devices.repin("OS-old")
            assertEquals(KnownDevice(address, "OS-new", "thing", "ffeeddccbbaa", "1.1", 5, 5, autoSync = true), devices.get(address))
        } finally {
            db.close()
        }
    }

    @Test
    fun theNameOfTheLinkReplacesOneNoScanHeard() = runTest {
        val db = inMemoryAppDatabase()
        try {
            val devices = db.knownDeviceDao()
            devices.savedUnder("OS-old")
            devices.repin("OS-new")
            assertEquals("OS-new", devices.get(address)?.name)
            // Both times are equal again after the write, so the next one replaces the name too.
            devices.repin("OS-newer")
            assertEquals("OS-newer", devices.get(address)?.name)
            devices.repin(null)
            assertEquals("OS-newer", devices.get(address)?.name, "a link without a name keeps the saved one")
        } finally {
            db.close()
        }
    }

    @Test
    fun aRowThatNeverConnectedKeepsItsNameAndAMissingNameIsFilled() = runTest {
        val db = inMemoryAppDatabase()
        try {
            val devices = db.knownDeviceDao()
            devices.savedUnder("OS-scanned", lastConnectedEpochMs = null)
            devices.repin("OS-link")
            assertEquals("OS-scanned", devices.get(address)?.name)
            devices.delete(address)
            devices.savedUnder(null, lastConnectedEpochMs = null)
            devices.repin("OS-link")
            assertEquals("OS-link", devices.get(address)?.name)
        } finally {
            db.close()
        }
    }
}
