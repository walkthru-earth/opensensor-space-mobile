package space.opensensor.devices

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import space.opensensor.data.DeviceMessage
import space.opensensor.data.history.LatestDay
import space.opensensor.data.history.LatestReading
import space.opensensor.data.history.MetricSpec
import space.opensensor.designsystem.AppIcons
import space.opensensor.designsystem.BrandCard
import space.opensensor.designsystem.CardTone
import space.opensensor.designsystem.FitText
import space.opensensor.designsystem.FloatingControl
import space.opensensor.designsystem.InfoButton
import space.opensensor.designsystem.InfoContent
import space.opensensor.designsystem.PeacockExpression
import space.opensensor.designsystem.PeacockIcon
import space.opensensor.designsystem.SignalBars
import space.opensensor.designsystem.StatusDot
import space.opensensor.designsystem.TickingText
import space.opensensor.designsystem.drawnNumbers
import space.opensensor.designsystem.drawnUnit
import space.opensensor.designsystem.hintColor
import space.opensensor.designsystem.listSeparator
import space.opensensor.designsystem.metricLabel
import space.opensensor.designsystem.mono
import space.opensensor.designsystem.moodWord
import space.opensensor.designsystem.nowEpochMillis
import space.opensensor.designsystem.peacockExpressionFor
import space.opensensor.designsystem.preferredLanguage
import space.opensensor.designsystem.rememberNowMillis
import space.opensensor.designsystem.spokenList
import space.opensensor.designsystem.spokenValues
import space.opensensor.designsystem.touchTarget
import space.opensensor.devices.resources.Res
import space.opensensor.devices.resources.card_no_readings
import space.opensensor.devices.resources.card_reconnecting
import space.opensensor.devices.resources.card_reconnecting_sync
import space.opensensor.devices.resources.devices_on_wifi
import space.opensensor.devices.resources.info_wifi_only
import space.opensensor.devices.resources.month_1
import space.opensensor.devices.resources.month_10
import space.opensensor.devices.resources.month_11
import space.opensensor.devices.resources.month_12
import space.opensensor.devices.resources.month_2
import space.opensensor.devices.resources.month_3
import space.opensensor.devices.resources.month_4
import space.opensensor.devices.resources.month_5
import space.opensensor.devices.resources.month_6
import space.opensensor.devices.resources.month_7
import space.opensensor.devices.resources.month_8
import space.opensensor.devices.resources.month_9
import space.opensensor.devices.resources.scan_archive_coverage
import space.opensensor.devices.resources.scan_archive_day
import space.opensensor.devices.resources.scan_archive_day_plain
import space.opensensor.devices.resources.scan_background
import space.opensensor.devices.resources.scan_near_now
import space.opensensor.devices.resources.scan_no_clock
import space.opensensor.devices.resources.scan_seen
import space.opensensor.devices.resources.scan_synced
import space.opensensor.devices.resources.scan_tag_new
import space.opensensor.devices.resources.scan_tag_on_lan
import space.opensensor.devices.resources.scan_tag_on_lan_no_token
import space.opensensor.devices.resources.scan_tag_paired
import space.opensensor.devices.resources.scan_tag_set_up
import space.opensensor.family.air.WhoStep
import space.opensensor.family.air.citesWho
import space.opensensor.family.air.hasMoods
import space.opensensor.family.air.stepOf
import space.opensensor.model.ScaleStep
import space.opensensor.settings.DetailLevel
import space.opensensor.strings.rememberAgoFormatter
import space.opensensor.strings.resolve
import space.opensensor.strings.resources.conn_connecting
import space.opensensor.strings.resources.conn_failed
import space.opensensor.strings.resources.conn_link_lost
import space.opensensor.strings.resources.conn_pairing
import space.opensensor.strings.resources.conn_ready
import space.opensensor.strings.resources.device_unnamed
import space.opensensor.strings.resources.finish_setup
import space.opensensor.strings.resources.scan_files
import space.opensensor.strings.resources.sync_listing
import space.opensensor.strings.resources.sync_running
import space.opensensor.strings.text
import space.opensensor.units.UnitFormatter
import space.opensensor.units.decimal
import space.opensensor.strings.resources.Res as SharedRes

