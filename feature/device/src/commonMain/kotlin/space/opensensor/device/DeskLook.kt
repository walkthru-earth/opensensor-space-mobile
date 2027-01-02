package space.opensensor.device

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** What a desk says about itself, asked once for both ways to a place when a card opens. */
internal class DeskLook(private val ports: HostedPlacePorts, private val time: TimeSource) {
    private class Said(val place: HostedPlace, val says: DeskSays, val at: TimeMark)

    private val one = Mutex()
    private var last: Said? = null

    suspend fun of(place: HostedPlace): DeskSays = one.withLock {
        last?.takeIf { it.place == place && it.at.elapsedNow() < SAME }?.says ?: ports.desk(place).says().also { last = Said(place, it, time.markNow()) }
    }

    private companion object {
        /** Long enough for two questions of one card that opens. */
        val SAME = 2.seconds
    }
}
