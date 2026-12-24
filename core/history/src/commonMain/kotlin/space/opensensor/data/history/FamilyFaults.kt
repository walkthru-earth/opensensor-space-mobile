package space.opensensor.data.history

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlin.concurrent.Volatile
import kotlin.coroutines.cancellation.CancellationException

/**
 * What a sensor family that throws costs, only the values it was asked for. Every call from the core into a
 * family's code goes through [familyCall], so the stored readings and the other families stay.
 */
internal object FamilyFaults {
    private val said = MutableStateFlow(emptySet<String>())

    /** Where a fault is written, once per call and kind of error in one process. */
    @Volatile
    var log: (String) -> Unit = ::println

    /**
     * Writes that [call] failed. The line has ids of the app's own code and the kind of error, never its
     * message, which may hold a reading.
     */
    fun report(call: String, error: Exception) {
        val line = "sensor family fault in $call (${error::class.simpleName})"
        if (line in said.value) return
        if (line !in said.getAndUpdate { it + line }) log(line)
    }
}

/** [block], a call into a family's code, or [fallback] when it throws. A cancellation always passes, also a wrapped one, and so does an [Error]. */
internal inline fun <T> familyCall(call: () -> String, fallback: T, block: () -> T): T = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    (e.cause as? CancellationException)?.let { throw it }
    FamilyFaults.report(call(), e)
    fallback
}
