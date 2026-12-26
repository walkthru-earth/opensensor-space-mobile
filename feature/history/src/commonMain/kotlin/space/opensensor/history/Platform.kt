package space.opensensor.history

import kotlinx.datetime.TimeZone

/**
 * [epochS] in [zone] with a CLDR date [pattern] ("HH:mm", "EEE d MMM", "MMM yyyy") in
 * the phone's locale, so month and weekday names follow the app language. Android formats with
 * `java.time`, iOS with `NSDateFormatter`, a browser with `Intl` (`formatBrowserDate`, which knows the
 * letters the screens use). All read the same CLDR pattern letters.
 * The digits are Latin in every language ([space.opensensor.units.latinDigits]).
 */
internal expect fun formatEpoch(epochS: Long, zone: TimeZone, pattern: String): String
