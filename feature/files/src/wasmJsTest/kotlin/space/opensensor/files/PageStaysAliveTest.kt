@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.files

import kotlinx.coroutines.test.runTest
import space.opensensor.archive.ArchiveKey
import space.opensensor.archive.ArchiveStore
import space.opensensor.data.history.Metrics
import space.opensensor.data.history.parquet.ByteArrayReader
import space.opensensor.data.history.parquet.ByteReader
import space.opensensor.data.history.parquet.ColumnValues
import space.opensensor.data.history.parquet.ParquetSink
import space.opensensor.data.history.parquet.ParquetType
import space.opensensor.data.history.parquet.ParquetWriter
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** A browser reads a file on the thread that draws, so the page must get its turn meanwhile. */
class PageStaysAliveTest {
    init {
        Metrics.install(emptyList())
    }

    private val columns = 12
    private val rows = 20_000

    private val large: ByteArray = run {
        var bytes = ByteArray(0)
        val sink = object : ParquetSink {
            override fun write(added: ByteArray) {
                bytes += added
            }
        }
        ParquetWriter(sink, List(columns) { ParquetWriter.Column("c$it", ParquetType.INT64) }).apply {
            begin()
            rowGroup(List(columns) { c -> ColumnValues.Int64(LongArray(rows) { it.toLong() * c }, null) })
            finish()
        }
        bytes
    }

    private class OneFile(private val bytes: ByteArray) : ArchiveStore by NoBytes {
        override suspend fun exists(key: ArchiveKey) = true
        override suspend fun reader(key: ArchiveKey, partial: Boolean): ByteReader = ByteArrayReader(bytes)
    }

    @Test
    fun aLargeFileLetsThePageRunBetweenItsColumns() = runTest {
        var turns = 0
        val timer = repeatTimer { turns++ }
        try {
            assertIs<FileMetricsState.Loaded>(FileInspector.describe(OneFile(large), "s", "a.parquet"))
            assertTrue(turns >= 3, "$turns turns while the file was described")
            turns = 0
            FileInspector.page(OneFile(large), "s", "a.parquet", from = 0)
            assertTrue(turns >= 3, "$turns turns while a page of rows was read")
        } finally {
            stopTimer(timer)
        }
    }
}

private fun repeatTimer(callback: () -> Unit): Int = js("setInterval(callback, 0)")

private fun stopTimer(timer: Int) {
    js("clearInterval(timer)")
}
