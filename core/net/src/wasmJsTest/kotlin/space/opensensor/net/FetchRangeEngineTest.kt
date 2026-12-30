package space.opensensor.net

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import space.opensensor.data.history.parquet.SourceId
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** [FetchRangeEngine] in a real browser against `tools/web-test/karma.config.d/range-server.js`. */
class FetchRangeEngineTest {
    private val bytes = payload(300_000)
    private val base = "/range-server/${Random.nextLong().toULong()}"
    private val engine = FetchRangeEngine()
    private val roomy = BodyLimit(Int.MAX_VALUE.toLong(), Int.MAX_VALUE.toLong())

    /** Real time, since the browser does not follow the virtual clock of [runTest]. */
    private fun browser(block: suspend CoroutineScope.() -> Unit) = runTest { withContext(Dispatchers.Default, block) }

    private suspend fun log(): String = engine.get("$base/log", null, null, null, roomy).body.decodeToString()

    @Test
    fun `a range source reads ranges with If-Range and identity encoding`() = browser {
        val url = "$base/file"
        val source = HttpRangeSource(url, engine)
        assertContentEquals(bytes.copyOfRange(299_000, 300_000), source.readTail(1000).toByteArray())
        assertEquals(SourceId(url, 300_000, "\"e1\""), source.id())
        assertContentEquals(bytes.copyOfRange(10, 20), source.readRanges(listOf(10L until 20L)).single().toByteArray())
        assertEquals(
            """[{"name":"file","closed":false,"range":"bytes=-1000","if-range":null,"if-none-match":null,"accept-encoding":"identity","cookie":null,"referer":null},""" +
                """{"name":"file","closed":false,"range":"bytes=10-19","if-range":"\"e1\"","if-none-match":null,"accept-encoding":"identity","cookie":null,"referer":null}]""",
            log(),
        )
    }

    @Test
    fun `206 and 200 and 304 and 416 come back with their headers`() = browser {
        val partial = engine.get("$base/file", "bytes=0-9", null, null, BodyLimit(10, 300_000))
        assertEquals(206, partial.status)
        assertEquals("bytes 0-9/300000", partial.contentRange)
        assertEquals("\"e1\"", partial.etag)
        assertEquals("max-age=60", partial.cacheControl)
        assertContentEquals(bytes.copyOfRange(0, 10), partial.body)

        val whole = engine.get("$base/file", "bytes=0-9", "\"other\"", null, BodyLimit(10, 300_000))
        assertEquals(200, whole.status)
        assertNull(whole.contentRange)
        assertContentEquals(bytes, whole.body)

        val same = engine.get("$base/file", null, null, "\"e1\"", roomy)
        assertEquals(304, same.status)
        assertEquals(0, same.body.size)

        assertEquals(416, engine.get("$base/file", "bytes=400000-400010", null, null, roomy).status)
    }

    @Test
    fun `a redirect comes back as a redirect and its target is never requested`() = browser {
        val answer = engine.get("$base/moved", null, null, null, roomy)
        assertEquals(FetchRangeEngine.REDIRECT, answer.status)
        assertEquals(0, answer.body.size)
        assertFalse("\"name\":\"file\"" in log())
    }

    @Test
    fun `a declared length over the limit fails for a whole and a partial answer`() = browser {
        assertEquals(200, assertFailsWith<HttpRangeException> { engine.get("$base/file", null, null, null, BodyLimit(300_000, 299_999)) }.status)
        assertEquals(206, assertFailsWith<HttpRangeException> { engine.get("$base/toolong", "bytes=0-9", null, null, BodyLimit(10, 300_000)) }.status)
    }

    @Test
    fun `a body without a length is read whole or stops at the limit`() = browser {
        assertContentEquals(bytes, engine.get("$base/chunked", null, null, null, BodyLimit(0, 300_000)).body)

        val error = assertFailsWith<HttpRangeException> { engine.get("$base/chunked?size=50000000", null, null, null, BodyLimit(0, 100_000)) }
        assertEquals(200, error.status)
        assertFalse("chunked" in error.message!! && "?" in error.message!!, "no query in a message")
        untilClosed()
    }

    @Test
    fun `a compressed answer counts and returns its decoded bytes`() = browser {
        assertContentEquals(bytes, engine.get("$base/gzip", null, null, null, BodyLimit(0, 300_000)).body)
        assertFailsWith<HttpRangeException> { engine.get("$base/gzip", null, null, null, BodyLimit(0, 299_999)) }
    }

    @Test
    fun `cancelling the coroutine aborts the request`() = browser {
        val read = async { engine.get("$base/silent", null, null, null, roomy) }
        withTimeout(10.seconds) { while ("silent" !in log()) delay(10) }
        read.cancel()
        withTimeout(5.seconds) { read.join() }
        assertTrue(read.isCancelled)
        untilClosed()
    }

    @Test
    fun `an answer that stops arriving is given up as a transport failure`() = browser {
        val impatient = FetchRangeEngine(stall = 200.milliseconds, whole = 30.seconds)
        assertFailsWith<HttpTransportException> { impatient.get("$base/silent", null, null, null, roomy) }
        assertFailsWith<HttpTransportException> { impatient.get("$base/stalled", null, null, null, roomy) }
        val short = FetchRangeEngine(stall = 30.seconds, whole = 200.milliseconds)
        assertFailsWith<HttpTransportException> { short.get("$base/stalled", null, null, null, roomy) }
    }

    @Test
    fun `a server that does not answer is a transport failure without the query`() = browser {
        val error = assertFailsWith<HttpTransportException> { engine.get("http://localhost:1/x?token=secret", null, null, null, roomy) }
        assertFalse("secret" in error.message!!)
    }

    /** Waits until the server saw the browser drop the connection. */
    private suspend fun untilClosed() = withTimeout(10.seconds) { while ("\"closed\":true" !in log()) delay(20) }
}
