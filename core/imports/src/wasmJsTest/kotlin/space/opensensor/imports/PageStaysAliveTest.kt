@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.imports

import kotlinx.coroutines.test.runTest
import space.opensensor.archive.StoredZipWriter
import space.opensensor.data.history.parquet.ByteArrayReader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A browser reads a zip on the thread that draws, so the page must get its turn meanwhile. */
class PageStaysAliveTest {
    @Test
    fun aDirectoryOfManyFilesLetsThePageRun() = runTest {
        val out = Memory()
        StoredZipWriter(out).apply {
            repeat(FILES) { add("t/$it", ByteArrayReader(byteArrayOf(1)), 0) }
            finish()
        }
        var turns = 0
        val timer = repeatTimer { turns++ }
        try {
            assertEquals(FILES, StoredZip.open(Chosen("z", out.bytes())).entries.size)
            assertTrue(turns >= 3, "$turns turns while the directory was read")
        } finally {
            stopTimer(timer)
        }
    }

    private companion object {
        const val FILES = 30_000
    }
}

private fun repeatTimer(callback: () -> Unit): Int = js("setInterval(callback, 0)")

private fun stopTimer(timer: Int) {
    js("clearInterval(timer)")
}
