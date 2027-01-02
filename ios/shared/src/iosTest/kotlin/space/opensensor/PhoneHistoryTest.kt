@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package space.opensensor

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import space.opensensor.archive.ArchiveRecord
import space.opensensor.archive.IosArchiveStore
import space.opensensor.data.archive.IosArchiveDatabase
import space.opensensor.data.history.CellTrackReader
import space.opensensor.data.history.HistorySeriesReader
import space.opensensor.history.HistoryUiState
import space.opensensor.history.SensorName
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** What the iOS app hands to the shared History, for the whole phone and for one sensor. */
class PhoneHistoryTest {
    private val base = NSTemporaryDirectory().trimEnd('/') + "/phone-history-" + NSUUID().UUIDString()
    private val store = IosArchiveStore("$base/SensorArchive", "$base/archive-partial", Dispatchers.Default)
    private val database = IosArchiveDatabase(store, "$base/database")
    private val kitchen = KnownRecord("11111111-1111-1111-1111-111111111111", "Kitchen", "st-new", "aabbccddeeff", 20, olderThings = listOf("st-old"))

    @AfterTest
    fun cleanUp() {
        database.close()
        NSFileManager.defaultManager.removeItemAtPath(base, null)
    }

    private class Saved(private val records: List<KnownRecord>) : KnownRecordStorage {
        override suspend fun load() = Result.success(records)
        override fun save(records: List<KnownRecord>) = Unit
        override suspend fun forget(peripheral: String) = Unit
        override suspend fun things(peripheral: String) = emptyList<String>()
    }

    private fun history(address: String): HistoryUiState = runBlocking {
        val index = database.index
        listOf("st-old", "st-new", "st-other").forEachIndexed { i, thing ->
            index.put(ArchiveRecord(thing, "a.parquet", 1, 1, "s", 1, "d", indexedAtEpochMs = 1, purpose = "telemetry", utcRows = 1, firstUtcNs = i + 1L, lastUtcNs = i + 1L))
        }
        val devices = DevicesBridge(CompanionState(), emptyFlow(), Saved(listOf(kitchen)), { 5 }, {}, {}, {}, { _, _ -> }, { _, _ -> })
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val controller = historyController(address, devices, scope, HistorySeriesReader(store, index, database.tiers, gate = database.gate), database.tiers, index, CellTrackReader(store, index, Dispatchers.Default, database.gate))
            withTimeout(20_000) { controller.state.first { !it.initializing && it.things.size > 1 } }
        } finally {
            // A reader still in SQLite when the database closes would crash the process.
            scope.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test
    fun theWholePhoneIsSeveralSensorsWithTheirSavedNames() {
        val state = history(PHONE_ARCHIVE)
        assertEquals(listOf("st-old", "st-new", "st-other"), state.things)
        assertEquals(mapOf<String, String?>("st-old" to null, "st-new" to null, "st-other" to null), state.boards, "different sensors, not generations of one")
        assertEquals(mapOf("st-old" to SensorName("Kitchen", earlier = true), "st-new" to SensorName("Kitchen")), state.sensorNames)
    }

    @Test
    fun oneSensorShowsItsGenerationsAndThenTheOthers() {
        val state = history(kitchen.peripheral)
        assertEquals(listOf("st-new", "st-old", "st-other"), state.things)
        assertEquals("st-new", state.thing)
    }

    @Test
    fun aThingInUseIsNeverEarlierThroughAnotherRecord() {
        val moved = KnownRecord("22222222-2222-2222-2222-222222222222", "Porch", "st-porch", "112233445566", 30, olderThings = listOf("st-new"))
        assertEquals(SensorName("Kitchen"), sensorNames(listOf(kitchen, moved))["st-new"])
        val called = sensorNames(listOf(kitchen), mapOf(kitchen.peripheral.lowercase() to "Bedroom"))
        assertEquals(mapOf("st-old" to SensorName("Bedroom", earlier = true), "st-new" to SensorName("Bedroom")), called)
    }
}
