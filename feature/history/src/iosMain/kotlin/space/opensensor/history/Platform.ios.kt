package space.opensensor.history

import kotlinx.datetime.TimeZone
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSLocale
import platform.Foundation.NSTimeZone
import platform.Foundation.currentLocale
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.timeZoneWithName
import space.opensensor.units.latinDigits

internal actual fun formatEpoch(epochS: Long, zone: TimeZone, pattern: String): String =
    formatEpoch(epochS, zone, pattern, NSLocale.currentLocale)

internal fun formatEpoch(epochS: Long, zone: TimeZone, pattern: String, locale: NSLocale): String {
    val formatter = NSDateFormatter()
    formatter.locale = locale
    formatter.dateFormat = pattern
    NSTimeZone.timeZoneWithName(zone.id)?.let { formatter.timeZone = it }
    return latinDigits(formatter.stringFromDate(NSDate.dateWithTimeIntervalSince1970(epochS.toDouble())))
}
