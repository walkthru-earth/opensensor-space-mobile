package space.opensensor.imports

import kotlinx.coroutines.test.runTest
import space.opensensor.archive.StoredZipWriter
import space.opensensor.data.history.parquet.ByteArrayReader
import kotlin.test.Test
import kotlin.test.assertEquals

class FullZipTest {
    /** The writer adds its zip64 record only above 65535 entries, so this count stands alone. On the JVM only, for speed. */
    @Test
    fun theLargestCountWithoutZip64AndTheNextOneAreRead() = runTest {
        for (count in listOf(65_535, 65_536)) {
            val out = Memory()
            StoredZipWriter(out).apply {
                repeat(count) { add("t/$it", ByteArrayReader(byteArrayOf(1)), 0) }
                finish()
            }
            assertEquals(count, StoredZip.open(Chosen("z", out.bytes())).entries.size)
        }
    }
}
