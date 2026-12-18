package space.opensensor.settings

import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Both apps show the third-party notices from `composeResources/files/notices/`, so each file there
 * is a byte copy of the file it ships for. A change to `NOTICE` or a licence text needs the copy too.
 */
class BundledNoticesTest {
    private val root = File("../..")
    private val bundled = File("src/commonMain/composeResources/files/notices")

    private val sources = mapOf(
        "NOTICE.txt" to "NOTICE",
        "Apache-2.0.txt" to "core/publicfeed/src/nativeInterop/h3c/LICENSE",
        "Cairo-OFL.txt" to "ui/designsystem/src/commonMain/composeResources/files/licenses/Cairo-OFL.txt",
        "Quicksand-OFL.txt" to "ui/designsystem/src/commonMain/composeResources/files/licenses/Quicksand-OFL.txt",
    )

    @Test
    fun eachBundledNoticeIsAByteCopy() {
        assertEquals(sources.keys.sorted(), bundled.listFiles().orEmpty().filter { it.isFile }.map { it.name }.sorted())
        assertEquals(sources.keys.toList(), NOTICE_FILES.map { it.first })
        for ((name, source) in sources) {
            assertContentEquals(File(root, source).readBytes(), File(bundled, name).readBytes(), "$name differs from $source")
        }
    }

    /** Apache-2.0 section 4(d), the upstream H3 NOTICE text is part of the NOTICE the apps show. */
    @Test
    fun theNoticeCarriesTheH3NoticeAndTheMapDataCredits() {
        val notice = File(root, "NOTICE").readText()
        val flat = notice.lines().joinToString(" ") { it.trim() }
        File(root, "core/publicfeed/src/nativeInterop/h3c/NOTICE").readLines().filter { it.isNotBlank() }.forEach { line ->
            assertTrue(line.trim() in flat, "NOTICE lacks the H3 NOTICE line: $line")
        }
        assertTrue("Apache License" in notice && "4.5.0" in notice)
        assertTrue("Creative Commons" in notice && "GeoNames" in notice && "\"as is\"" in notice)
        assertTrue("Made with Natural Earth. Free vector and raster map data @ naturalearthdata.com." in notice)
    }
}
