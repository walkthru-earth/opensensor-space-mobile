package space.opensensor.discover

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import kotlinx.datetime.LocalDate
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringArrayResource
import org.jetbrains.compose.resources.stringResource
import space.opensensor.designsystem.preferredLanguage
import space.opensensor.discover.resources.Res
import space.opensensor.discover.resources.discover_add_sensor
import space.opensensor.discover.resources.discover_all_measurements
import space.opensensor.discover.resources.discover_area_count
import space.opensensor.discover.resources.discover_areas_in_view
import space.opensensor.discover.resources.discover_average_summary
import space.opensensor.discover.resources.discover_avg
import space.opensensor.discover.resources.discover_clear_filter
import space.opensensor.discover.resources.discover_covers
import space.opensensor.discover.resources.discover_covers_more
import space.opensensor.discover.resources.discover_data_openaq
import space.opensensor.discover.resources.discover_data_to
import space.opensensor.discover.resources.discover_day_month
import space.opensensor.discover.resources.discover_day_month_year
import space.opensensor.discover.resources.discover_explore
import space.opensensor.discover.resources.discover_first_run
import space.opensensor.discover.resources.discover_first_run_near
import space.opensensor.discover.resources.discover_higher_than
import space.opensensor.discover.resources.discover_includes_own
import space.opensensor.discover.resources.discover_live
import space.opensensor.discover.resources.discover_load_failed
import space.opensensor.discover.resources.discover_loading
import space.opensensor.discover.resources.discover_map_failed
import space.opensensor.discover.resources.discover_map_label
import space.opensensor.discover.resources.discover_map_slow
import space.opensensor.discover.resources.discover_max
import space.opensensor.discover.resources.discover_min
import space.opensensor.discover.resources.discover_months_short
import space.opensensor.discover.resources.discover_mood_info1
import space.opensensor.discover.resources.discover_mood_info2
import space.opensensor.discover.resources.discover_mood_info_title
import space.opensensor.discover.resources.discover_more
import space.opensensor.discover.resources.discover_no_areas
import space.opensensor.discover.resources.discover_no_health_scale
import space.opensensor.discover.resources.discover_not_measured
import space.opensensor.discover.resources.discover_off_scale
import space.opensensor.discover.resources.discover_own_heading
import space.opensensor.discover.resources.discover_own_open
import space.opensensor.discover.resources.discover_own_show
import space.opensensor.discover.resources.discover_past_age
import space.opensensor.discover.resources.discover_past_fair
import space.opensensor.discover.resources.discover_past_fresh
import space.opensensor.discover.resources.discover_past_hazy
import space.opensensor.discover.resources.discover_past_poor
import space.opensensor.discover.resources.discover_past_smoky
import space.opensensor.discover.resources.discover_past_thick
import space.opensensor.discover.resources.discover_past_week
import space.opensensor.discover.resources.discover_public_off
import space.opensensor.discover.resources.discover_public_turn_on
import space.opensensor.discover.resources.discover_range_summary
import space.opensensor.discover.resources.discover_range_to
import space.opensensor.discover.resources.discover_read_failed
import space.opensensor.discover.resources.discover_real_cached
import space.opensensor.discover.resources.discover_real_data_to
import space.opensensor.discover.resources.discover_real_info
import space.opensensor.discover.resources.discover_reload
import space.opensensor.discover.resources.discover_retry
import space.opensensor.discover.resources.discover_scale_info1
import space.opensensor.discover.resources.discover_scale_info2
import space.opensensor.discover.resources.discover_scale_info2_real
import space.opensensor.discover.resources.discover_scale_mark
import space.opensensor.discover.resources.discover_scale_title
import space.opensensor.discover.resources.discover_sensors
import space.opensensor.discover.resources.discover_sheet_collapse
import space.opensensor.discover.resources.discover_sheet_expand
import space.opensensor.discover.resources.discover_show_data
import space.opensensor.discover.resources.discover_sources_own
import space.opensensor.discover.resources.discover_sources_own_none
import space.opensensor.discover.resources.discover_sources_public
import space.opensensor.discover.resources.discover_sources_public_cached
import space.opensensor.discover.resources.discover_spread_peak
import space.opensensor.discover.resources.discover_spread_summary
import space.opensensor.discover.resources.discover_stale
import space.opensensor.discover.resources.discover_steps_info1
import space.opensensor.discover.resources.discover_steps_title
import space.opensensor.discover.resources.discover_time_window
import space.opensensor.discover.resources.discover_unavailable
import space.opensensor.discover.resources.discover_updated_hours_ago
import space.opensensor.discover.resources.discover_updated_recently
import space.opensensor.discover.resources.discover_who_caption_compared
import space.opensensor.discover.resources.discover_who_caption_day
import space.opensensor.discover.resources.discover_who_info1
import space.opensensor.discover.resources.discover_who_info2
import space.opensensor.discover.resources.discover_who_info3
import space.opensensor.discover.resources.discover_who_mark
import space.opensensor.discover.resources.discover_who_step_spoken
import space.opensensor.discover.resources.discover_who_title
import space.opensensor.discover.resources.discover_window_24_hours
import space.opensensor.discover.resources.discover_window_7_days
import space.opensensor.discover.resources.discover_window_last_hour
import space.opensensor.discover.resources.discover_window_latest_day
import space.opensensor.discover.resources.discover_window_short_day
import space.opensensor.discover.resources.discover_window_short_hour
import space.opensensor.discover.resources.discover_window_short_latest_day
import space.opensensor.discover.resources.discover_window_short_week
import space.opensensor.family.air.WhoStep
import space.opensensor.map.mapInfoTitle
import space.opensensor.map.osmCredit
import space.opensensor.map.searchMapInfo
import space.opensensor.publicfeed.StepScale
import space.opensensor.strings.rememberAgoFormatter
import space.opensensor.strings.resources.sensor_unnamed
import space.opensensor.strings.resources.Res as SharedRes

