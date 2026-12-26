package space.opensensor.demo

import space.opensensor.data.protocol.LiveReading
import space.opensensor.data.protocol.LiveSample
import space.opensensor.model.BoardTemplate
import space.opensensor.model.Datastream
import kotlin.math.roundToLong
import kotlin.random.Random

/**
 * The LIVE object of the demo board, built from its board template alone. Every `firmware.live_keys`
 * entry gets a value of [DemoValues], so this names no sensor and works for any template.
 *
 * The header keys ([LiveSample.HEADER]) and the UTC key ([LiveReading.EVENT_TIME_UTC_US]) come from
 * the caller.
 */
internal class DemoLive(template: BoardTemplate, rnd: Random) {

    private val streams: List<Pair<String, Datastream?>> = template.liveKeys
        .filter { (column, key) -> key !in LiveSample.HEADER && column != LiveReading.EVENT_TIME_UTC_US }
        .map { (column, key) -> key to template.datastream(column) }

    /** The LIVE key of the UTC time, when the template gives one. */
    private val utcKey: String? = template.liveKeys[LiveReading.EVENT_TIME_UTC_US]

    private val values = DemoValues(template, streams.mapNotNull { it.second }, rnd)

    /** Move every ranged value one small step. */
    fun step() = values.step()

    /** The LIVE JSON with [seq] and, once the clock is set, [utcUs] in microseconds since the epoch. */
    fun json(seq: Long, utcUs: Long?): String = buildString {
        append("{\"").append(LiveSample.SEQ).append("\":").append(seq)
        if (utcKey != null && utcUs != null) append(",\"").append(utcKey).append("\":").append(utcUs)
        for ((key, stream) in streams) {
            append(",\"").append(key).append("\":")
            append(if (stream == null) "null" else format(stream, values[stream]))
        }
        append('}')
    }

    private fun format(stream: Datastream, value: Double): String =
        if (stream.isInteger) value.roundToLong().toString() else ((value * 10).roundToLong() / 10.0).toString()
}
