package space.opensensor.family.air

import space.opensensor.model.RowCheck
import space.opensensor.model.RowValues

/**
 * The quality rules of the Sensirion SEN63C and SPS30 on a thing-day of stored rows (#91), the same for
 * a model on every board. `docs/air-quality-checks.md` holds the reasons and the sources.
 *
 * Two rules leave a row out of the clean values. PM2.5 above PM10, which cannot happen, and the fan
 * speed warning of the sensor's own [status] register. Humidity above the recommended range is a note
 * that keeps the row. There is no stuck and no spike rule, since no real data supports one.
 *
 * A rule runs only where its inputs are. An SPS30 with firmware before 2.2 has no status register, so
 * its [status] is null in every row, the fan rule does not run, and nothing says the fan is fine. The
 * SPS30 has no humidity of its own and never takes that of another particle sensor.
 */
data class SensirionQc(
    /** The sensor model, the template's `opensensor:procedure`. */
    override val key: String,
    val pm25: String,
    val pm10: String?,
    val rh: String?,
    /** The device status column, and the mask of its fan speed warning, as the template declares them. */
    val status: String?,
    val fanWarning: Long,
    override val judged: Set<String>,
) : RowCheck {
    override val id: String get() = "$ID_PREFIX$key-v$VERSION"

    override val notes: Int get() = QcFlags.NOTES

    override val columns: List<String> = listOf(pm25, pm10.orEmpty(), rh.orEmpty(), status.orEmpty())

    override fun flags(timeMs: LongArray, values: List<RowValues>): IntArray {
        val (pm25, pm10, rh, status) = values
        return IntArray(timeMs.size) { i -> flags(pm25[i], pm10[i], rh[i], status[i].let { it.isFinite() && it.toLong() and fanWarning != 0L }) }
    }

    companion object {
        const val ID_PREFIX = "air-qc-"

        /** The version of these rules. A change rebuilds the days of the sensors they judge, and no other. */
        const val VERSION = 1

        /** The humidity range Sensirion recommends for both sensors, in percent. */
        const val HUMIDITY_MIN_PERCENT = 20.0
        const val HUMIDITY_MAX_PERCENT = 80.0

        /** The `classification:bitfields` name of the fan speed warning in a template. */
        const val FAN_WARNING_FIELD = "fan-speed-warning"

        /** The models these rules are for, by `opensensor:procedure`. */
        val PROCEDURES: Set<String> = setOf("sen63c", "sps30")

        /** The flags of one row, `NaN` for a missing value. A row without a mass has none. */
        fun flags(pm25: Double, pm10: Double, rh: Double, fanWarning: Boolean): Int {
            if (!pm25.isFinite() && !pm10.isFinite()) return QcFlags.NONE
            var out = QcFlags.NONE
            if (pm25.isFinite() && pm10.isFinite() && pm25 - pm10 > QcRules.PM25_ABOVE_PM10_TOLERANCE) out = out or QcFlags.PM25_ABOVE_PM10
            if (fanWarning) out = out or QcFlags.FAN_SPEED
            if (rh.isFinite() && rh > HUMIDITY_MAX_PERCENT) out = out or QcFlags.HUMIDITY_ABOVE_RECOMMENDED
            return out
        }
    }
}