/**
 * Every word Discover shows, read from this module's Compose resources
 * (`composeResources/values/strings.xml`), one catalogue for Android and iOS. Build it with
 * [discoverStrings]. Text with a count or arguments is a composable function, so plurals follow the
 * phone's language. Copy rules. No em or en dashes, no colons or semicolons. Minimal copy,
 * explanations live in info sheets.
 */
@Immutable
class DiscoverStrings internal constructor(
    val addSensor: String,
    val more: String,
    val windowLastHour: String,
    val window24Hours: String,
    val window7Days: String,
    /** The DAY window of a daily feed, its newest day of data. */
    val windowLatestDay: String,
    val scaleInfo: InfoText,
    /** [scaleInfo] for the daily public feed, one or more things, the latest day. */
    val scaleInfoReal: InfoText,
    val osm: String,
    val mapInfo: InfoText,
    val noAreas: String,
    /** Moves the map from a view with no public data to the nearest area that has some. */
    val showData: String,
    val notMeasured: String,
    val stale: String,
    val avg: String,
    val min: String,
    val max: String,
    val firstRunLine: String,
    /** [firstRunLine] when an area in view is near the user. */
    val firstRunNear: String,
    val explore: String,
    val allMeasurements: String,
    val unavailable: String,
    val loading: String,
    /** A cell's window read that failed after its retries, with [retry] beside it. */
    val readFailed: String,
    val retry: String,
    val updatedRecently: String,
    /** Short labels beside the time slider stops. The full window names are spoken. */
    val windowShortHour: String,
    val windowShortDay: String,
    val windowShortWeek: String,
    val windowShortLatestDay: String,
    /** The time pill, spoken only. Its state is the full window name. */
    val timeWindow: String,
    /** The phone's language, for step names a scale publishes ([stepName]). */
    val language: String,
    /** The short mark at the guideline on the legend and the charts. */
    val whoMark: String,
    /** [whoMark] for a published scale that is not WHO's. */
    val scaleMark: String,
    /** Legend caption and info title for a published scale that is not WHO's. */
    val stepsTitle: String,
    /** The legend info sheet for a published scale that is not WHO's. */
    val stepsInfo: InfoText,
    /** [stepsInfo] for the daily public feed. */
    val stepsInfoReal: InfoText,
    /** Legend caption in the 24 hour window, where the means match the guideline's averaging. */
    val whoCaptionDay: String,
    /** Legend caption in the last hour and 7 day windows. */
    val whoCaptionCompared: String,
    /** Legend caption for a property without a published health scale. */
    val noHealthScale: String,
    /** The legend info sheet for PM2.5 and PM10. */
    val whoInfo: InfoText,
    /** [whoInfo] for the daily public feed. */
    val whoInfoReal: InfoText,

    /** The legend info sheet at the Simple level. No guideline body, no numbers. */
    val moodInfo: InfoText,
    /** Joins two ends of a range, as in "15 to 25". */
    val to: String,
    /** The map's spoken name, followed by the chosen measurement. */
    val mapLabel: String,
    /** The sheet while "Show public sensors" is off, with [publicTurnOn] under it. */
    val publicOff: String,
    val publicTurnOn: String,
    /** The data attribution, opening the OpenAQ licenses. */
    val dataOpenAq: String,

    /** What the public data is and who it is from, in the info of the map data beside its credits. */
    val realInfo: String,
    /** The map engine did not open, and with it no reading loads. [reload] beside it where the app can start again. */
    val mapFailed: String,

    /** The map engine takes long to open, with [reload] beside it. */
    val mapSlow: String,
    val reload: String,

    /** The feed could not be read, with [retry] beside it. */
    val loadFailed: String,
    /** Short month names, January first, for [dayMonth]. */
    val monthsShort: List<String>,
    /** The sheet handle, spoken only. It says what a tap does next. */
    val sheetExpand: String,
    val sheetCollapse: String,
    /** Lets go of a pinned chart bar. */
    val clearFilter: String,
    /** The sheet's list of the user's own fixed Things, the list alternative to their map pins. */
    val ownHeading: String,
    /** An own Thing with no name. */
    val ownUnnamed: String,
    /** An own Thing the phone is linked to now. */
    val live: String,
    /** On a public area that folds in a sensor the user shares. */
    val includesOwn: String,
    /**
     * "12 min ago", the age in milliseconds of an own reading or of the kept public data, in the
     * shared words of every screen. Under a minute reads just now.
     */
    val ago: (Long) -> String,
    /** The phone's current year. A date of another year is shown with its year. */
    val thisYear: Int,
) {
    /** The data credit while the kept data is on screen, as in "OpenAQ, data to 8 Oct, cached 2 h ago". The data day comes first, the age is only the copy's. */
    @Composable
    fun realCached(date: LocalDate, age: String): String = stringResource(Res.string.discover_real_cached, dayMonth(date), age)

    /** The sources line of the own sensors, with the day of their newest reading on this phone. */
    @Composable
    fun sourcesOwn(newest: LocalDate?): String =
        if (newest == null) stringResource(Res.string.discover_sources_own_none) else stringResource(Res.string.discover_sources_own, dayMonth(newest))

    /** The sources line of the public feed, with its data day and, when kept, the age of the copy. */
    @Composable
    fun sourcesPublic(dataTo: LocalDate, cachedAge: String?): String = if (cachedAge == null) {
        stringResource(Res.string.discover_sources_public, dayMonth(dataTo))
    } else {
        stringResource(Res.string.discover_sources_public_cached, dayMonth(dataTo), cachedAge)
    }

    /** Spoken on an own Thing row. A tap opens the sensor. */
    @Composable
    fun ownOpen(name: String): String = stringResource(Res.string.discover_own_open, name)

    /** Spoken on the button that moves the map to an own Thing. */
    @Composable
    fun ownShow(name: String): String = stringResource(Res.string.discover_own_show, name)

    /** The data credit with its day, as in "OpenAQ, data to 8 Oct". */
    @Composable
    fun realDataTo(date: LocalDate): String = stringResource(Res.string.discover_real_data_to, dayMonth(date))

    /** "Data to 8 Oct", the last day a daily value measured. */
    @Composable
    fun dataTo(date: LocalDate): String = stringResource(Res.string.discover_data_to, dayMonth(date))

    /** "7 days to 8 Oct", the week window of data that is over. */
    @Composable
    fun weekTo(date: LocalDate): String = stringResource(Res.string.discover_past_week, dayMonth(date))

    /** "On 8 Oct it was getting hazy", the mood of a day that is over. */
    @Composable
    internal fun moodOn(step: WhoStep, date: LocalDate): String = stringResource(
        when (step) {
            WhoStep.GUIDELINE -> Res.string.discover_past_fresh
            WhoStep.IT4 -> Res.string.discover_past_fair
            WhoStep.IT3 -> Res.string.discover_past_hazy
            WhoStep.IT2 -> Res.string.discover_past_poor
            WhoStep.IT1 -> Res.string.discover_past_smoky
            WhoStep.ABOVE_IT1 -> Res.string.discover_past_thick
        },
        dayMonth(date),
    )

    /** "76 days ago", in whole words where the other ages are short, as it is the first thing to read. */
    @Composable
    internal fun age(past: PastDay): String = pluralStringResource(Res.plurals.discover_past_age, past.daysAgo, past.daysAgo)

    /** A short local date, day then month, and the year when it is not [thisYear]. */
    @Composable
    fun dayMonth(date: LocalDate): String {
        val month = monthsShort.getOrElse(date.month.ordinal) { date.month.name }
        return if (date.year == thisYear) {
            stringResource(Res.string.discover_day_month, date.day, month)
        } else {
            stringResource(Res.string.discover_day_month_year, date.day, month, date.year)
        }
    }

    /** The name of step [i] of [scale] in [language], so colour is never the only cue. */
    fun stepName(scale: StepScale, i: Int): String = scale.label(i, language)

    /** "Data covers Ghana, Egypt", with "and more" when [more] countries are left out. */
    @Composable
    fun covers(countries: String, more: Boolean): String =
        stringResource(if (more) Res.string.discover_covers_more else Res.string.discover_covers, countries)

    @Composable
    fun areasInView(n: Int): String = pluralStringResource(Res.plurals.discover_areas_in_view, n, n)

    @Composable
    fun sensors(n: Int): String = pluralStringResource(Res.plurals.discover_sensors, n, n)

    @Composable
    fun updatedHoursAgo(n: Int): String = pluralStringResource(Res.plurals.discover_updated_hours_ago, n, n)

    /** Under the hero chart, where the area sits among the areas in view (percent below). */
    @Composable
    fun higherThan(percent: Int): String = stringResource(Res.string.discover_higher_than, percent)

    /** Spoken summary of one range row. [min] or [max] may be null. */
    @Composable
    fun rangeSummary(label: String, avg: String, min: String?, max: String?, unit: String): String =
        if (min != null && max != null) {
            stringResource(Res.string.discover_range_summary, label, avg, min, max, unit)
        } else {
            stringResource(Res.string.discover_average_summary, label, avg, unit)
        }

    /** Spoken summary of a distribution chart. */
    @Composable
    fun spreadSummary(label: String, areas: Int, low: String, high: String, unit: String): String =
        pluralStringResource(Res.plurals.discover_spread_summary, areas, label, areas, low, high, unit)

    /** Spoken with a distribution chart, the range of the bar that holds the most areas. */
    @Composable
    fun spreadPeak(from: String, to: String, unit: String): String = stringResource(Res.string.discover_spread_peak, from, to, unit)

    /** Under a chart whose values run past its axis (highest value). */
    @Composable
    fun offScale(value: String): String = stringResource(Res.string.discover_off_scale, value)

    /** How many areas a touched bar holds. */
    @Composable
    fun areaCount(n: Int): String = pluralStringResource(Res.plurals.discover_area_count, n, n)

    /** Spoken legend step. [upTo] is null for the last step. */
    @Composable
    fun whoStepSpoken(name: String, upTo: String?, unit: String): String =
        if (upTo != null) stringResource(Res.string.discover_who_step_spoken, name, upTo, unit) else name
}

