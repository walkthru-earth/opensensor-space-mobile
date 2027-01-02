package space.opensensor.device

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.format.DateTimeComponents
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import space.opensensor.data.protocol.UploadRules
import space.opensensor.net.HttpJsonEngine
import kotlin.time.Instant

/** What the desk says about itself. [UNKNOWN] is no answer and every answer the app does not know. */
enum class DeskState { OPEN, FULL, CLOSED, UNKNOWN }

/** [state] is for the way of a fixed sensor and [moving] for trips, which the public network does not take yet. */
data class DeskSays(val state: DeskState, val moving: DeskState) {
    companion object {
        val UNKNOWN = DeskSays(DeskState.UNKNOWN, DeskState.UNKNOWN)
    }
}

/** Trips count [from] then on, in Unix seconds. [at] is the clock of the desk in that answer. */
class TripsYes(val from: Long, val at: Long)

/** What came of a request with a receipt. */
sealed interface DeskAnswer<out T> {
    /** The key, this once, or from when on trips count. It prints no value. */
    class Given<T>(val value: T) : DeskAnswer<T>

    /** There is none for this request, and the desk never says why. The person may not have said yes yet. */
    data object Refused : DeskAnswer<Nothing>

    /** The desk does not take the request at all, so the app is at fault. */
    data object Wrong : DeskAnswer<Nothing>

    /** Too many requests came from this network. A minute helps. */
    data object Slow : DeskAnswer<Nothing>

    /** No answer, or one the app does not know. A key may have been made, and then the next answer is [Refused]. */
    data object None : DeskAnswer<Nothing>
}

/**
 * The requests to the desk of [place], docs/desk.md in walkthru-earth/opensensor-registry. No error and no text of an
 * answer leaves this class, as both can hold a receipt or a key. One object serves the whole app, so two requests with
 * a receipt never run at the same time.
 */
class PlaceDesk(val place: HostedPlace, private val engine: HttpJsonEngine) {
    private val one = Mutex()

    /** `GET /v1/state`. It carries nothing about a person or a sensor. */
    suspend fun says(): DeskSays {
        val answer = ask("/v1/state", null)?.takeIf { it.status == 200 } ?: return DeskSays.UNKNOWN
        fun of(name: String) = STATES[answer.body.text(name)] ?: DeskState.UNKNOWN
        return DeskSays(of("state"), of("moving"))
    }

    /** `POST /v1/key` for [thing], a UUID in small letters. */
    suspend fun key(thing: String, receipt: PlaceReceipt): DeskAnswer<PlaceKey> = post("/v1/key", thing, receipt) { answer ->
        answer.body.text("secret")?.takeIf { it.isNotEmpty() && UploadRules.secret(it) == null }?.let { key -> PlaceKey(key, KeyFor.entries.firstOrNull { it.word == answer.body.text("for") }) }
    }

    /** `POST /v1/moving` for [thing]. While the yes runs, each answer has the same time. */
    suspend fun moving(thing: String, receipt: PlaceReceipt): DeskAnswer<TripsYes> = post("/v1/moving", thing, receipt) { answer ->
        val from = answer.body.text("from")?.takeIf(TIME::matches)?.let(Instant::parseOrNull)?.epochSeconds
        val at = answer.date?.let { date -> DateTimeComponents.Formats.RFC_1123.parseOrNull(date) }?.toInstantUsingOffset()?.epochSeconds
        if (from == null || at == null) null else TripsYes(from, at)
    }

    /** [read] gives null for an answer that the app does not know. */
    private suspend fun <T : Any> post(path: String, thing: String, receipt: PlaceReceipt, read: (Answer) -> T?): DeskAnswer<T> = one.withLock {
        val json = buildJsonObject {
            put("thing", thing)
            put("receipt", receipt.text)
        }
        val answer = ask(path, json.toString()) ?: return DeskAnswer.None
        if (answer.status == 200) return read(answer)?.let { DeskAnswer.Given(it) } ?: DeskAnswer.None
        when (answer.status to answer.body.text("error")) {
            403 to "refused" -> DeskAnswer.Refused
            400 to "input" -> DeskAnswer.Wrong
            429 to "slow" -> DeskAnswer.Slow
            else -> DeskAnswer.None
        }
    }

    private class Answer(val status: Int, val body: JsonObject, val date: String?)

    /** An answer whose text is an object. Null for a failure and for every other text. */
    private suspend fun ask(path: String, json: String?): Answer? = try {
        val answer = engine.send("${place.desk}$path", json)
        (Json.parseToJsonElement(answer.body) as? JsonObject)?.let { Answer(answer.status, it, answer.date) }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // A parser puts the text it could not read into its message.
        null
    }

    private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    private companion object {
        /** Always UTC and whole seconds, docs/desk.md. */
        val TIME = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z")
        val STATES = mapOf("open" to DeskState.OPEN, "full" to DeskState.FULL, "closed" to DeskState.CLOSED)
    }
}
