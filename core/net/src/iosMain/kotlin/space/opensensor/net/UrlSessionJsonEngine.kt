package space.opensensor.net

import kotlinx.cinterop.BetaInteropApi
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSString
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequestReloadIgnoringLocalCacheData
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.dataTaskWithRequest
import platform.Foundation.dataUsingEncoding
import platform.Foundation.setHTTPBody
import platform.Foundation.setHTTPMethod
import platform.Foundation.setValue

/** [HttpJsonEngine] on NSURLSession. Build it once per process with [create]. */
class UrlSessionJsonEngine internal constructor(private val session: NSURLSession) : HttpJsonEngine {
    @OptIn(BetaInteropApi::class)
    override suspend fun send(url: String, json: String?): HttpJsonAnswer {
        val target = NSURL.URLWithString(url) ?: throw IllegalArgumentException("not a URL ${redact(url)}")
        val request = NSMutableURLRequest.requestWithURL(target).apply {
            setHTTPMethod(if (json == null) "GET" else "POST")
            setCachePolicy(NSURLRequestReloadIgnoringLocalCacheData)
            if (json != null) {
                setValue("application/json", forHTTPHeaderField = "Content-Type")
                setHTTPBody(NSString.create(string = json).dataUsingEncoding(NSUTF8StringEncoding))
            }
        }
        val answer = suspendCancellableCoroutine { continuation ->
            val task = session.dataTaskWithRequest(request)
            task.setDelegate(BodyCollector(url, BodyLimit(HttpJsonEngine.MAX_BODY, HttpJsonEngine.MAX_BODY), followRedirects = false, continuation))
            continuation.invokeOnCancellation { task.cancel() }
            task.resume()
        }
        return HttpJsonAnswer(answer.status, answer.body.decodeToString(), answer.date)
    }

    companion object {
        /** An engine on a session of its own that keeps nothing. It uses the mobile network too, as a person waits for the answer. */
        fun create(): UrlSessionJsonEngine = UrlSessionJsonEngine(NSURLSession.sessionWithConfiguration(configuration()))

        /** The configuration [create] uses. Tests add a stub protocol class to it. */
        internal fun configuration(): NSURLSessionConfiguration = NSURLSessionConfiguration.ephemeralSessionConfiguration.apply {
            setURLCache(null)
            setHTTPCookieStorage(null)
            setURLCredentialStorage(null)
            setRequestCachePolicy(NSURLRequestReloadIgnoringLocalCacheData)
            setTimeoutIntervalForRequest(HttpJsonEngine.WAIT_S.toDouble())
            setTimeoutIntervalForResource(HttpJsonEngine.WAIT_S.toDouble())
        }
    }
}