/** Discover's copy in the phone's language, from the shared Compose resources. */
@Composable
fun discoverStrings(thisYear: Int = localDay(nowEpochMillis()).year): DiscoverStrings = DiscoverStrings(
    thisYear = thisYear,
    publicOff = stringResource(Res.string.discover_public_off),
    publicTurnOn = stringResource(Res.string.discover_public_turn_on),
    dataOpenAq = stringResource(Res.string.discover_data_openaq),
    realInfo = stringResource(Res.string.discover_real_info),
    mapFailed = stringResource(Res.string.discover_map_failed),
    mapSlow = stringResource(Res.string.discover_map_slow),
    reload = stringResource(Res.string.discover_reload),
    loadFailed = stringResource(Res.string.discover_load_failed),
    monthsShort = stringArrayResource(Res.array.discover_months_short),
    sheetExpand = stringResource(Res.string.discover_sheet_expand),
    sheetCollapse = stringResource(Res.string.discover_sheet_collapse),
    clearFilter = stringResource(Res.string.discover_clear_filter),
    ownHeading = stringResource(Res.string.discover_own_heading),
    ownUnnamed = stringResource(SharedRes.string.sensor_unnamed),
    live = stringResource(Res.string.discover_live),
    includesOwn = stringResource(Res.string.discover_includes_own),
    ago = rememberAgoFormatter(seconds = false),
    addSensor = stringResource(Res.string.discover_add_sensor),
    more = stringResource(Res.string.discover_more),
    windowLastHour = stringResource(Res.string.discover_window_last_hour),
    window24Hours = stringResource(Res.string.discover_window_24_hours),
    window7Days = stringResource(Res.string.discover_window_7_days),
    windowLatestDay = stringResource(Res.string.discover_window_latest_day),
    scaleInfo = InfoText(
        stringResource(Res.string.discover_scale_title),
        listOf(stringResource(Res.string.discover_scale_info1), stringResource(Res.string.discover_scale_info2)),
    ),
    scaleInfoReal = InfoText(
        stringResource(Res.string.discover_scale_title),
        listOf(stringResource(Res.string.discover_scale_info1), stringResource(Res.string.discover_scale_info2_real)),
    ),
    osm = osmCredit(),
    mapInfo = InfoText(mapInfoTitle(), searchMapInfo().map { stringResource(it) }),
    noAreas = stringResource(Res.string.discover_no_areas),
    showData = stringResource(Res.string.discover_show_data),
    notMeasured = stringResource(Res.string.discover_not_measured),
    stale = stringResource(Res.string.discover_stale),
    avg = stringResource(Res.string.discover_avg),
    min = stringResource(Res.string.discover_min),
    max = stringResource(Res.string.discover_max),
    firstRunLine = stringResource(Res.string.discover_first_run),
    firstRunNear = stringResource(Res.string.discover_first_run_near),
    explore = stringResource(Res.string.discover_explore),
    allMeasurements = stringResource(Res.string.discover_all_measurements),
    unavailable = stringResource(Res.string.discover_unavailable),
    loading = stringResource(Res.string.discover_loading),
    readFailed = stringResource(Res.string.discover_read_failed),
    retry = stringResource(Res.string.discover_retry),
    updatedRecently = stringResource(Res.string.discover_updated_recently),
    windowShortHour = stringResource(Res.string.discover_window_short_hour),
    windowShortDay = stringResource(Res.string.discover_window_short_day),
    windowShortWeek = stringResource(Res.string.discover_window_short_week),
    windowShortLatestDay = stringResource(Res.string.discover_window_short_latest_day),
    timeWindow = stringResource(Res.string.discover_time_window),
    language = preferredLanguage(),
    whoMark = stringResource(Res.string.discover_who_mark),
    scaleMark = stringResource(Res.string.discover_scale_mark),
    stepsTitle = stringResource(Res.string.discover_steps_title),
    stepsInfo = InfoText(
        stringResource(Res.string.discover_steps_title),
        listOf(stringResource(Res.string.discover_steps_info1), stringResource(Res.string.discover_scale_info2)),
    ),
    stepsInfoReal = InfoText(
        stringResource(Res.string.discover_steps_title),
        listOf(stringResource(Res.string.discover_steps_info1), stringResource(Res.string.discover_scale_info2_real)),
    ),
    whoCaptionDay = stringResource(Res.string.discover_who_caption_day),
    whoCaptionCompared = stringResource(Res.string.discover_who_caption_compared),
    noHealthScale = stringResource(Res.string.discover_no_health_scale),
    whoInfo = InfoText(
        stringResource(Res.string.discover_who_title),
        listOf(
            stringResource(Res.string.discover_who_info1),
            stringResource(Res.string.discover_who_info2),
            stringResource(Res.string.discover_who_info3),
            stringResource(Res.string.discover_scale_info2),
        ),
    ),
    whoInfoReal = InfoText(
        stringResource(Res.string.discover_who_title),
        listOf(
            stringResource(Res.string.discover_who_info1),
            stringResource(Res.string.discover_who_info2),
            stringResource(Res.string.discover_who_info3),
            stringResource(Res.string.discover_scale_info2_real),
        ),
    ),
    moodInfo = InfoText(
        stringResource(Res.string.discover_mood_info_title),
        listOf(stringResource(Res.string.discover_mood_info1), stringResource(Res.string.discover_mood_info2)),
    ),
    to = stringResource(Res.string.discover_range_to),
    mapLabel = stringResource(Res.string.discover_map_label),
)

/** A title and short paragraphs for an info sheet. */
@Immutable
data class InfoText(val title: String, val body: List<String>)
