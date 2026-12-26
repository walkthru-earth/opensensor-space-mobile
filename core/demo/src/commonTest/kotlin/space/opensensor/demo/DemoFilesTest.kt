package space.opensensor.demo

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import space.opensensor.data.ble.DeviceSession
import space.opensensor.data.history.OpenSensorFooter
import space.opensensor.data.history.ParquetIndex
import space.opensensor.data.history.ParquetIndexer
import space.opensensor.data.history.footer
import space.opensensor.data.history.parquet.ParquetFile
import space.opensensor.data.protocol.LiveReading
import space.opensensor.data.protocol.ParquetVerify
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.LiveQc
import space.opensensor.family.air.QcFlags
import space.opensensor.model.DataFileName
import space.opensensor.model.Thing
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/** The files of the demo board through the reader and indexer History uses, so History has demo data to show. */
class DemoFilesTest {
    init {
        AirFamily.install()
    }

    private fun index(file: DemoSensor.DemoFile): Pair<ParquetIndex, OpenSensorFooter> =
        ParquetFile.wrap(file.bytes).use { ParquetIndexer.index(it) to assertNotNull(it.metadata.footer, "${file.name} has no trusted footer") }

    /** Every row of [file] has a time inside the 15 minute slot its name gives. */
    private fun assertInItsSlot(file: DemoSensor.DemoFile, index: ParquetIndex) {
        val (_, year, month, day, name) = file.name.split('/').map { it.substringAfter('=') }
        val hhmm = name.removePrefix("data_").take(4)
        val start = Instant.parse("$year-$month-${day}T${hhmm.take(2)}:${hhmm.drop(2)}:00Z").epochSeconds * 1_000_000_000L
        val slot = start until start + DataFileName.SLOT_S * 1_000_000_000L
        assertTrue(assertNotNull(index.firstUtcNs) in slot, "${file.name} starts outside its slot")
        assertTrue(assertNotNull(index.lastUtcNs) in slot, "${file.name} ends outside its slot")
    }

    @Test
    fun historyIndexesEveryFileOfTheBoard() {
        val demo = DemoSensor()
        val telemetry = demo.files.filter { "/data_" in it.name }
        assertEquals(3, telemetry.size)
        for (file in telemetry) {
            val (index, footer) = index(file)
            assertEquals(demo.thing, footer.thingId)
            assertEquals(demo.bootId, index.bootId)
            assertTrue(index.isTelemetry)
            assertEquals(index.rows, index.utcRows)
            assertEquals(index.rows, index.validRows, "${file.name} has rows the primary metric rejects")
            assertInItsSlot(file, index)
        }
        // The files follow each other, with no row twice.
        val spans = telemetry.map { index(it).first }.map { assertNotNull(it.firstSeq) to assertNotNull(it.lastSeq) }
        for ((a, b) in spans.zipWithNext()) assertEquals(a.second + 1, b.first)
    }

    @Test
    fun theBenchmarkFileIsReadableButStaysOutOfHistory() {
        val (index, _) = index(DemoSensor().files.single { it.name.startsWith("benchmarks/") })
        assertEquals(false, index.isTelemetry)
        assertEquals(10_000, index.rows)
    }

    /** About 8 s at the chunk pace, so the progress, Stop and a resume can be seen without hardware. */
    @Test
    fun theBenchmarkFileIsStillLongEnoughToWatch() {
        val size = DemoSensor().files.single { it.name.startsWith("benchmarks/") }.bytes.size
        assertTrue(size in 900_000..1_300_000, "$size bytes")
        assertTrue(DemoSensor().files.all { ParquetVerify.hasMagic(it.bytes) })
    }

    @Test
    fun aFlushedFileHoldsItsBufferedRows() = runTest {
        val demo = DemoSensor(dispatcher = StandardTestDispatcher(testScheduler))
        val session = DeviceSession.over(demo, backgroundScope).also { it.link.open() }
        session.setTime(1_793_279_100L) // 2026-10-29T13:05Z
        repeat(3) { session.live.first() }
        val flushed = session.flush()
        val file = demo.files.last()
        val (index, footer) = index(file)
        assertEquals(flushed.rows.toLong(), index.rows)
        assertEquals(4, footer.fileCounter)
        assertInItsSlot(file, index)
    }

    /** Particles up to 2.5 µm are part of those up to 10 µm, so a demo reading that says otherwise is not rated. */
    @Test
    fun theLiveReadingsPassTheChecksOfTheirSensor() = runTest {
        val demo = DemoSensor(dispatcher = StandardTestDispatcher(testScheduler))
        val session = DeviceSession.over(demo, backgroundScope).also { it.link.open() }
        session.setTime(1_793_279_100L)
        val qc = LiveQc()
        val thing = Thing.join(demo.thing, demo.template)
        session.live.take(200).collect { assertEquals(QcFlags.NONE, qc.add(LiveReading(it, thing), null), "$it") }
    }
}
