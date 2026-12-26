package space.opensensor.history

import kotlinx.datetime.TimeZone
import kotlinx.datetime.offsetAt
import space.opensensor.designsystem.formatBrowserDate
import kotlin.time.Instant

internal actual fun formatEpoch(epochS: Long, zone: TimeZone, pattern: String): String {
    val offsetS = zone.offsetAt(Instant.fromEpochSeconds(epochS)).totalSeconds
    return formatBrowserDate((epochS + offsetS) * 1_000, pattern)
}
