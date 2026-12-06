package space.opensensor

import androidx.room.Room
import kotlinx.coroutines.runBlocking
import space.opensensor.data.local.database.AppDatabase
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The iOS known records in Room. Forget drops a sensor's row and its thing epochs (#351). */
class RoomKnownRecordsTest {
    private val db = AppDatabase.configured(Room.inMemoryDatabaseBuilder<AppDatabase>())
    private val records = RoomKnownRecords(db.knownDeviceDao(), db.thingEpochDao())
    private val kitchen = "AAAA-0001"
    private val porch = "BBBB-0002"

    @AfterTest
    fun close() = db.close()

    @Test
    fun aSensorEnrolledAgainAfterForgetListsNoOlderThings() = runBlocking {
        records.write(
            listOf(
                KnownRecord(kitchen, "Kitchen", "st-new", "aabbccddeeff", 20, olderThings = listOf("st-old")),
                KnownRecord(porch, "Porch", "st-porch", "112233445566", 10, olderThings = listOf("st-porch-old")),
            ),
        )
        assertEquals(listOf("st-old"), records.load().single { it.peripheral == kitchen }.olderThings)

        // Forget the kitchen sensor, then enroll it again on a new thing.
        records.write(listOf(KnownRecord(porch, "Porch", "st-porch", "112233445566", 10, olderThings = listOf("st-porch-old"))))
        assertEquals(emptyList(), db.thingEpochDao().forDevice(kitchen))
        records.write(
            listOf(
                KnownRecord(kitchen, "Kitchen", "st-again", "aabbccddeeff", 30),
                KnownRecord(porch, "Porch", "st-porch", "112233445566", 10, olderThings = listOf("st-porch-old")),
            ),
        )

        val loaded = records.load().associateBy { it.peripheral }
        assertEquals(emptyList(), loaded.getValue(kitchen).olderThings)
        assertEquals(listOf("st-porch-old"), loaded.getValue(porch).olderThings, "a sensor still on the list keeps its epochs")
    }
}