/** What the person calls the sensor with its [own] name small below it, or the own name alone. */
@Composable
private fun SensorNames(nickname: String?, own: String?, style: TextStyle) {
    Column {
        Text(nickname ?: own ?: stringResource(SharedRes.string.device_unnamed), style = style)
        if (nickname != null && own != null && own != nickname) Text(own, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The phase of an open link and, while a sync runs, the file count. */
@Composable
private fun LinkLines(link: ActiveLink) {
    Column {
        PhaseLine(link.phase)
        if (link.listing || link.counting) {
            Text(
                if (link.listing) {
                    stringResource(SharedRes.string.sync_listing)
                } else {
                    pluralStringResource(SharedRes.plurals.sync_running, link.filesTotal, link.filesDone, link.filesTotal)
                },
                style = MaterialTheme.typography.bodySmall,
                // The sync progress line, read out politely as files arrive.
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        } else if (link.background) {
            Text(stringResource(Res.string.scan_background), style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** Where the link of a sensor stands, or that its last one failed, with [failure] when the reason is known. */
@Composable
private fun PhaseLine(phase: LinkPhase, failure: DeviceMessage? = null) {
    val (words, color) = when (phase) {
        LinkPhase.CONNECTING -> SharedRes.string.conn_connecting to MaterialTheme.colorScheme.onSurfaceVariant
        LinkPhase.PAIRING -> SharedRes.string.conn_pairing to MaterialTheme.colorScheme.tertiary
        LinkPhase.CONNECTED -> SharedRes.string.conn_ready to MaterialTheme.colorScheme.primary
        LinkPhase.RECONNECTING -> SharedRes.string.conn_link_lost to MaterialTheme.colorScheme.onSurfaceVariant
        LinkPhase.FAILED -> SharedRes.string.conn_failed to MaterialTheme.colorScheme.error
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        StatusDot(color)
        Text(failure?.text()?.resolve() ?: stringResource(words), style = MaterialTheme.typography.bodyMedium)
    }
}

/**
 * The one card of an own sensor, the same connected or not: its bird, its name, the number of the last 15 minutes this
 * phone has with their age, and how it is ([StatusLine]), which changes in place with its [link]. [onSetup] is the tap on
 * the compact [SetupChip] of a sensor that asks for setup. Detailed adds its signal and the line of its last day.
 */
@Composable
internal fun OwnSensorCard(row: DeviceRow, level: DetailLevel, onClick: () -> Unit, onSetup: () -> Unit = {}, link: ActiveLink? = null) {
    val reading = row.archive?.newest
    val units = LocalArchiveUnits.current
    // Simple leaves out the rows that failed a check, as the map does.
    val line = reading?.let { r -> (if (level.detailed) r.mean else r.passedMean)?.let { cardLine(it, r.metric, units, level.detailed) } }
    // At large text the number goes below the name instead of squeezing it.
    val stacked = LocalDensity.current.fontScale > STACKED_FROM_SCALE
    // Until the archive has answered, the card keeps the room of its number, so it does not grow then.
    val asking = row.archive?.let { it.files > 0 && !it.newestRead } == true
    BrandCard(
        contentPadding = PaddingValues(start = 12.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
        modifier = Modifier.clickable(role = Role.Button, onClick = onClick),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (asking) Spacer(Modifier.size(BirdSize)) else SensorBird(reading, line)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                SensorNames(row.nickname, row.ownName, MaterialTheme.typography.titleMedium)
                if (reading != null) ReadingWord(reading, line)
                if (asking) WordRoom()
                if (stacked && reading != null) NewestNumber(reading, line, Alignment.Start)
                if (stacked && asking) NumberRoom()
                // Nothing to show is said, but not before the archive was asked.
                if (row.known && (row.archive == null || row.archive.files == 0)) {
                    Text(stringResource(Res.string.card_no_readings), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (!stacked && reading != null) {
                Spacer(Modifier.width(12.dp))
                NewestNumber(reading, line, Alignment.End)
            }
            if (!stacked && asking) {
                Spacer(Modifier.width(12.dp))
                NumberRoom()
            }
            // Opens the sensor's page, where Forget lives.
            Icon(AppIcons.ChevronRight, contentDescription = null, tint = knownChevronTint(MaterialTheme.colorScheme))
        }
        Column(Modifier.padding(horizontal = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusLine(row, level, link, Modifier.weight(1f).padding(end = if (level.detailed) 8.dp else 0.dp))
                // The bars keep their room while the sensor is away, or the words beside them would change their size.
                if (level.detailed) SignalBars(row.rssi ?: FAR_DBM, if (row.nearby) Modifier else Modifier.alpha(0f).clearAndSetSemantics {}, showDbm = level.developer)
            }
            if (level.developer) Mono(row.id)
            if (level.developer && row.archive == null) row.thing?.let { Mono(it.take(8)) }
            if (level.detailed || (row.archive?.newestRead == true && reading == null)) ArchiveLine(row.archive, level)
            if (row.needsSetup) SetupChip(stringResource(SharedRes.string.finish_setup), onSetup)
        }
    }
}

/** The side of the bird on a card. */
private val BirdSize = 48.dp

/** From this text size on the number of a card has a line of its own. */
private const val STACKED_FROM_SCALE = 1.3f

/** How old the newest reading may be before the bird sleeps, the age after which the map calls a public number old too. */
internal const val AWAKE_MS = 3 * 60 * 60 * 1000L

/** The bird of a card. It sleeps without a reading and with an old one, and looks puzzled when the checks left no number. */
internal fun cardBird(reading: LatestReading?, line: DayLine?, nowMs: Long): PeacockExpression = when {
    reading == null || nowMs - reading.endEpochS * 1000 > AWAKE_MS -> PeacockExpression.SLEEPING
    line == null -> PeacockExpression.CONFUSED
    line.step != null -> peacockExpressionFor(line.step)
    else -> PeacockExpression.WELCOME
}

/** A leaf that owns the clock, so the card around it does not recompose every second. The words beside it say the same. */
@Composable
private fun SensorBird(reading: LatestReading?, line: DayLine?) = PeacockIcon(cardBird(reading, line, rememberNowMillis()), Modifier.size(BirdSize))

/** True once [reading] is older than [AWAKE_MS]. It flips once at that moment instead of with each tick of the clock. */
@Composable
private fun rememberOld(reading: LatestReading): Boolean {
    val until = reading.endEpochS * 1000 + AWAKE_MS
    val old by produceState(nowEpochMillis() > until, until) {
        value = nowEpochMillis() > until
        while (!value) {
            delay((until - nowEpochMillis() + 1).coerceIn(1, 60_000))
            value = nowEpochMillis() > until
        }
    }
    return old
}

/** The colour of what a card says of the air, quiet once the reading is [old], as it is no longer the air of now. */
@Composable
private fun airInk(old: Boolean): Color = if (old) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface

/** The room of a [ReadingWord] that is not known yet. */
@Composable
private fun WordRoom() = Text(" ", Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.bodyMedium)

/** The room of a [NewestNumber] that is not known yet, as wide as most of them, so the name beside it keeps its lines. */
@Composable
private fun NumberRoom() = Column(Modifier.alpha(0f).clearAndSetSemantics {}, horizontalAlignment = Alignment.End) {
    DrawnNumber("00.0", "µg/m³", MaterialTheme.colorScheme.onSurface)
    Text(rememberAgoFormatter(seconds = false)(59 * 60_000L), style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun DrawnNumber(value: String, unit: String, ink: Color, modifier: Modifier = Modifier) {
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(drawnNumbers(value), Modifier.alignByBaseline(), style = MaterialTheme.typography.headlineSmall, color = ink)
        if (unit.isNotEmpty()) {
            Text(drawnUnit(wholeUnit(unit)), Modifier.alignByBaseline(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The height of one whole line of [style]. A text that shrinks to fit is lower, so what stands in one line is at least this high. */
@Composable
private fun lineHeight(style: TextStyle): Dp {
    val whole = rememberTextMeasurer().measure(stringResource(Res.string.scan_near_now), style, maxLines = 1).size.height
    return with(LocalDensity.current) { whole.toDp() }
}

/** What the number says, the mood or the step of its scale, in one line as [WordRoom] has it, or else what it measures. */
@Composable
private fun ReadingWord(reading: LatestReading, line: DayLine?) {
    val old = rememberOld(reading)
    val judged = line?.step?.let { moodWord(it) } ?: line?.scaleStep?.label?.get(preferredLanguage())
    val style = MaterialTheme.typography.bodyMedium
    Row(Modifier.heightIn(min = lineHeight(style)), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        line?.color?.let { StatusDot(if (old) airInk(old) else it) }
        if (judged != null) FitText(judged, style = style, color = airInk(old), maxLines = 1) else Text(metricLabel(reading.metric), style = style, color = airInk(old))
    }
}

/** The number of the last 15 minutes with its unit, and below it how old it is. Without a number the age stands alone. */
@Composable
private fun NewestNumber(reading: LatestReading, line: DayLine?, side: Alignment.Horizontal) {
    val label = metricLabel(reading.metric)
    Column(horizontalAlignment = side) {
        if (line != null) {
            val spoken = "$label ${spokenValues()(line.value)} ${line.unit}".trimEnd()
            DrawnNumber(line.value, line.unit, airInk(rememberOld(reading)), Modifier.clearAndSetSemantics { contentDescription = spoken })
        }
        val ago = rememberAgoFormatter(seconds = false)
        TickingText({ now -> ago(now - reading.endEpochS * 1000) }, style = MaterialTheme.typography.bodySmall)
    }
}

/**
 * A sensor near that this phone has not added. It says whether it is new or was set up by somebody before, when its
 * advert tells. A tap opens the wizard.
 */
@Composable
internal fun NearbyRow(row: DeviceRow, level: DetailLevel, onClick: () -> Unit, link: ActiveLink? = null) {
    BrandCard(
        tone = CardTone.SOFT,
        contentPadding = PaddingValues(start = 20.dp, end = 8.dp, top = 16.dp, bottom = 16.dp),
        modifier = Modifier.clickable(role = Role.Button, onClick = onClick),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                SensorNames(row.nickname, row.ownName, MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(2.dp))
                // They wrap to a new line at large text instead of squeezing each other.
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                    if (level.developer) Mono(row.id)
                    if (row.bonded) Tag(stringResource(Res.string.scan_tag_paired))
                    row.wifi?.let { Tag(wifiTagText(it, level)) }
                    if (row.needsSetup) Tag(stringResource(Res.string.scan_tag_new))
                    if (row.setUp) Tag(stringResource(Res.string.scan_tag_set_up))
                }
                if (link != null) {
                    LinkLines(link)
                } else if (row.failed) {
                    PhaseLine(LinkPhase.FAILED, row.failure)
                }
            }
            Spacer(Modifier.width(12.dp))
            row.rssi?.let { SignalBars(it, showDbm = level.developer) }
            Spacer(Modifier.width(12.dp))
        }
    }
}

/**
 * How a sensor of this phone is, in one line that is always there, so a row keeps its height while a search hears the
 * sensor or a link opens. The line says the running sync, the link, that the sensor is near or when it was last seen.
 * Only a sentence that asks for something, such as a failure or a code to type, takes the lines it needs.
 */
@Composable
private fun StatusLine(row: DeviceRow, level: DetailLevel, link: ActiveLink?, modifier: Modifier = Modifier) {
    val style = MaterialTheme.typography.bodyMedium
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    val comma = listSeparator()
    val extras = listOfNotNull(
        stringResource(Res.string.scan_tag_paired).takeIf { row.bonded && level.detailed },
        row.wifi?.let { wifiTagText(it, level) },
    )
    val phase = link?.phase ?: LinkPhase.FAILED.takeIf { row.failed }
    Row(modifier.heightIn(min = lineHeight(style)), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        when {
            phase == LinkPhase.PAIRING || phase == LinkPhase.FAILED -> PhaseLine(phase, row.failure.takeIf { link == null })
            link != null -> {
                StatusDot(if (link.phase == LinkPhase.CONNECTED) MaterialTheme.colorScheme.primary else quiet)
                val lost = link.phase == LinkPhase.RECONNECTING
                val sync = when {
                    lost && link.counting -> stringResource(Res.string.card_reconnecting_sync, link.filesDone, link.filesTotal)
                    lost -> stringResource(Res.string.card_reconnecting)
                    link.listing -> stringResource(SharedRes.string.sync_listing)
                    link.counting -> pluralStringResource(SharedRes.plurals.sync_running, link.filesTotal, link.filesDone, link.filesTotal)
                    link.background -> stringResource(Res.string.scan_background)
                    else -> null
                }
                val words = stringResource(if (link.phase == LinkPhase.CONNECTED) SharedRes.string.conn_ready else SharedRes.string.conn_connecting)
                // The sync progress is read out politely as files arrive.
                FitText(
                    sync ?: spokenList(listOf(words) + extras, comma),
                    Modifier.semantics { if (link.listing || link.counting) liveRegion = LiveRegionMode.Polite },
                    style = style,
                    maxLines = 1,
                )
            }
            row.nearby -> FitText(spokenList(listOf(stringResource(Res.string.scan_near_now)) + extras, comma), style = style, color = quiet, maxLines = 1)
            row.lastSeenMs != null -> {
                val seen = stringResource(Res.string.scan_seen)
                val ago = rememberAgoFormatter()
                TickingText({ now -> spokenList(listOf(DeviceText.fill(seen, ago(now - row.lastSeenMs))) + extras, comma) }, style = style, maxLines = 1)
            }
            extras.isNotEmpty() -> FitText(spokenList(extras, comma), style = style, color = quiet, maxLines = 1)
        }
    }
}

/** As wide as any signal a phone hears. */
private const val FAR_DBM = -100

/** The known card surface, the plain [BrandCard] tone. Its chevron is the card's only open cue, so [knownChevronTint] keeps 3.0 contrast on it (#117). */
internal fun knownCardColor(scheme: ColorScheme): Color = scheme.surfaceContainerLow

/** The known card chevron, full strength so it reads as a control rather than a hint. */
internal fun knownChevronTint(scheme: ColorScheme): Color = scheme.onSurfaceVariant

/**
 * A compact neutral control for setup (#272). Finish setup on a known row that asks for it, the
 * resume entry once the wizard opened this session, and the count prompt when several ask.
 */
@Composable
internal fun SetupChip(text: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = FloatingControl.SmallShape,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .padding(top = 8.dp)
            .touchTarget(minWidth = 0.dp)
            .semantics { role = Role.Button },
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(AppIcons.ChevronRight, contentDescription = null)
            FitText(text, style = MaterialTheme.typography.labelLarge)
        }
    }
}

/**
 * A sensor on the Wi-Fi that this phone does not know. It cannot be opened, the token comes over
 * Bluetooth only, so the info icon says to connect it over Bluetooth once.
 */
@Composable
internal fun WifiOnlyRow(sensor: WifiSensor, level: DetailLevel) {
    BrandCard(
        contentPadding = PaddingValues(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
        // Not clickable, so merge it by hand to read as one sensor. The info button stays its own stop.
        modifier = Modifier.semantics(mergeDescendants = true) {},
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(AppIcons.Wifi, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(sensor.name, style = MaterialTheme.typography.titleMedium)
                Tag(wifiTagText(WifiTag.NO_ACCESS, level))
                if (level.developer) sensor.thing?.let { Mono(it.take(8)) }
            }
            if (level.developer) InfoButton(InfoContent(stringResource(Res.string.devices_on_wifi), stringResource(Res.string.info_wifi_only)))
        }
    }
}

/** The Wi-Fi token renews on its own, so only Developer tells a sensor without one apart. */
@Composable
private fun wifiTagText(tag: WifiTag, level: DetailLevel): String =
    stringResource(if (tag == WifiTag.NO_ACCESS && level.developer) Res.string.scan_tag_on_lan_no_token else Res.string.scan_tag_on_lan)

/** The unit system the archive lines show day means in, from [MyDevicesScreen]. */
internal val LocalArchiveUnits = staticCompositionLocalOf { UnitFormatter.Metric }

/**
 * How the archive line shows a day, its mean by the average rule of [UnitFormatter.formatAverage]. The
 * card shows the unit through [wholeUnit]. [step] is the step on a scale with moods and speaks as one.
 * [scaleStep] is the step on any other published scale, with its own name and colour.
 */
internal data class DayLine(val value: String, val unit: String, val step: WhoStep?, val scaleStep: ScaleStep? = null) {
    /** The step's colour, or null for a metric without a scale or a step without a colour hint. */
    val color: Color?
        get() = step?.let { Color(it.color) } ?: hintColor(scaleStep?.colorHint)
}

/**
 * The line of [day], or null when the metric has a scale and its mean has no step, so a banded value
 * never shows unjudged. Simple ([detailed] false) never names WHO, so a scale cited to WHO without moods
 * has no step there, and no colour that would stand alone.
 */
internal fun dayLine(day: LatestDay, units: UnitFormatter, detailed: Boolean = true): DayLine? = cardLine(day.mean, day.metric, units, detailed)

/** [dayLine] of any [average] of a [metric]. */
internal fun cardLine(average: Float, metric: MetricSpec, units: UnitFormatter, detailed: Boolean = true): DayLine? {
    val mean = average.decimal()
    val scale = metric.healthScale
    val index = if (scale != null) scale.stepIndexOf(mean) ?: return null else null
    val who = scale?.takeIf { it.hasMoods }?.stepOf(mean)
    val other = if (who == null && index != null && (detailed || scale?.citesWho != true)) scale?.steps?.getOrNull(index) else null
    return DayLine(units.formatAverage(mean, metric.unit, metric.decimals, scale?.edges.orEmpty()), units.unit(metric.unit), who, other)
}

/**
 * [unit] with a word joiner after each slash, so a wrapping line never breaks "µg/m³" into "µg/" and
 * "m³" (#114). Only for shown text, a screen reader gets the plain unit.
 */
internal fun wholeUnit(unit: String): String = unit.replace("/", "/$WORD_JOINER")

private const val WORD_JOINER = '\u2060'

/** The parts of an archive line that are there, joined with the list [comma] of the language. */
internal fun archiveLine(comma: String, vararg parts: String?): String = spokenList(parts.filterNotNull(), comma)

/**
 * From the archive on this phone, never from a live link. The last UTC day with valid readings,
 * with its mood on a WHO scale, its step name on any other scale and a neutral dot without one, or the file
 * count and the last sync when the platform has no day mean. The "synced N ago" part is a leaf
 * that owns the 1 Hz clock.
 */
@Composable
private fun ArchiveLine(glance: ArchiveGlance?, level: DetailLevel) {
    glance ?: return
    val day = glance.lastDay
    val line = day?.let { dayLine(it, LocalArchiveUnits.current, level.detailed) }
    val files = pluralStringResource(SharedRes.plurals.scan_files, glance.files, glance.files)
    val syncedTemplate = stringResource(Res.string.scan_synced)
    val ago = rememberAgoFormatter()
    val comma = listSeparator()
    if (day != null && line != null) {
        val metric = day.metric
        val language = preferredLanguage()
        val judged = line.step?.let { moodWord(it) } ?: line.scaleStep?.label?.get(language)
        val (dayOfMonth, month) = DeviceText.utcDayMonth(day.startEpochS)
        val label = metricLabel(metric)
        val date = "$dayOfMonth ${stringResource(MONTHS[month - 1])}"
        // The shown line keeps the unit whole on a wrap. A screen reader gets the plain unit
        // and a word for a sign beside a bound.
        val template = stringResource(if (judged != null) Res.string.scan_archive_day else Res.string.scan_archive_day_plain)
        fun sentence(value: String, unit: String) = if (judged != null) {
            DeviceText.fill(template, judged, label, value, unit, date)
        } else {
            DeviceText.fill(template, label, value, unit, date)
        }
        val coverage = day.coverage?.takeIf { level.detailed }
            ?.let { stringResource(Res.string.scan_archive_coverage, "${(it * 100).toInt()} %") }
        val fileCount = files.takeIf { level.detailed }
        val shown = archiveLine(comma, sentence(drawnNumbers(line.value), drawnUnit(wholeUnit(line.unit))), coverage, fileCount)
        val spoken = archiveLine(comma, sentence(spokenValues()(line.value), line.unit), coverage, fileCount)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
            StatusDot(line.color ?: MaterialTheme.colorScheme.onSurfaceVariant)
            val synced = glance.lastSyncedMs
            if (synced != null) {
                TickingText(
                    { now -> archiveLine(comma, shown, DeviceText.fill(syncedTemplate, ago(now - synced))) },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    // The whole line stays readable at large text, it wraps instead of shrinking or cutting.
                    sentence = true,
                    spokenText = { now -> archiveLine(comma, spoken, DeviceText.fill(syncedTemplate, ago(now - synced))) },
                )
            } else {
                Text(shown, style = MaterialTheme.typography.bodySmall, modifier = Modifier.semantics { contentDescription = spoken })
            }
        }
    } else if (glance.lastDataUtcNs == null && glance.files > 0) {
        Text(
            pluralStringResource(Res.plurals.scan_no_clock, glance.files, glance.files),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
    } else if (glance.files > 0) {
        val synced = glance.lastSyncedMs
        if (synced != null) {
            TickingText(
                { now -> archiveLine(comma, files, DeviceText.fill(syncedTemplate, ago(now - synced))) },
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 4.dp),
            )
        } else {
            Text(files, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

private val MONTHS = listOf(
    Res.string.month_1, Res.string.month_2, Res.string.month_3, Res.string.month_4,
    Res.string.month_5, Res.string.month_6, Res.string.month_7, Res.string.month_8,
    Res.string.month_9, Res.string.month_10, Res.string.month_11, Res.string.month_12,
)

@Composable
private fun Mono(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall.mono(), color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** A small tag on a card curve, like the website's `.brand-eyebrow`. */
@Composable
private fun Tag(text: String) {
    Surface(shape = FloatingControl.BadgeShape, color = MaterialTheme.colorScheme.secondaryContainer) {
        Text(
            text,
            Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
        )
    }
}
