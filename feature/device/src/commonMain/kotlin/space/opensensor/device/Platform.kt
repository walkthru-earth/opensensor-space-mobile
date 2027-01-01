package space.opensensor.device

import kotlinx.datetime.TimeZone

/**
 * [epochS] in [zone] with a CLDR date [pattern] in the phone's locale, so the names of days and months follow the app
 * language. The digits are Latin in every language ([space.opensensor.units.latinDigits]).
 */
internal expect fun formatEpoch(epochS: Long, zone: TimeZone, pattern: String): String
