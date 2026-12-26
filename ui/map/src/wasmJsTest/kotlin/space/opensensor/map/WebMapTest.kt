package space.opensensor.map

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.maplibre.compose.network.MapResourceError
import org.maplibre.compose.network.MapResourceLoad
import space.opensensor.net.BodyLimit
import space.opensensor.net.HttpRangeEngine
import space.opensensor.net.HttpRangeException
import space.opensensor.net.HttpRangeResponse
import space.opensensor.net.HttpTransportException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The basemap of the web app, read range by range from one file. */
class WebMapTest {
    private class Asked(val url: String, val range: String?, val limit: BodyLimit)

    private class FakeEngine(private val answer: (Asked) -> HttpRangeResponse) : HttpRangeEngine {
        val asked = mutableListOf<Asked>()

        override suspend fun get(url: String, range: String?, ifRange: String?, ifNoneMatch: String?, limit: BodyLimit): HttpRangeResponse = answer(Asked(url, range, limit).also { asked += it })
    }

    private fun answers(status: Int, body: ByteArray = ByteArray(0), contentRange: String? = null) = FakeEngine { HttpRangeResponse(status, "\"e1\"", contentRange, null, body) }

    private suspend fun reasonOf(engine: HttpRangeEngine, range: LongRange? = 0L..9L) = assertIs<MapResourceLoad.Failed>(engine.loadRange(BASEMAP_ARCHIVE, range)).reason

    @Test
    fun aTileIsOneRangeOfTheArchive() = runTest {
        val engine = answers(206, byteArrayOf(1, 2, 3), "bytes 134000000000-134000000002/134812420554")
        val load = assertIs<MapResourceLoad.Bytes>(engine.loadRange(BASEMAP_ARCHIVE, 134_000_000_000..134_000_000_002))
        assertContentEquals(byteArrayOf(1, 2, 3), load.bytes)
        val asked = engine.asked.single()
        assertEquals(BASEMAP_ARCHIVE, asked.url)
        assertEquals("bytes=134000000000-134000000002", asked.range)
        assertEquals(3, asked.limit.of(206))
        assertEquals(0, asked.limit.of(200), "a server that ignores the range must not send the whole archive")
    }

    @Test
    fun onlyAnAnswerToTheRangeCounts() = runTest {
        assertEquals(MapResourceError.Other, reasonOf(answers(200)))
        assertEquals(MapResourceError.NotFound, reasonOf(answers(404)))
        assertEquals(MapResourceError.RateLimit, reasonOf(answers(429)))
        assertEquals(MapResourceError.Server, reasonOf(answers(503)))
        assertEquals(MapResourceError.Other, reasonOf(FakeEngine { throw HttpRangeException(200, it.url) }))
        assertEquals(MapResourceError.Connection, reasonOf(FakeEngine { throw HttpTransportException("offline") }))
    }

    @Test
    fun aRangeNobodyAskedForIsNoTile() = runTest {
        val ten = ByteArray(10)
        assertIs<MapResourceLoad.Bytes>(answers(206, ten, "bytes 0-9/500").loadRange(BASEMAP_ARCHIVE, 0L..9L))
        // The file ends inside the range.
        assertIs<MapResourceLoad.Bytes>(answers(206, ten, "bytes 0-9/10").loadRange(BASEMAP_ARCHIVE, 0L..99L))
        val wrong = mapOf(
            null to ten,
            "bytes 5-14/500" to ten,
            "bytes 0-8/500" to ByteArray(9),
            "bytes 0-9/500" to ByteArray(8),
            "bytes */500" to ten,
            "0-9/500" to ten,
        )
        for ((header, body) in wrong) assertEquals(MapResourceError.Other, reasonOf(answers(206, body, header)), "$header with ${body.size} bytes")
    }

    @Test
    fun noRangeOrAHugeOneAsksForNothing() = runTest {
        val engine = answers(206)
        for (range in listOf(null, 5L..4L, 0L..16L * 1024 * 1024)) assertEquals(MapResourceError.Other, reasonOf(engine, range))
        assertTrue(engine.asked.isEmpty())
    }

    @Test
    fun aTileThatScrolledAwayIsCancelledAndNotAFailure() = runTest {
        assertFailsWith<CancellationException> { FakeEngine { throw CancellationException("gone") }.loadRange(BASEMAP_ARCHIVE, 0L..9L) }
    }

    @Test
    fun bothStylesReadTheArchiveTheProviderAnswersFor() = runTest {
        for (dark in listOf(false, true)) assertTrue("pmtiles://$BASEMAP_ARCHIVE\"" in MapStyles.basemap(dark), "dark $dark")
    }
}
