package space.opensensor.data.history

import space.opensensor.data.history.parquet.ParquetFile
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics
import space.opensensor.model.BoardTemplate
import space.opensensor.model.ObservedProperty
import kotlin.test.Test

class FileSummaryTest {
    init {
        AirFamily.install()
    }

    private fun bytes(path: String) = fixtureBytes("parquet/$path")

    @Test
    fun `a timed board file is one column with the PyArrow mean and its UTC span`() {
        val s = FileSummary.of("data_0930.parquet", ParquetFile.wrap(bytes("device/v3-board-2rg-105rows.parquet")), templates = CoreS3Files)
        assertEquals(105, s.rows)
        assertEquals(105, s.timedRows)
        assertFalse(s.untimed)
        assertEquals(1_789_638_155L, s.firstS) // 2026-09-17T09:42:35Z
        assertEquals(1_789_639_195L, s.lastS) // 09:59:55Z
        assertEquals(27.9333, s.agg(AirMetrics.PM25)!!.mean.toDouble(), 0.001)
        assertEquals(2.0286, s.agg(LightMetric)!!.mean.toDouble(), 0.001)
        assertNull(s.agg(AirMetrics.HUMIDITY)) // column absent on this board: no aggregate, never zero
        val c = s.column(7, AirMetrics.PM25)
        assertEquals(7L, c.startS)
        assertEquals(8L, c.endS)
        assertEquals(27.9333f, c.mean!!, 0.001f)
        assertEquals(1f, c.coverage, 1e-6f) // every row passed the PMS gate
        assertFalse(c.estimated)
    }

    /** Two boards may give one column to different quantities, in one unit. */
    @Test
    fun `a metric reads only the files where its column means the same`() {
        fun summary(board: BoardTemplate) = FileSummary.of("humid.parquet", ParquetFile.wrap(humidPm25Parquet()), templates = { _, _ -> board }, metrics = MetricCatalog.shared.union.value)
        val pollen = waveshareTemplate.copy(datastreams = waveshareTemplate.datastreams.map { if (it.name == AirFamily.PM25) it.copy(property = ObservedProperty("urn:example:pollen")) else it })
        fun shown(board: BoardTemplate, id: String) = Metrics.pickerOrder(MetricCatalog.shared.union.value, board).single { it.id == id }
        val dust = shown(waveshareTemplate, AirFamily.PM25)
        assertEquals(4, summary(waveshareTemplate).agg(dust)?.n)
        assertNull(summary(pollen).agg(dust))
        assertNull(summary(pollen).column(0, dust).mean)
        assertEquals(4, summary(pollen).agg(shown(pollen, AirFamily.PM25))?.n)
        // Another column of the same file is read as before.
        assertEquals(4, summary(pollen).agg(shown(waveshareTemplate, AirMetrics.HUMIDITY.id))?.n)
    }

    @Test
    fun `an old file without UTC has rows but no place on the timeline and no reading`() {
        val s = FileSummary.of("data_unsynced.parquet", ParquetFile.wrap(bytes("device/v2-none-90rows-unsynced.parquet")), templates = CoreS3Files)
        assertEquals(90, s.rows)
        assertEquals(0, s.timedRows)
        assertTrue(s.untimed)
        assertNull(s.firstS)
        assertNotNull(s.agg(LightMetric)) // CoreS3Files reads it, the app itself resolves no template for it
        assertTrue(FileSummary.of("old.parquet", ParquetFile.wrap(bytes("device/v2-none-90rows-unsynced.parquet"))).metrics.isEmpty())
    }
}
