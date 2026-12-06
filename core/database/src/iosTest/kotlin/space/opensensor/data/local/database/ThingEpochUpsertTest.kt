package space.opensensor.data.local.database

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * iOS saves every known sensor with an upsert of its existing row, and that save keeps the epochs.
 * Only Forget drops them (#351). This runs on iOS only. On the Android host the stubbed
 * `android.database.SQLException` has no message, so Room cannot tell a conflict and the upsert throws.
 */
class ThingEpochUpsertTest {
    @Test
    fun upsertingAnExistingSensorKeepsItsEpochs() = runTest {
        val db = inMemoryAppDatabase()
        try {
            val devices = db.knownDeviceDao()
            val epochs = db.thingEpochDao()
            val kitchen = "AA:00:00:00:00:01"
            devices.upsert(KnownDevice(kitchen, "Sensor", "thing-old", "aabbccddeeff", "1.0", 1, 1))
            epochs.recordIfAbsent(ThingEpoch(kitchen, "thing-old", "aabbccddeeff", 1, true))

            devices.upsert(KnownDevice(kitchen, "Kitchen", "thing-new", "aabbccddeeff", "1.1", 5, 5))

            assertEquals("thing-new", devices.get(kitchen)?.thing)
            assertEquals(listOf("thing-old"), epochs.forDevice(kitchen).map { it.thing })
        } finally {
            db.close()
        }
    }
}
