package space.opensensor.publicfeed

import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import space.opensensor.data.history.parquet.ColumnValues
import space.opensensor.data.history.parquet.MemoryRangeSource
import space.opensensor.data.history.parquet.ParquetSink
import space.opensensor.data.history.parquet.ParquetType
import space.opensensor.data.history.parquet.ParquetWriter
import space.opensensor.publicfeed.OpenAqFixture.ACCRA
import space.opensensor.publicfeed.OpenAqFixture.CAIRO
import space.opensensor.publicfeed.OpenAqFixture.LAGOS
import space.opensensor.publicfeed.OpenAqFixture.NAIROBI
import space.opensensor.publicfeed.OpenAqFixture.endOf
import space.opensensor.publicfeed.OpenAqFixture.oct
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** [ParquetFeedReader] over the daily layout of the OpenAQ aggregates, through a [MemoryRangeSource]. */
class DailyFeedReaderTest {
    private val bytes = fixtureBytes(OpenAqFixture.CELLS)

    private fun source() = MemoryRangeSource(bytes, OpenAqFixture.CELLS)

    @Test
    fun `every daily row keeps its date and its things and null stays null`() = runTest {
        val table = ParquetFeedReader().readCells(source(), ranges = null)
        assertEquals("1d", table.info.window)
        assertEquals(5, table.info.h3Res)
        assertEquals(listOf("pm25", "pm10", "pm1", "no2", "temperature", "humidity", "um003"), table.info.properties.map { it.id })
        assertEquals(13, table.rows.size)
        assertEquals(table.rows.sortedWith(compareBy({ it.h3 }, { it.date })), table.rows)
        assertTrue(table.rows.all { it.date != null && it.updatedEpochMs == endOf(it.date) })
        assertEquals(listOf(CAIRO, LAGOS, ACCRA, NAIROBI), table.rows.map { it.h3 }.distinct())

        val cairo = table.rows.single { it.h3 == CAIRO && it.date == oct(5) }
        assertEquals(3, cairo.devices)
        assertEquals(mapOf("pm25" to CellStat(3, 50.0, 35.0, 70.0), "temperature" to CellStat(3, 28.0, 22.0, 33.0)), cairo.stats)
        // One thing is a valid public cell.
        assertEquals(1, table.rows.single { it.h3 == ACCRA && it.date == LocalDate(2026, 9, 29) }.devices)
        // A day with things but nothing measured has no stats, never zeros.
        val empty = table.rows.single { it.h3 == NAIROBI && it.date == oct(8) }
        assertEquals(4, empty.devices)
        assertTrue(empty.stats.isEmpty())
        assertTrue(table.rows.filter { it.h3 == LAGOS }.all { it.mean("pm25") == null && it.mean("humidity") != null })
    }

    @Test
    fun `a day range keeps only rows inside it`() = runTest {
        val table = ParquetFeedReader().readCells(source(), ranges = null, days = oct(2)..oct(8))
        assertEquals(9, table.rows.size)
        assertTrue(table.rows.all { it.date!! in oct(2)..oct(8) })
        assertTrue(table.rows.none { it.h3 == ACCRA })
    }

    @Test
    fun `h3 ranges keep only the cells asked for`() = runTest {
        val table = ParquetFeedReader().readCells(source(), ranges = listOf(CAIRO..CAIRO, NAIROBI..NAIROBI))
        assertEquals(setOf(CAIRO, NAIROBI), table.rows.map { it.h3 }.toSet())
        assertEquals(8, table.rows.size)
    }

    @Test
    fun `a column that is no number is refused by its name`() = runTest {
        val dictionary = """{"properties":[{"id":"pm25","label":"PM2.5","unit":"µg/m³","category":"Air"}]}"""
        val numbers = listOf("h3_index" to ParquetType.INT64, "date" to ParquetType.INT32, "devices" to ParquetType.INT32, "pm25__n" to ParquetType.INT32) +
            listOf("mean", "min", "max").map { "pm25__$it" to ParquetType.DOUBLE }

        fun file(text: String?): ByteArray {
            val parts = ArrayList<ByteArray>()
            val sink = object : ParquetSink {
                override fun write(bytes: ByteArray) {
                    parts += bytes.copyOf()
                }
            }
            val columns = numbers.map { (name, type) -> ParquetWriter.Column(name, if (name == text) ParquetType.BYTE_ARRAY else type) }
            ParquetWriter(sink, columns, keyValueMetadata = mapOf("dictionary" to dictionary)).apply {
                begin()
                rowGroup(
                    columns.map {
                        when (it.type) {
                            ParquetType.INT64 -> ColumnValues.Int64(longArrayOf(CAIRO), null)
                            ParquetType.INT32 -> ColumnValues.Int32(intArrayOf(3), null)
                            ParquetType.DOUBLE -> ColumnValues.Float64(doubleArrayOf(1.5), null)
                            else -> ColumnValues.Binary(intArrayOf(0, 1), byteArrayOf(0x33), null)
                        }
                    },
                )
                finish()
            }
            return parts.reduce(ByteArray::plus)
        }

        suspend fun read(text: String?) = ParquetFeedReader().readCells(MemoryRangeSource(file(text), "cells"), ranges = null)
        assertEquals(mapOf("pm25" to CellStat(3, 1.5, 1.5, 1.5)), read(null).rows.single().stats)
        for (name in listOf("devices", "pm25__n", "pm25__mean", "pm25__min", "pm25__max")) {
            val e = assertFailsWith<IllegalStateException> { read(name) }
            assertTrue(e.message!!.startsWith("$name is BYTE_ARRAY"), e.message)
        }
    }
}
