package space.opensensor.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DatePickerFormatter
import androidx.compose.material3.DateRangePickerState
import androidx.compose.material3.DisplayMode
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import space.opensensor.designsystem.BodyText
import space.opensensor.designsystem.FitText
import space.opensensor.designsystem.listSeparator
import space.opensensor.designsystem.rangeText
import space.opensensor.designsystem.spokenList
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

/** Why a typed date is not part of a range. */
internal enum class TypedDateProblem { WRONG, NOT_ALLOWED, ORDER }

/** The two typed dates as they stand. [range] is null until both are full, valid and in order. */
internal class TypedDates(val range: OldFilesRange?, val startProblem: TypedDateProblem?, val endProblem: TypedDateProblem?)

/** Reads the digits of both fields. A problem shows only for a date typed in full, on the field that has it. */
internal fun typedDates(format: TypedDateFormat, start: String, end: String, allowed: (Long) -> Boolean): TypedDates {
    fun problem(typed: String): TypedDateProblem? {
        if (!format.isFull(typed)) return null
        val day = format.epochDay(typed) ?: return TypedDateProblem.WRONG
        return if (allowed(day)) null else TypedDateProblem.NOT_ALLOWED
    }
    val startProblem = problem(start)
    val endProblem = problem(end)
    val from = format.epochDay(start).takeIf { startProblem == null }
    val to = format.epochDay(end).takeIf { endProblem == null }
    if (from == null || to == null) return TypedDates(null, startProblem, endProblem)
    if (from > to) return TypedDates(null, null, TypedDateProblem.ORDER)
    return TypedDates(OldFilesRange(from, to), null, null)
}

/** The digits of the two typed dates in the order of [format]. They start as the selection of the picker when its typed mode opens. */
@Stable
internal class DateRangeDraft(private var format: TypedDateFormat, start: String, end: String) {
    var start by mutableStateOf(start)
    var end by mutableStateOf(end)

    /** Moves the digits to the order of [new] after a change of language. A whole date stays the same day, and half a date goes. */
    fun follow(new: TypedDateFormat) {
        if (new.pattern == format.pattern) return
        fun read(typed: String) = format.epochDay(typed)?.let(new::typed).orEmpty()
        start = read(start)
        end = read(end)
        format = new
    }

    companion object {
        /** Keeps the digits with their order. */
        val Saver = listSaver<DateRangeDraft, String>(
            save = { listOf(it.format.pattern, it.start, it.end) },
            restore = { (pattern, start, end) -> DateRangeDraft(TypedDateFormat.of(pattern), start, end) },
        )
    }
}

/** The draft of [state], new each time [typing] starts. It follows [format], which changes with the app's language. */
@Composable
internal fun rememberDateRangeDraft(state: DateRangePickerState, format: TypedDateFormat, typing: Boolean): DateRangeDraft {
    val draft = rememberSaveable(typing, saver = DateRangeDraft.Saver) {
        fun typed(millis: Long?) = millis?.let { format.typed(it.floorDiv(DAY_MS)) }.orEmpty()
        DateRangeDraft(format, typed(state.selectedStartDateMillis), typed(state.selectedEndDateMillis))
    }
    return remember(draft, format.pattern) { draft.apply { follow(format) } }
}

/** Whether the picker of this state offers [epochDay]. */
internal fun DateRangePickerState.offers(epochDay: Long): Boolean = yearOf(epochDay) in yearRange && selectableDates.isSelectableDate(epochDay * DAY_MS)

/**
 * The typed dates of a range picker. Material's own fields read only the digits of the locale they
 * run in, so these read Latin, Arabic-Indic and Persian digits alike. [state] keeps the range set
 * before while the person types. A whole valid range reaches it on the way back to the calendar.
 */
@Composable
internal fun DateRangeEntry(state: DateRangePickerState, draft: DateRangeDraft, format: TypedDateFormat, formatter: DatePickerFormatter, title: @Composable () -> Unit) {
    val dates = typedDates(format, draft.start, draft.end, state::offers)
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        title()
        DateRangeHeadline(dates.range?.let { it.fromEpochDay * DAY_MS }, dates.range?.let { it.toEpochDay * DAY_MS }, state, formatter, Modifier.padding(horizontal = 24.dp))
        DateField(stringResource(Res.string.storage_date_start), draft.start, format, dates.startProblem) { draft.start = it }
        DateField(stringResource(Res.string.storage_date_end), draft.end, format, dates.endProblem) { draft.end = it }
        TextButton(
            onClick = {
                dates.range?.let { state.setSelection(it.fromEpochDay * DAY_MS, it.toEpochDay * DAY_MS) }
                state.displayMode = DisplayMode.Picker
            },
            modifier = Modifier.padding(horizontal = 12.dp),
        ) {
            FitText(stringResource(Res.string.storage_date_calendar))
        }
    }
}

/**
 * The chosen range, or the names of the dates still to choose, in one text that wraps between words. Material's
 * own headline is one row, which breaks End date letter by letter at large text.
 */
@Composable
internal fun DateRangeHeadline(startMillis: Long?, endMillis: Long?, state: DateRangePickerState, formatter: DatePickerFormatter, modifier: Modifier = Modifier) {
    val start = stringResource(Res.string.storage_date_start)
    val end = stringResource(Res.string.storage_date_end)
    fun date(millis: Long?, spoken: Boolean) = state.dateText(formatter, millis, spoken)
    val spoken = rangeText(date(startMillis, true) ?: start, date(endMillis, true) ?: end)
    // An open dialog lays the new words out before it turns to the other side, and the text keeps that side.
    key(LocalLayoutDirection.current) {
        BodyText(
            rangeText(date(startMillis, false) ?: start, date(endMillis, false) ?: end),
            modifier.semantics {
                liveRegion = LiveRegionMode.Polite
                contentDescription = spoken
            },
            style = MaterialTheme.typography.titleLarge,
            heading = true,
        )
    }
}

/** One typed date. A [problem] marks the field as an error and says why below it, for a screen reader with the field's name. */
@Composable
private fun DateField(label: String, typed: String, format: TypedDateFormat, problem: TypedDateProblem?, onTyped: (String) -> Unit) {
    val pattern = format.pattern.uppercase()
    val reason = when (problem) {
        null -> null
        TypedDateProblem.WRONG -> stringResource(Res.string.storage_date_wrong, pattern)
        TypedDateProblem.NOT_ALLOWED -> stringResource(Res.string.storage_date_not_allowed)
        TypedDateProblem.ORDER -> stringResource(Res.string.storage_date_order)
    }
    val spoken = reason?.let { spokenList(listOf(label, it), listSeparator()) }
    OutlinedTextField(
        value = typed,
        onValueChange = { onTyped(format.digitsOf(it)) },
        // The spoken label names the order, as the placeholder shows it.
        label = { Text(label, Modifier.semantics { contentDescription = "$label, $pattern" }) },
        placeholder = { Text(pattern, Modifier.clearAndSetSemantics {}) },
        singleLine = true,
        isError = reason != null,
        supportingText = reason?.let {
            {
                Text(
                    it,
                    Modifier.semantics {
                        liveRegion = LiveRegionMode.Polite
                        contentDescription = spoken.orEmpty()
                    },
                )
            }
        },
        visualTransformation = format.separated,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).semantics { if (reason != null) error(reason) },
    )
}
