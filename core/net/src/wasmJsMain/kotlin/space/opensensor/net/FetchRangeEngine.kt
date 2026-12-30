@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.net

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.await
import kotlinx.coroutines.withTimeoutOrNull
import space.opensensor.storage.copyBytesInto
import kotlin.js.Promise
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * [HttpRangeEngine] on the browser's `fetch`. An `AbortController` ends the request when the calling
 * coroutine is cancelled, when the body passes its [BodyLimit] and after a timeout.
 *
 * What a browser does differently from the phones.
 *
 * - `Accept-Encoding` is not ours to set. The browser sends `identity` itself with every `Range`, so
 *   body offsets of a range are file offsets. A GET without a range may arrive compressed and is counted
 *   and returned decoded.
 * - No redirect is followed. Its target stays hidden from the page, so the same origin rule of the
 *   phones cannot be checked. The answer comes back as [REDIRECT] with no body.
 * - Another origin must allow the read (CORS). It has to allow the `Range`, `If-Range` and `If-None-Match` request
 *   headers and expose `ETag` and `Content-Range`. A header it does not expose reads as null here.
 *
 * Requests carry no cookies and no referrer and bypass the browser's HTTP cache.
 */
class FetchRangeEngine internal constructor(private val stall: Duration, private val whole: Duration) : HttpRangeEngine {
    /** A stalled read gives up after 15 s and a whole call after 120 s, as on the phones. */
    constructor() : this(15.seconds, 120.seconds)

    override suspend fun get(url: String, range: String?, ifRange: String?, ifNoneMatch: String?, limit: BodyLimit): HttpRangeResponse {
        val abort = AbortController()
        var finished = false
        try {
            val answer = withTimeoutOrNull(whole) { exchange(url, range, ifRange, ifNoneMatch, limit, abort) }
                ?: throw HttpTransportException("no whole answer in $whole from ${redact(url)}")
            finished = true
            return answer
        } finally {
            if (!finished) abort.abort()
        }
    }

    private suspend fun exchange(
        url: String,
        range: String?,
        ifRange: String?,
        ifNoneMatch: String?,
        limit: BodyLimit,
        abort: AbortController,
    ): HttpRangeResponse {
        val response: FetchResponse = step(url) { fetchOnce(url, range, ifRange, ifNoneMatch, abort.signal) }
        if (response.type == "opaqueredirect") return HttpRangeResponse(REDIRECT, null, null, null, ByteArray(0))
        val status = response.status
        val max = limit.of(status)
        // The length on the wire, which is the decoded length unless the answer is compressed.
        val declared = header(response, "Content-Length")?.toLongOrNull()
        if (declared != null && declared > max) throw bodyTooLarge(status, url, max)
        var body = ByteArray(minOf(declared ?: INITIAL_BYTES, max).toInt())
        var count = 0
        val reader = bodyReader(response)
        while (reader != null) {
            val chunk: ReadResult = step(url) { reader.read() }
            if (chunk.done) break
            val bytes = chunk.value ?: continue
            if (count + bytes.length.toLong() > max) throw bodyTooLarge(status, url, max)
            val end = count + bytes.length
            if (end > body.size) body = body.copyOf(minOf(max, maxOf(end.toLong(), body.size * 2L)).toInt())
            bytes.copyBytesInto(body, count, bytes.length)
            count = end
        }
        return HttpRangeResponse(
            status = status,
            etag = header(response, "ETag"),
            contentRange = header(response, "Content-Range"),
            cacheControl = header(response, "Cache-Control"),
            body = if (count == body.size) body else body.copyOf(count),
        )
    }

    /** Waits for one promise of the exchange, at most [stall]. The browser gives no reason for a failure. */
    private suspend fun <T : JsAny> step(url: String, start: () -> Promise<T>): T = try {
        withTimeoutOrNull(stall) { start().await<T>() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        throw HttpTransportException("fetch failed for ${redact(url)}", e)
    } ?: throw HttpTransportException("nothing arrived for $stall from ${redact(url)}")

    companion object {
        /** The status of a redirect. The browser hides which 3xx it was, 302 stands for any. */
        const val REDIRECT: Int = 302

        /** The first allocation for a body of unknown length, doubled as it grows. */
        private const val INITIAL_BYTES = 64L * 1024
    }
}

private external class AbortController : JsAny {
    val signal: JsAny

    fun abort()
}

private external interface FetchResponse : JsAny {
    val status: Int
    val type: String
}

private external interface BodyReader : JsAny {
    fun read(): Promise<ReadResult>
}

private external interface ReadResult : JsAny {
    val done: Boolean
    val value: Uint8Array?
}

private external class Uint8Array : JsAny {
    val length: Int
}

private fun fetchOnce(url: String, range: String?, ifRange: String?, ifNoneMatch: String?, signal: JsAny): Promise<FetchResponse> = js(
    """{
    const headers = {};
    if (range != null) headers["Range"] = range;
    if (ifRange != null) headers["If-Range"] = ifRange;
    if (ifNoneMatch != null) headers["If-None-Match"] = ifNoneMatch;
    return fetch(url, { method: "GET", headers, signal, redirect: "manual", cache: "no-store", credentials: "omit", referrerPolicy: "no-referrer" });
    }""",
)

private fun header(response: FetchResponse, name: String): String? = js("response.headers.get(name)")

private fun bodyReader(response: FetchResponse): BodyReader? = js("response.body ? response.body.getReader() : null")
