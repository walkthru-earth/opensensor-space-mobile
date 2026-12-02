package space.opensensor.data.local.database

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Forget deletes a `known_device` row, and its `thing_epoch` rows go with it on both phones (#351). */
class ForgetDropsThingEpochsTest {
    private fun device(address: String, thing: String) = KnownDevice(address, "Sensor", thing, "aabbccddeeff", "1.0", 1, 1)

    private fun epoch(address: String, thing: String, at: Long) = ThingEpoch(address, thing, "aabbccddeeff", at, true)

    @Test
    fun forgettingASensorDropsOnlyItsEpochs() = runTest {
        val db = inMemoryAppDatabase()
        try {
            val devices = db.knownDeviceDao()
            val epochs = db.thingEpochDao()
            devices.upsert(device("AA:00:00:00:00:01", "thing-new"))
            devices.upsert(device("AA:00:00:00:00:02", "thing-porch"))
            epochs.recordIfAbsent(epoch("AA:00:00:00:00:01", "thing-old", 1))
            epochs.recordIfAbsent(epoch("AA:00:00:00:00:01", "thing-new", 2))
            epochs.recordIfAbsent(epoch("AA:00:00:00:00:02", "thing-porch", 3))

            devices.delete("AA:00:00:00:00:01")

            assertEquals(emptyList(), epochs.forDevice("AA:00:00:00:00:01"))
            assertEquals(listOf("thing-porch"), epochs.forDevice("AA:00:00:00:00:02").map { it.thing })
        } finally {
            db.close()
        }
    }

    @Test
    fun anUpdatedSensorKeepsItsEpochs() = runTest {
        val db = inMemoryAppDatabase()
        try {
            val devices = db.knownDeviceDao()
            val epochs = db.thingEpochDao()
            devices.upsert(device("AA:00:00:00:00:01", "thing-old"))
            epochs.recordIfAbsent(epoch("AA:00:00:00:00:01", "thing-old", 1))

            devices.recordConnection("AA:00:00:00:00:01", "Kitchen", "thing-new", "aabbccddeeff", "1.1", 5)
            devices.touch("AA:00:00:00:00:01", null, 6)
            devices.insertIfAbsent(device("AA:00:00:00:00:01", "thing-other"))

            assertEquals(listOf("thing-old"), epochs.forDevice("AA:00:00:00:00:01").map { it.thing })
        } finally {
            db.close()
        }
    }
}
