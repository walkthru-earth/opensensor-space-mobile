package space.opensensor.data.local.database

import androidx.room3.executeSQL
import androidx.room3.useWriterConnection
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNull

/** [KnownDeviceDao.forget] drops a sensor's `known_device` row and its epochs together (#351, #394). */
class ThingEpochForgetTest {
    private val kitchen = "AA:00:00:00:00:01"
    private val porch = "AA:00:00:00:00:02"

    private fun device(address: String, thing: String) = KnownDevice(address, "Sensor", thing, "aabbccddeeff", "1.0", 1, 1)

    private fun epoch(address: String, thing: String, at: Long) = ThingEpoch(address, thing, "aabbccddeeff", at, true)

    @Test
    fun forgettingASensorDropsOnlyItsEpochs() = runTest {
        val db = inMemoryAppDatabase()
        try {
            val devices = db.knownDeviceDao()
            val epochs = db.thingEpochDao()
            devices.upsert(device(kitchen, "thing-new"))
            devices.upsert(device(porch, "thing-porch"))
            epochs.recordIfAbsent(epoch(kitchen, "thing-old", 1))
            epochs.recordIfAbsent(epoch(kitchen, "thing-new", 2))
            epochs.recordIfAbsent(epoch(porch, "thing-porch", 3))

            devices.forget(kitchen)

            assertNull(devices.get(kitchen))
            assertEquals(emptyList(), epochs.forDevice(kitchen))
            assertEquals("thing-porch", devices.get(porch)?.thing)
            assertEquals(listOf("thing-porch"), epochs.forDevice(porch).map { it.thing })
        } finally {
            db.close()
        }
    }

    @Test
    fun forgetDropsEpochsThatHaveNoRow() = runTest {
        val db = inMemoryAppDatabase()
        try {
            val epochs = db.thingEpochDao()
            // A connect cancelled after the epoch write and before the row insert leaves this orphan.
            epochs.recordIfAbsent(epoch(kitchen, "thing-orphan", 1))

            db.knownDeviceDao().forget(kitchen)

            assertEquals(emptyList(), epochs.forDevice(kitchen))
        } finally {
            db.close()
        }
    }

    @Test
    fun aForgetThatFailsHalfwayKeepsTheRowAndItsEpochs() = runTest {
        val db = inMemoryAppDatabase()
        try {
            val devices = db.knownDeviceDao()
            val epochs = db.thingEpochDao()
            devices.upsert(device(kitchen, "thing-new"))
            epochs.recordIfAbsent(epoch(kitchen, "thing-old", 1))
            // The epoch delete fails after the row delete ran, as a full disk or an I/O error would.
            db.useWriterConnection { it.executeSQL("CREATE TRIGGER hold_epochs BEFORE DELETE ON thing_epoch BEGIN SELECT RAISE(ABORT, 'held'); END") }

            assertFails { devices.forget(kitchen) }

            assertEquals("thing-new", devices.get(kitchen)?.thing, "the row stays, so the sensor is still listed and Forget can run again")
            assertEquals(listOf("thing-old"), epochs.forDevice(kitchen).map { it.thing })
        } finally {
            db.close()
        }
    }

    /** An upsert of an existing row is in `ThingEpochUpsertTest` on iOS, see there why. */
    @Test
    fun savingAKnownSensorAgainKeepsItsEpochs() = runTest {
        val db = inMemoryAppDatabase()
        try {
            val devices = db.knownDeviceDao()
            val epochs = db.thingEpochDao()
            devices.upsert(device(kitchen, "thing-old"))
            epochs.recordIfAbsent(epoch(kitchen, "thing-old", 1))

            devices.recordConnection(kitchen, "Kitchen", "thing-new", "aabbccddeeff", "1.1", 5)
            devices.touch(kitchen, null, 6)
            devices.insertIfAbsent(device(kitchen, "thing-other"))

            assertEquals("thing-new", devices.get(kitchen)?.thing)
            assertEquals(listOf("thing-old"), epochs.forDevice(kitchen).map { it.thing })
        } finally {
            db.close()
        }
    }
}
