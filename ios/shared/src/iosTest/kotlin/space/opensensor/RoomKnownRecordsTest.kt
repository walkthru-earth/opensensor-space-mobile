package space.opensensor

import androidx.room.Room
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import space.opensensor.data.local.database.AppDatabase
import space.opensensor.data.local.database.KnownDevice
import space.opensensor.data.local.database.KnownDeviceDao
import space.opensensor.data.local.database.ThingEpoch
import space.opensensor.data.local.database.ThingEpochDao
import space.opensensor.storage.DatabaseGate
import space.opensensor.storage.DatabaseState
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The iOS known records in Room. Only Forget drops a sensor's row and its thing epochs (#351, #394). */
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
        assertEquals(listOf("st-old"), records.load().getOrThrow().single { it.peripheral == kitchen }.olderThings)

        // Forget the kitchen sensor, then enroll it again on a new thing.
        records.forget(kitchen.lowercase())
        assertEquals(null, db.knownDeviceDao().get(kitchen))
        assertEquals(emptyList(), db.thingEpochDao().forDevice(kitchen))
        records.write(
            listOf(
                KnownRecord(kitchen, "Kitchen", "st-again", "aabbccddeeff", 30),
                KnownRecord(porch, "Porch", "st-porch", "112233445566", 10, olderThings = listOf("st-porch-old")),
            ),
        )

        val loaded = records.load().getOrThrow().associateBy { it.peripheral }
        assertEquals(emptyList(), loaded.getValue(kitchen).olderThings)
        assertEquals(listOf("st-porch-old"), loaded.getValue(porch).olderThings, "a sensor still on the list keeps its epochs")
    }

    @Test
    fun aFailedReadThenASaveKeepsEveryRowAndEpoch() = runBlocking {
        records.write(
            listOf(
                KnownRecord(kitchen, "Kitchen", "st-new", "aabbccddeeff", 20, olderThings = listOf("st-old")),
                KnownRecord(porch, "Porch", "st-porch", "112233445566", 10),
            ),
        )
        val unreadable = object : KnownDeviceDao by db.knownDeviceDao() {
            override suspend fun allByLastConnected(): List<KnownDevice> = error("disk")
        }
        val failing = RoomKnownRecords(unreadable, db.thingEpochDao())
        assertTrue(failing.load().isFailure, "a failed read is a failure, never an empty list")

        // The app goes on with an empty list and saves the one sensor it opens next, through a read that works now.
        records.write(listOf(KnownRecord(porch, "Porch", "st-porch", "112233445566", 30)))

        val loaded = records.load().getOrThrow().associateBy { it.peripheral }
        assertEquals(setOf(kitchen, porch), loaded.keys, "the kitchen row survives a save that did not name it")
        assertEquals(listOf("st-old"), loaded.getValue(kitchen).olderThings, "and so do its epochs")
    }

    @Test
    fun aRowTheReadLeavesOutSurvivesTheNextSave() = runBlocking {
        // A row without a valid hardware id is left out of the read, a partial read.
        db.knownDeviceDao().upsert(KnownDevice(kitchen, "Kitchen", "st-kitchen", "not-hex", null, 5, 5))
        val read = records.load().getOrThrow()
        assertTrue(read.none { it.peripheral == kitchen })
        records.write(read + KnownRecord(porch, "Porch", "st-porch", "112233445566", 10))

        assertEquals("not-hex", db.knownDeviceDao().get(kitchen)?.deviceId)
    }

    @Test
    fun aSaveAfterAFailedReadKeepsTheStoredHardwareId() = runBlocking {
        records.write(listOf(KnownRecord(kitchen, "Kitchen", "st-a", "aabbccddeeff", 10)))
        val unreadable = object : KnownDeviceDao by db.knownDeviceDao() {
            override suspend fun allByLastConnected(): List<KnownDevice> = error("disk")
        }
        val failing = RoomKnownRecords(unreadable, db.thingEpochDao())
        assertTrue(failing.load().isFailure)

        // With no saved record to compare, the bridge let a changed hardware id open (#407).
        failing.write(listOf(KnownRecord(kitchen, "Kitchen", "st-a", "112233445566", 20)))
        assertEquals("aabbccddeeff", db.knownDeviceDao().get(kitchen)?.deviceId, "the next start still checks the saved id")

        // A store that read the row may pin a new id, the reflash that salts it (#172).
        val reading = RoomKnownRecords(db.knownDeviceDao(), db.thingEpochDao())
        assertEquals(listOf(kitchen), reading.load().getOrThrow().map { it.peripheral })
        reading.write(listOf(KnownRecord(kitchen, "Kitchen", "st-a", "112233445566", 30)))
        assertEquals("112233445566", db.knownDeviceDao().get(kitchen)?.deviceId)

        // A sensor new to the store is saved with its id.
        failing.write(listOf(KnownRecord(porch, "Porch", "st-porch", "665544332211", 40)))
        assertEquals("665544332211", db.knownDeviceDao().get(porch)?.deviceId)

        // That save vouches for the id it wrote, so the same store may pin a new one later in the session.
        failing.write(listOf(KnownRecord(porch, "Porch", "st-porch", "0a0b0c0d0e0f", 50)))
        assertEquals("0a0b0c0d0e0f", db.knownDeviceDao().get(porch)?.deviceId)
    }

    @Test
    fun aReadThatFailsPartwayVouchesForNoRow() = runBlocking {
        records.write(
            listOf(
                KnownRecord(kitchen, "Kitchen", "st-kitchen", "aabbccddeeff", 20),
                KnownRecord(porch, "Porch", "st-porch", "112233445566", 10),
            ),
        )
        // The first row reads, the second throws, whichever comes first.
        var calls = 0
        val breaking = object : ThingEpochDao by db.thingEpochDao() {
            override suspend fun forDevice(address: String): List<ThingEpoch> {
                if (++calls > 1) error("disk")
                return db.thingEpochDao().forDevice(address)
            }
        }
        val failing = RoomKnownRecords(db.knownDeviceDao(), breaking)
        assertTrue(failing.load().isFailure)

        // The bridge listed nothing, so a changed hardware id at either sensor must not replace the saved one.
        failing.write(
            listOf(
                KnownRecord(kitchen, "Kitchen", "st-kitchen", "010203040506", 30),
                KnownRecord(porch, "Porch", "st-porch", "060504030201", 30),
            ),
        )
        assertEquals("aabbccddeeff", db.knownDeviceDao().get(kitchen)?.deviceId)
        assertEquals("112233445566", db.knownDeviceDao().get(porch)?.deviceId)
    }

    @Test
    fun theStoreListsEveryThingOfASensorWhateverTheReadSaw() = runBlocking {
        records.write(listOf(KnownRecord(kitchen, "Kitchen", "st-new", "aabbccddeeff", 20, olderThings = listOf("st-mid", "st-old"))))
        val unreadable = object : KnownDeviceDao by db.knownDeviceDao() {
            override suspend fun allByLastConnected(): List<KnownDevice> = error("disk")
        }
        val failing = RoomKnownRecords(unreadable, db.thingEpochDao())
        assertTrue(failing.load().isFailure)

        assertEquals(setOf("st-new", "st-mid", "st-old"), failing.things(kitchen.lowercase()).toSet())
        assertEquals(emptyList(), failing.things(porch))
    }

    @Test
    fun whileTheDatabaseCannotOpenASensorIsRefusedAndNothingIsSaved() = runBlocking {
        db.knownDeviceDao().upsert(KnownDevice(kitchen, "Kitchen", "st-kitchen", "aabbccddeeff", null, 20, 20))
        var broken = true
        val gate = DatabaseGate(open = { if (broken) error("cannot open") })
        val bridge = DevicesBridge(
            CompanionState(), emptyFlow(), RoomKnownRecords(db.knownDeviceDao(), db.thingEpochDao(), gate::awaitOpen),
            { 30 }, {}, {}, {}, {}, { _, _ -> }, { _, _ -> },
            forgetScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )
        gate.state.first { it is DatabaseState.Failed }
        assertEquals(false, bridge.sensorOpened(porch, "Porch", "st-porch", "112233445566").accepted)
        assertEquals(listOf(kitchen), db.knownDeviceDao().allByLastConnected().map { it.address })

        broken = false
        gate.tryOpen()
        withTimeout(10_000) { bridge.known.first { it.isNotEmpty() } }
        assertEquals(listOf(kitchen), bridge.known.value.map { it.peripheral })
    }
}
