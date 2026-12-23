package space.opensensor.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DataFileNameTest {
    private val day = "thing=3f2b9c1e-6a7d-4e58-9b1c-2d4f6a8e0c13/year=2026/month=10/day=24"
    private val boot = "data_1300_0f3a9c2e5b7d41e8a6c3f0b2d9e4a713_2881-2970-0.parquet"

    @Test
    fun aSlotNameIsTheStartOfAQuarterHourAndANumberFrom2To99() {
        for (name in listOf("data_0000.parquet", "data_1300.parquet", "data_2345.parquet", "data_1300_02.parquet", "data_1300_10.parquet", "data_1300_99.parquet")) {
            assertTrue(DataFileName.isSlot(name), name)
            assertTrue(DataFileName.isSlot("$day/$name"), name)
            assertFalse(DataFileName.isIgnored(name), name)
        }
        for (name in listOf("data_1310.parquet", "data_2400.parquet", "data_1300_01.parquet", "data_1300_00.parquet", "data_1300_2.parquet", "data_1300_100.parquet", "data_1300.json", "data_1300.partial", "day.parquet", boot)) {
            assertFalse(DataFileName.isSlot(name), name)
        }
    }

    @Test
    fun aDataFileWithAnyOtherNameIsIgnored() {
        for (name in listOf(boot, "data_1310.parquet", "data_1300_01.parquet", "data_0000_17_1-64-64.parquet")) {
            assertTrue(DataFileName.isIgnored(name), name)
            assertTrue(DataFileName.isIgnored("$day/$name"), name)
        }
        for (name in listOf("day.parquet", "bench_lz4.parquet", "legacy-parquet/readings.parquet")) assertFalse(DataFileName.isIgnored(name), name)
    }

    @Test
    fun aStacItemBesideADataFileIsASidecar() {
        for (name in listOf("data_1300.json", "$day/data_1300_02.json")) {
            assertTrue(DataFileName.isSidecar(name), name)
            assertTrue(DataFileName.isIgnored(name), name)
        }
        for (name in listOf("data_1300.parquet", "data_1310.json", "collection.json", boot)) assertFalse(DataFileName.isSidecar(name), name)
    }

    @Test
    fun onlyAFurtherFileOfASlotHasANumber() {
        assertNull(DataFileName.furtherFile("$day/data_1300.parquet"))
        assertEquals(2, DataFileName.furtherFile("$day/data_1300_02.parquet"))
        assertEquals(99, DataFileName.furtherFile("data_1300_99.parquet"))
        assertNull(DataFileName.furtherFile(boot))
    }

    @Test
    fun namesInByteOrderAreInTimeOrder() {
        val inTime = listOf("data_1300.parquet", "data_1300_02.parquet", "data_1300_10.parquet", "data_1315.parquet")
        assertEquals(inTime, inTime.shuffled().sorted())
    }
}
