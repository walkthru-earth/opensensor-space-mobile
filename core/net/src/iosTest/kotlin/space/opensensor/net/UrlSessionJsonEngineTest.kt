package space.opensensor.net

import kotlinx.coroutines.runBlocking
import platform.Foundation.NSURLSession
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class UrlSessionJsonEngineTest {
    private val url = "https://stub.test/v1/key"

    private fun engine(body: String): UrlSessionJsonEngine {
        StubOrigin.server = RangeServer(body.encodeToByteArray(), null)
        StubOrigin.clear()
        val configuration = UrlSessionJsonEngine.configuration()
        configuration.setProtocolClasses(listOf(StubUrlProtocol))
        return UrlSessionJsonEngine(NSURLSession.sessionWithConfiguration(configuration))
    }

    @AfterTest
    fun reset() = StubOrigin.clear()

    @Test
    fun `a post has the JSON type and a plain request has none`() = runBlocking<Unit> {
        val engine = engine("""{"error":"refused"}""")
        val answer = engine.send(url, """{"a":"b"}""")
        assertEquals(200, answer.status)
        assertEquals("""{"error":"refused"}""", answer.body)
        engine.send(url, null)
        assertEquals(listOf("POST", "GET"), StubOrigin.methods)
        assertEquals(listOf("application/json", null), StubOrigin.requests.map { it["Content-Type"] })
    }

    @Test
    fun `a redirect is an answer and its target is never asked`() = runBlocking<Unit> {
        val engine = engine("{}")
        StubOrigin.redirects[url] = "https://stub.test/other"
        assertEquals(302, engine.send(url, "{}").status)
        assertEquals(listOf(url), StubOrigin.urls)
    }

    @Test
    fun `a long answer fails`() = runBlocking<Unit> {
        assertFailsWith<HttpRangeException> { engine("x".repeat(5000)).send(url, "{}") }
    }

    @Test
    fun `the session keeps nothing and waits for a minute`() {
        val c = UrlSessionJsonEngine.configuration()
        assertNull(c.URLCache)
        assertNull(c.HTTPCookieStorage)
        assertEquals(60.0, c.timeoutIntervalForRequest)
        assertEquals(60.0, c.timeoutIntervalForResource)
    }
}
