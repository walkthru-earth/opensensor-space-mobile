package space.opensensor.data.history

import kotlinx.coroutines.test.runTest
import space.opensensor.archive.ArchiveRecord
import space.opensensor.data.history.parquet.ColumnValues
import space.opensensor.data.history.parquet.ParquetFile
import space.opensensor.data.history.parquet.ParquetLogicalType
import space.opensensor.data.history.parquet.ParquetType
import space.opensensor.data.history.parquet.ParquetWriter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** One de-duplication key for the tiers, the day chart and the daily file. */
class RowKeyTest {

    private val second = 1_000_000L
    private val t0 = 3_600L * second

    /** A small telemetry file. A null [boot] or [seq] leaves out the column, a null entry of [seq] is a null cell. */
    private fun file(utc: LongArray, seq: Array<Int?>?, boot: Long? = 7L): ParquetFile {
        val columns = buildList {
            add(ParquetWriter.Column(UtcColumns.EVENT_US, ParquetType.INT64, timestampUtc = ParquetLogicalType.TimeUnit.MICROS))
            if (boot != null) add(ParquetWriter.Column(BOOT_ID_COLUMN, ParquetType.INT64))
            if (seq != null) add(ParquetWriter.Column(ParquetIndexer.SEQ, ParquetType.INT32))
            add(ParquetWriter.Column("imu_temperature_c", ParquetType.FLOAT))
        }
        val values = buildList {
            add(ColumnValues.Int64(utc, null))
            if (boot != null) add(ColumnValues.Int64(LongArray(utc.size) { boot }, null))
            if (seq != null) add(ColumnValues.Int32(IntArray(seq.size) { seq[it] ?: 0 }, BooleanArray(seq.size) { seq[it] != null }))
            add(ColumnValues.Float32(FloatArray(utc.size) { 40f }, null))
        }
        return ParquetFile.wrap(writeParquet(columns, values))
    }

    private fun hourRows(vararg files: ParquetFile): Int {
        val agg = Aggregator("thing", setOf(Resolution.HOUR), templates = CoreS3Files)
        files.forEach { agg.add(it) }
        return agg.buckets().sumOf { it.rows }
    }

    private suspend fun dayRows(vararg files: ParquetFile): Int {
        val sources = files.mapIndexed { n, f ->
            DailyParquetSource(ArchiveRecord("thing", "f$n.parquet", 1, 1, "sha-$n", 1, "d", utcRows = f.numRows, firstUtcNs = t0 * 1_000, lastUtcNs = t0 * 1_000)) { f }
        }
        return DailyParquetBuilder.build("thing", 0, sources, MemorySink(), nowEpochS = 0)!!.rows
    }

    private val threeRows = longArrayOf(t0, t0 + 10 * second, t0 + 20 * second)

    @Test
    fun `a sequence identifies the row of one boot`() {
        assertEquals(RowKey(1, 5), RowKey.of(1, 5))
        assertNotEquals(RowKey.of(1, 5), RowKey.of(2, 5))
    }

    /** Firmware decision 0008. Two boots may use the same numbers, and one file synced twice counts once. */
    @Test
    fun `two boots with the same sequence keep all rows and the same file twice gives each row once`() = runTest {
        val seq = arrayOf<Int?>(1, 2, 3)
        for (rows in listOf<suspend (Array<out ParquetFile>) -> Int>({ hourRows(*it) }, { dayRows(*it) })) {
            assertEquals(6, rows(arrayOf(file(threeRows, seq, boot = 1L), file(threeRows, seq, boot = 2L))))
            assertEquals(3, rows(arrayOf(file(threeRows, seq), file(threeRows, seq))))
        }
    }

    @Test
    fun `cleared keys are forgotten and the set works again`() {
        val keys = RowKeys()
        for (i in 0L until 5_000L) assertTrue(keys.firstSight(7L, i))
        assertFalse(keys.firstSight(7L, 42L))
        keys.clear()
        assertEquals(0, keys.size)
        assertEquals(RowKeys().capacity, keys.capacity, "the arrays are freed too")
        for (i in 0L until 5_000L) assertTrue(keys.firstSight(7L, i))
        assertFalse(keys.firstSight(7L, 42L))
        assertEquals(5_000, keys.size)
    }

    /** Without a boot nothing says two rows are one, so every row stays, also at equal numbers and times. */
    @Test
    fun `a file with no boot_id loses no row`() = runTest {
        val seq = arrayOf<Int?>(1, 2, 3)
        for (rows in listOf<suspend (Array<out ParquetFile>) -> Int>({ hourRows(*it) }, { dayRows(*it) })) {
            assertEquals(6, rows(arrayOf(file(threeRows, seq, boot = null), file(threeRows, seq, boot = null))))
            assertEquals(6, rows(arrayOf(file(threeRows, seq), file(threeRows, seq, boot = null))))
        }
        // A file of one boot with one number on every row, as a missing column would read when it counted as 0.
        assertEquals(3, hourRows(file(threeRows, arrayOf(0, 0, 0), boot = null)))
        assertNull(RowKey.of(null, 5))
    }

    @Test
    fun `a row without a sequence is never a repeat`() {
        assertNull(RowKey.of(1, null))
        assertEquals(6, hourRows(file(threeRows, null), file(threeRows, null)))
        assertEquals(6, hourRows(file(threeRows, arrayOf(null, null, null)), file(threeRows, arrayOf(null, null, null))))
    }

    @Test
    fun `a sequence with its top bit set is one row like any other`() {
        val seq = arrayOf<Int?>(Int.MAX_VALUE, Int.MIN_VALUE, -1)
        assertEquals(3, hourRows(file(threeRows, seq), file(threeRows, seq)))
    }

    @Test
    fun `the hashed set keeps every distinct key when every hash collides`() {
        val keys = RowKeys { _, _ -> 42L }
        // Keys that differ in one field only, so a hash match alone would wrongly drop them.
        val distinct = listOf(RowKey(1, 5), RowKey(2, 5), RowKey(1, 6), RowKey(5, 1), RowKey(0, 0))
        for (k in distinct) assertTrue(keys.firstSight(k.boot, k.sequence), "$k is new")
        for (k in distinct) assertFalse(keys.firstSight(k.boot, k.sequence), "$k was seen")
        assertEquals(distinct.size, keys.size)
    }

    @Test
    fun `the hashed set agrees with a set of RowKey objects through growth and collisions`() {
        // A weak hash makes long probe chains, the table grows past its first capacity many times.
        val keys = RowKeys { boot, seq -> (boot xor seq) and 0xff }
        val reference = HashSet<RowKey>()
        var x = 12345L
        repeat(20_000) {
            x = x * 6364136223846793005L + 1442695040888963407L
            val k = RowKey((x ushr 56) and 15, (x ushr 40) and 0x3ff)
            assertEquals(reference.add(k), keys.firstSight(k.boot, k.sequence), "$k")
        }
        assertEquals(reference.size, keys.size)
    }

    @Test
    fun `equal keys hash equally`() {
        assertEquals(RowKey.hash(1, 3), RowKey.hash(1, 3))
        assertNotEquals(RowKey.hash(1, 3), RowKey.hash(3, 1))
    }
}
