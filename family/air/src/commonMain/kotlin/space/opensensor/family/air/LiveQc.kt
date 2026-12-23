package space.opensensor.family.air

import space.opensensor.data.protocol.LiveReading
import space.opensensor.model.Datastream

/**
 * The quality rules on the live samples of one thing (issue #91), those of the model of the sensor a
 * sample is read by ([airNow]), [QcRules] for a Plantower sensor and [SensirionQc] for a SEN63C or SPS30. LIVE is the same row
 * the board queues for storage, so a window of recent samples gives the checks the neighbours they
 * need. [add] returns the flags of the newest sample, and never changes a value.
 *
 * A spike needs the row after it, so the newest sample can never be a spike. The flatline, PM2.5
 * above PM10 and high humidity checks apply as soon as their data is there. Only samples whose
 * sensor reports valid join the window. A sample read again (the same `seq`) is not
 * added twice. Each particle sensor has its own window, so a handoff to one that stands in and back
 * never mixes their rows. Use one [LiveQc] per thing, a new thing needs a new one. LIVE carries no device
 * status, so the fan speed rule runs on stored rows only. A model without rules has no flag.
 */
class LiveQc(private val capacity: Int = QcRules.FLATLINE_ROWS + 10) {
    /** The recent rows of one sensor, the last sequence added and the flags of its newest row. */
    private class Window {
        val rows = ArrayDeque<QcRow>()
        var last: Long? = null
        var flags = QcFlags.NONE
    }

    /** One window per PM2.5 column, so the rows of a sensor that stands in never judge another. */
    private val windows = HashMap<String, Window>()

    /**
     * Adds [live], received at [receivedAtMs], and returns the flags of the newest sample of its
     * sensor, or [QcFlags.NONE] when [live] is missing or its sensor is not valid. The
     * time of the sample is its own `utc`, else [receivedAtMs].
     */
    fun add(live: LiveReading?, receivedAtMs: Long?): Int {
        if (live == null || !live.pmValid) return QcFlags.NONE
        val column = live.airNow?.pm25 ?: return QcFlags.NONE
        val procedure = column.sensor?.procedure
        if (procedure in SensirionQc.PROCEDURES) return rowOf(live, 0L).run { SensirionQc.flags(pm25, pm10, rh, fanWarning = false) }
        if (procedure !in AirProperty.PLANTOWER) return QcFlags.NONE
        val timeMs = live.value(LiveReading.EVENT_TIME_UTC_US)?.let { (it / 1_000).toLong() } ?: receivedAtMs ?: return QcFlags.NONE
        val window = windows.getOrPut(column.name) { Window() }
        val seq = live.sample.seq
        if (seq != null) {
            if (seq == window.last) return window.flags
            window.last = seq
        }
        window.rows.addLast(rowOf(live, timeMs))
        while (window.rows.size > capacity) window.rows.removeFirst()
        window.flags = QcRules.flags(window.rows.toList()).last()
        return window.flags
    }

    private fun rowOf(live: LiveReading, timeMs: Long): QcRow {
        val air = live.airNow
        fun value(ds: Datastream?): Double = ds?.let { live.value(it.name) } ?: Double.NaN
        val bins = air?.bins.orEmpty().filter { live.declares(it.name) }
        val counts = bins.map { live.value(it.name) }
        return QcRow(
            timeMs = timeMs,
            pm1 = value(air?.pm1),
            pm25 = value(air?.pm25),
            pm10 = value(air?.pm10),
            // A board without counts, or a sample missing one of them, skips the checks that read counts.
            counts = if (bins.isEmpty() || counts.any { it == null }) null else IntArray(bins.size) { counts[it]!!.toInt() },
            rh = value(air?.humidity),
        )
    }
}
