package space.opensensor.net

/**
 * One small request whose answer is a short JSON text, for a service that the app asks a question. Each phone binds it
 * once (OkHttp on Android, NSURLSession on iOS). It sends each request one time only, follows no redirect, keeps no
 * cookie and no cache, and throws for a transport failure and for a body over [MAX_BODY]. Any status is an answer.
 *
 * What goes and what comes can be a secret. So no exception of an engine and no [HttpJsonAnswer.toString] holds either.
 */
interface HttpJsonEngine {
    /** POSTs [json] to [url], or GETs it when [json] is null. */
    suspend fun send(url: String, json: String?): HttpJsonAnswer

    companion object {
        /** The most bytes of an answer. */
        const val MAX_BODY = 4096L

        /** How long a whole request may take. */
        const val WAIT_S = 60L
    }
}

/** The [status] and the text of an answer, and the clock of the server as its header `date` has it. It prints the status alone. */
class HttpJsonAnswer(val status: Int, val body: String, val date: String? = null) {
    override fun toString(): String = "HttpJsonAnswer($status)"
}
