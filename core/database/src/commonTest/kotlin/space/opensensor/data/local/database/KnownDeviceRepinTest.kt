package space.opensensor.data.local.database

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The write of a sensor whose hardware id was pinned again after a reflash. `SensorName` picks the name. */
class KnownDeviceRepinTest {
    private val address = "aa:bb:cc:dd:ee:01"

    private fun row(name: String?) = KnownDevice(address, name, "thing", "aabbccddeeff", "1.0", 1, 1, autoSync = true)

    private fun repinned(name: String?) = KnownDevice(address, name, "thing", "ffeeddccbbaa", "1.1", 5, 5, autoSync = true)

    /** The name was read as [saved], [meanwhile] ran, and then the connection is written with [name]. */
    private fun written(saved: String?, name: String?, expected: String?, meanwhile: suspend KnownDeviceDao.() -> Unit = {}) = runTest {
        val db = inMemoryAppDatabase()
        try {
            val devices = db.knownDeviceDao()
            devices.upsert(row(saved))
            devices.meanwhile()
            devices.recordRepinnedConnection(address, saved, name, "thing", "ffeeddccbbaa", "1.1", 5)
            assertEquals(repinned(expected), devices.get(address))
        } finally {
            db.close()
        }
    }

    @Test
    fun theNewNameReplacesTheOneThatWasRead() = written("OS-eeff", "OS-bbaa", "OS-bbaa")

    @Test
    fun aNameAScanSavesRightBeforeTheWriteStays() = written("OS-eeff", "XY-bbaa", "OS-bbaa") { touch(address, "OS-bbaa", 3) }

    @Test
    fun aScanThatHeardNoNameDoesNotStopTheWrite() = written("OS-eeff", "OS-bbaa", "OS-bbaa") { touch(address, null, 3) }

    @Test
    fun aMissingNameIsFilled() = written(null, "OS-bbaa", "OS-bbaa")

    @Test
    fun aNameAScanFillsRightBeforeTheWriteStays() = written(null, "XY-bbaa", "OS-bbaa") { touch(address, "OS-bbaa", 3) }

    @Test
    fun withoutANameTheSavedOneStays() = written("Kitchen", null, "Kitchen")
}
