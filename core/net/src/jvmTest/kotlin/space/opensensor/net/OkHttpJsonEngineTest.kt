package space.opensensor.net

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull

/** [OkHttpJsonEngine] against a real socket. */
class OkHttpJsonEngineTest {
    private val server = MockWebServer()
    private val engine = OkHttpJsonEngine.create()

    @Before
    fun start() = server.start()

    @After
    fun stop() = server.close()

    private fun url(path: String = "/v1/key") = server.url(path).toString()

    private fun chain(e: Throwable): String = generateSequence(e) { it.cause }.joinToString { it.toString() }

    @Test
    fun aPostCarriesTheJsonAndAnyStatusIsAnAnswer() = runBlocking<Unit> {
        server.enqueue(MockResponse.Builder().code(403).body("""{"error":"refused"}""").build())
        val answer = engine.send(url(), """{"a":"b"}""")
        assertEquals(403, answer.status)
        assertEquals("""{"error":"refused"}""", answer.body)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("application/json", request.headers["Content-Type"])
        assertEquals("""{"a":"b"}""", request.body?.utf8())
        assertNull(request.headers["Cookie"])
    }

    @Test
    fun withoutJsonItIsAPlainGet() = runBlocking<Unit> {
        server.enqueue(MockResponse.Builder().addHeader("Date", "Sat, 02 Jan 2027 10:05:31 GMT").body("{}").build())
        val answer = engine.send(url("/v1/state"), null)
        assertEquals(200, answer.status)
        assertEquals("Sat, 02 Jan 2027 10:05:31 GMT", answer.date)
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertNull(request.headers["Content-Type"])
    }

    /** A second request with the same receipt would hear that the key is gone. */
    @Test
    fun aConnectionThatBreaksIsNotTriedAgain() = runBlocking<Unit> {
        // The first answer leaves a connection open, as OkHttp sends again after the failure of an old one.
        server.enqueue(MockResponse.Builder().body("{}").build())
        server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build())
        server.enqueue(MockResponse.Builder().body("{}").build())
        engine.send(url(), "{}")
        val e = assertFailsWith<HttpTransportException> { engine.send(url(), """{"receipt":"private"}""") }
        assertFalse("private" in chain(e))
        assertEquals(2, server.requestCount)
    }

    /** OkHttp would send the same again by itself. */
    @Test
    fun aServerThatIsBusyAndAllowsItAtOnceIsNotAskedAgain() = runBlocking<Unit> {
        for (status in listOf(503, 408, 429)) {
            val before = server.requestCount
            server.enqueue(MockResponse.Builder().code(status).addHeader("Retry-After", "0").body("{}").build())
            server.enqueue(MockResponse.Builder().body("{}").build())
            assertEquals(status, engine.send(url(), "{}").status)
            assertEquals(before + 1, server.requestCount)
            assertEquals(200, engine.send(url(), "{}").status)
        }
    }

    @Test
    fun aRedirectIsAnAnswerAndItsTargetIsNeverAsked() = runBlocking<Unit> {
        server.enqueue(MockResponse.Builder().code(307).addHeader("Location", url("/other")).build())
        assertEquals(307, engine.send(url(), "{}").status)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun aCookieIsNotSentBack() = runBlocking<Unit> {
        server.enqueue(MockResponse.Builder().addHeader("Set-Cookie", "a=b").body("{}").build())
        server.enqueue(MockResponse.Builder().body("{}").build())
        repeat(2) { engine.send(url(), "{}") }
        server.takeRequest()
        assertNull(server.takeRequest().headers["Cookie"])
    }

    @Test
    fun aLongAnswerFailsAndNobodySeesItsText() = runBlocking<Unit> {
        server.enqueue(MockResponse.Builder().body("private".repeat(1000)).build())
        val e = assertFailsWith<HttpRangeException> { engine.send(url(), "{}") }
        assertFalse("private" in chain(e))
        assertEquals("HttpJsonAnswer(200)", HttpJsonAnswer(200, "private").toString())
    }

    @Test
    fun aServerThatNeverAnswersEndsInTime() = runBlocking<Unit> {
        server.enqueue(MockResponse.Builder().headersDelay(30, TimeUnit.SECONDS).body("{}").build())
        assertFailsWith<HttpTransportException> { OkHttpJsonEngine.create(300, TimeUnit.MILLISECONDS).send(url(), "{}") }
    }
}
