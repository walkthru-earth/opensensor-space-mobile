package space.opensensor.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DatePickerFormatter
import androidx.compose.material3.DateRangePickerDefaults
import androidx.compose.material3.DateRangePickerState
import androidx.compose.material3.DisplayMode
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import space.opensensor.settings.resources.Res
import space.opensensor.settings.resources.storage_date_calendar
import space.opensensor.settings.resources.storage_date_end
import space.opensensor.settings.resources.storage_date_not_allowed
import space.opensensor.settings.resources.storage_date_order
import space.opensensor.settings.resources.storage_date_start
import space.opensensor.settings.resources.storage_date_wrong
import space.opensensor.units.latinDigits

/** The phone's short date pattern, for the order and the separator of a typed date. */
@Composable
internal expect fun localDatePattern(): String

/** The order of a typed date, eight digits with a separator after each part, as Material's picker has it. */
internal class TypedDateFormat private constructor(val pattern: String) {
    private val digits = pattern.filter { it.isLetter() }
    private val separators = pattern.indices.filter { !pattern[it].isLetter() }

    /** The digits of [text] in the Latin set, at most a full date. */
    fun digitsOf(text: String): String = latinDigits(text).filter { it in '0'..'9' }.take(digits.length)

    fun isFull(typed: String): Boolean = typed.length == digits.length

    /** The UTC epoch day of a full date, null when there is no such day. */
    fun epochDay(typed: String): Long? {
        if (!isFull(typed)) return null
        fun part(letter: Char) = typed.filterIndexed { i, _ -> digits[i] == letter }.toInt()
        return epochDayOf(part('y'), part('M'), part('d'))
    }

    /** The digits that [epochDay] types. */
    fun typed(epochDay: Long): String {
        val parts = isoDate(epochDay).split('-').let { (y, m, d) -> mapOf('y' to y.padStart(4, '0'), 'M' to m, 'd' to d) }
        return digits.toList().distinct().joinToString("") { parts.getValue(it) }
    }

    /** Shows the separators between the typed digits. The field itself holds digits only. */
    val separated = VisualTransformation { text ->
        // A separator shows once a digit follows it.
        val shown = separators.filterIndexed { i, at -> text.length > at - i }
        val out = StringBuilder(text.text).apply { shown.forEach { insert(it, pattern[it]) } }
        TransformedText(
            AnnotatedString(out.toString()),
            object : OffsetMapping {
                override fun originalToTransformed(offset: Int): Int = offset + shown.filterIndexed { i, at -> offset > at - i }.size

                override fun transformedToOriginal(offset: Int): Int = offset - shown.count { it < offset }
            },
        )
    }

    companion object {
        /** From a platform [pattern] such as `d/M/yy`. A pattern without all three parts reads as `yyyy-MM-dd`. */
        fun of(pattern: String): TypedDateFormat {
            val parts = pattern.filter { it in "dMy" }.toList().distinct()
            val separator = pattern.firstOrNull { it in "/-." } ?: '-'
            if (parts.size != 3) return TypedDateFormat("yyyy-MM-dd")
            return TypedDateFormat(parts.joinToString(separator.toString()) { if (it == 'y') "yyyy" else "$it$it" })
        }
    }
}

/** Why the typed dates are not a range. */
internal enum class TypedDateProblem { WRONG, NOT_ALLOWED, ORDER }

/** The two typed dates as they stand. [complete] says that they are a range, or that both are empty. */
internal class TypedDates(val startDay: Long?, val endDay: Long?, val complete: Boolean, val problem: TypedDateProblem?)

/** Reads the digits of both fields. A problem shows only for a date typed in full. */
internal fun typedDates(format: TypedDateFormat, start: String, end: String, allowed: (Long) -> Boolean): TypedDates {
    val startDay = format.epochDay(start)
    val endDay = format.epochDay(end)
    val days = listOfNotNull(startDay, endDay)
    val problem = when {
        (format.isFull(start) && startDay == null) || (format.isFull(end) && endDay == null) -> TypedDateProblem.WRONG
        !days.all(allowed) -> TypedDateProblem.NOT_ALLOWED
        startDay != null && endDay != null && startDay > endDay -> TypedDateProblem.ORDER
        else -> null
    }
    val complete = problem == null && if (startDay == null) start.isEmpty() && end.isEmpty() else end.isEmpty() || endDay != null
    return TypedDates(startDay.takeIf { complete }, endDay.takeIf { complete }, complete, problem)
}

/**
 * The typed dates of a range picker. Material's own fields read only the digits of the locale they
 * run in, so these read Latin, Arabic-Indic and Persian digits alike and put the result in [state].
 * [onComplete] says whether the fields hold a range or nothing at all.
 */
@Composable
internal fun DateRangeEntry(state: DateRangePickerState, formatter: DatePickerFormatter, title: @Composable () -> Unit, onComplete: (Boolean) -> Unit) {
    val format = TypedDateFormat.of(localDatePattern())
    var start by rememberSaveable { mutableStateOf(state.selectedStartDateMillis?.let { format.typed(it.floorDiv(DAY_MS)) }.orEmpty()) }
    var end by rememberSaveable { mutableStateOf(state.selectedEndDateMillis?.let { format.typed(it.floorDiv(DAY_MS)) }.orEmpty()) }

    fun read() = typedDates(format, start, end) { yearOf(it) in state.yearRange && state.selectableDates.isSelectableDate(it * DAY_MS) }

    fun apply() {
        val dates = read()
        state.setSelection(dates.startDay?.times(DAY_MS), dates.endDay?.times(DAY_MS))
        onComplete(dates.complete)
    }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        title()
        DateRangePickerDefaults.DateRangePickerHeadline(
            selectedStartDateMillis = state.selectedStartDateMillis,
            selectedEndDateMillis = state.selectedEndDateMillis,
            displayMode = DisplayMode.Input,
            dateFormatter = formatter,
            modifier = Modifier.padding(horizontal = 24.dp),
        )
        DateField(stringResource(Res.string.storage_date_start), start, format) {
            start = it
            apply()
        }
        DateField(stringResource(Res.string.storage_date_end), end, format) {
            end = it
            apply()
        }
        read().problem?.let { problem ->
            Text(
                when (problem) {
                    TypedDateProblem.WRONG -> stringResource(Res.string.storage_date_wrong, format.pattern.uppercase())
                    TypedDateProblem.NOT_ALLOWED -> stringResource(Res.string.storage_date_not_allowed)
                    TypedDateProblem.ORDER -> stringResource(Res.string.storage_date_order)
                },
                modifier = Modifier.padding(horizontal = 24.dp).semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        TextButton(onClick = { state.displayMode = DisplayMode.Picker }, modifier = Modifier.padding(horizontal = 12.dp)) {
            Text(stringResource(Res.string.storage_date_calendar))
        }
    }
}

@Composable
private fun DateField(label: String, typed: String, format: TypedDateFormat, onTyped: (String) -> Unit) {
    val pattern = format.pattern.uppercase()
    OutlinedTextField(
        value = typed,
        onValueChange = { onTyped(format.digitsOf(it)) },
        // The spoken label names the order, as the placeholder shows it.
        label = { Text(label, Modifier.semantics { contentDescription = "$label, $pattern" }) },
        placeholder = { Text(pattern, Modifier.clearAndSetSemantics {}) },
        singleLine = true,
        visualTransformation = format.separated,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
    )
}
