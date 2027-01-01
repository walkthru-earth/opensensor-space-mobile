package space.opensensor.device

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import space.opensensor.data.protocol.UploadRules
import space.opensensor.net.HttpJsonEngine

/** What the desk says about itself. [UNKNOWN] is no answer and every answer the app does not know. */
enum class DeskState { OPEN, FULL, CLOSED, UNKNOWN }

/** What came of a request for the key. */
sealed interface KeyAnswer {
    /** The key, this once. */
    class Given(val key: PlaceKey) : KeyAnswer

    /** There is none for this request, and the desk never says why. The person may not have said yes yet. */
    data object Refused : KeyAnswer

    /** The desk does not take the request at all, so the app is at fault. */
    data object Wrong : KeyAnswer

    /** Too many requests came from this network. A minute helps. */
    data object Slow : KeyAnswer

    /** No answer, or one the app does not know. The key may have been made, and then the next answer is [Refused]. */
    data object Nothing : KeyAnswer
}

/**
 * The requests to the desk of [place], docs/desk.md in walkthru-earth/opensensor-registry. No error and no text of an
 * answer leaves this class, as both can hold a receipt or a key. One object serves the whole app, so two requests for
 * a key never run at the same time.
 */
class PlaceDesk(val place: HostedPlace, private val engine: HttpJsonEngine) {
    private val one = Mutex()

    /** `GET /v1/state`. It carries nothing about a person or a sensor. */
    suspend fun state(): DeskState {
        val (status, body) = ask("/v1/state", null) ?: return DeskState.UNKNOWN
        return if (status != 200) DeskState.UNKNOWN else STATES[body.text("state")] ?: DeskState.UNKNOWN
    }

    /** `POST /v1/key` for [thing], a UUID in small letters. */
    suspend fun key(thing: String, receipt: PlaceReceipt): KeyAnswer = one.withLock {
        val json = buildJsonObject {
            put("thing", thing)
            put("receipt", receipt.text)
        }
        val (status, body) = ask("/v1/key", json.toString()) ?: return KeyAnswer.Nothing
        if (status == 200) {
            val key = body.text("secret")?.takeIf { it.isNotEmpty() && UploadRules.secret(it) == null }
            return key?.let { KeyAnswer.Given(PlaceKey(it)) } ?: KeyAnswer.Nothing
        }
        when (status to body.text("error")) {
            403 to "refused" -> KeyAnswer.Refused
            400 to "input" -> KeyAnswer.Wrong
            429 to "slow" -> KeyAnswer.Slow
            else -> KeyAnswer.Nothing
        }
    }

    /** The status and the object of an answer. Null for a failure and for a text that is no object. */
    private suspend fun ask(path: String, json: String?): Pair<Int, JsonObject>? = try {
        val answer = engine.send("${place.desk}$path", json)
        (Json.parseToJsonElement(answer.body) as? JsonObject)?.let { answer.status to it }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // A parser puts the text it could not read into its message.
        null
    }

    private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    private companion object {
        val STATES = mapOf("open" to DeskState.OPEN, "full" to DeskState.FULL, "closed" to DeskState.CLOSED)
    }
}
