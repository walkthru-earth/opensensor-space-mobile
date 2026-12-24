package space.opensensor.strings

import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Every screen shows Latin digits in every language (docs/screens.md, Languages). Arabic in Egypt is the
 * locale to try, its own digits are Arabic-Indic. Android resources follow the locale for `%d`, and
 * Compose resources never do.
 */
class LatinDigitsLintTest {
    private val egypt = Locale.forLanguageTag("ar-EG")

    private fun String.localDigits() = any { it > '9' && it.isDigit() }

    @Test
    fun androidStringsShowLatinDigitsInEgypt() {
        // The check is worth nothing where the locale has Latin digits anyway.
        assertTrue(String.format(egypt, "%1\$d", 24).localDigits(), "ar-EG has its own digits")
        val android = Catalogues.all().filterNot(Catalogues::isCompose)
        assertTrue(android.any { Catalogues.relative(it) == "app/src/main/res/values-ar/strings.xml" })
        val numbers = Array<Any>(9) { 24 }
        val mixed = android.flatMap { file ->
            Catalogues.parse(file).filter { (_, text) -> String.format(egypt, text, *numbers).localDigits() }.map { (key, _) -> "${Catalogues.relative(file)} $key" }
        }
        assertTrue(mixed.isEmpty(), "a number goes in as %1\$s, not %1\$d\n${mixed.joinToString("\n")}")
    }

    /** `java.time` patterns write Latin digits in any locale unless a DecimalStyle asks for others. */
    @Test
    fun javaTimePatternsShowLatinDigitsInEgypt() {
        val shown = DateTimeFormatter.ofPattern("EEE d MMM uuuu HH:mm", egypt).format(LocalDateTime.of(2026, 12, 24, 9, 5))
        assertEquals(false, shown.localDigits(), shown)
        assertTrue(shown.endsWith("2026 09:05"), shown)
    }

    /** Formatters that write the digits of the region. An iOS date passes through `latinDigits` on the same line. */
    private val regional = Regex(
        """\b(NumberFormat|NSNumberFormatter|DecimalFormat|SimpleDateFormat|DecimalStyle|DateUtils|localizedStringFrom\w+|ofLocalized\w+|localizedBy|formatFileSize|formatShortFileSize|rememberDatePickerState|rememberDateRangePickerState|TimePicker|String\.format)\b|\.stringFromDate\(|"\.format\(""",
    )

    private fun leaks(line: String) = regional.containsMatchIn(line) && "latinDigits(" !in line

    @Test
    fun noFormatterWritesTheDigitsOfTheRegion() {
        val roots = listOf("app", "feature", "ui", "family", "ios/shared").map { File(Catalogues.root, it) }
        val main = Regex(""".*/src/(main|\w+Main)/.*\.kt""")
        val files = roots.flatMap { root ->
            root.walkTopDown().onEnter { it.name != "build" }.filter { it.isFile && main.matches(it.invariantSeparatorsPath) }.toList()
        }
        assertTrue(files.count { "stringFromDate(" in it.readText() } >= 3, "the iOS date formatters are scanned")
        val found = files.flatMap { file ->
            file.readLines().mapIndexedNotNull { i, line ->
                if (line.trim().startsWith("*") || line.trim().startsWith("/") || !leaks(line)) null else "${Catalogues.relative(file)}:${i + 1} ${line.trim()}"
            }
        }
        assertTrue(found.isEmpty(), "these write the digits of the region, see latinDigits\n${found.joinToString("\n")}")
    }

    @Test
    fun theRuleCatchesAFormatter() {
        listOf("return formatter.stringFromDate(date)", "\"%d\".format(n)", "NumberFormat.getInstance()", "val f = NSNumberFormatter()").forEach { assertTrue(leaks(it), it) }
        listOf("return latinDigits(formatter.stringFromDate(date))", "units.format(value, unit, 1)").forEach { assertEquals(false, leaks(it), it) }
    }
}
