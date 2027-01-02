package space.opensensor.net

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** [HttpJsonEngine] on OkHttp 5. Build it once per process with [create]. */
class OkHttpJsonEngine internal constructor(private val client: OkHttpClient) : HttpJsonEngine {
    override suspend fun send(url: String, json: String?): HttpJsonAnswer {
        val request = Request.Builder().url(url).apply {
            // As bytes, so OkHttp adds no charset to the type.
            if (json != null) post(json.encodeToByteArray().toRequestBody(JSON))
        }.build()
        val call = client.newCall(request)
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(HttpTransportException("no answer from ${redact(url)}", e))

                    override fun onResponse(call: Call, response: Response) {
                        val answer = runCatching {
                            response.use {
                                val source = it.body.source()
                                if (source.request(HttpJsonEngine.MAX_BODY + 1)) throw bodyTooLarge(it.code, url, HttpJsonEngine.MAX_BODY)
                                HttpJsonAnswer(it.code, source.buffer.readUtf8(), it.header("Date"))
                            }
                        }
                        answer.fold({ continuation.resume(it) }, { continuation.resumeWithException(it) })
                    }
                },
            )
        }
    }

    companion object {
        private val JSON = "application/json".toMediaType()

        /** OkHttp sends a request again by itself after some failures of a connection, which a key that comes once must not see. */
        fun create(): OkHttpJsonEngine = create(HttpJsonEngine.WAIT_S, TimeUnit.SECONDS)

        internal fun create(wait: Long, unit: TimeUnit) = OkHttpJsonEngine(
            OkHttpClient.Builder()
                .connectTimeout(wait, unit)
                .writeTimeout(wait, unit)
                .readTimeout(wait, unit)
                .callTimeout(wait, unit)
                .retryOnConnectionFailure(false)
                .followRedirects(false)
                .followSslRedirects(false)
                // OkHttp sends again by itself after a 503 that allows it at once, so it never sees that word.
                .addNetworkInterceptor { it.proceed(it.request()).newBuilder().removeHeader("Retry-After").build() }
                .build(),
        )
    }
}
