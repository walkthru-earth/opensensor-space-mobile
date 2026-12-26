@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.designsystem

import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

private val FIELD = Regex("([A-Za-z])\\1*")

/** One `Intl.DateTimeFormat` per language and field. Making one is slow, and a year of History asks for hundreds of dates. */
private val formats = HashMap<String, JsAny>()

/**
 * A date with a CLDR [pattern], in the browser's language and with Latin digits. `Intl` takes no pattern,
 * so it gives the words and this puts the fields where the pattern has them. [wallMs] is the time on the
 * wall clock counted as if it were UTC, so every time zone works. It knows `EEE`, `EEEE`, `d`, `MMM`, `MMMM`, `y`,
 * `yyyy`, `HH` and `mm`.
 */
fun formatBrowserDate(wallMs: Long, pattern: String, languageTag: String = browserLanguage()): String {
    // A month beside a day has another form than one alone in some languages.
    val withDay = 'd' in pattern
    return FIELD.replace(pattern) { field ->
        when (field.value) {
            "HH" -> twoDigits(wallMs.mod(1.days.inWholeMilliseconds) / 1.hours.inWholeMilliseconds)
            "mm" -> twoDigits(wallMs.mod(1.hours.inWholeMilliseconds) / 1.minutes.inWholeMilliseconds)
            "d" -> datePart(wallMs, languageTag, "day", "numeric", withDay)
            "MMM" -> datePart(wallMs, languageTag, "month", "short", withDay)
            "MMMM" -> datePart(wallMs, languageTag, "month", "long", withDay)
            "y", "yyyy" -> datePart(wallMs, languageTag, "year", "numeric", withDay = false)
            "EEE" -> datePart(wallMs, languageTag, "weekday", "short", withDay = false)
            "EEEE" -> datePart(wallMs, languageTag, "weekday", "long", withDay = false)
            else -> error("no browser form of the date field ${field.value}")
        }
    }
}

private fun twoDigits(value: Long): String = value.toString().padStart(2, '0')

private fun datePart(wallMs: Long, languageTag: String, type: String, style: String, withDay: Boolean): String {
    val format = formats.getOrPut("$languageTag $type $style $withDay") { dateFormat(languageTag, type, style, withDay) }
    return partOf(format, wallMs.toDouble(), type)
}

private fun browserLanguage(): String = js("navigator.language")

private fun dateFormat(languageTag: String, type: String, style: String, withDay: Boolean): JsAny = js(
    """new Intl.DateTimeFormat(languageTag,
        Object.assign({ calendar: 'gregory', numberingSystem: 'latn', timeZone: 'UTC' }, withDay ? { day: 'numeric' } : {}, { [type]: style }))""",
)

private fun partOf(format: JsAny, wallMs: Double, type: String): String = js("format.formatToParts(new Date(wallMs)).find(part => part.type === type).value")
