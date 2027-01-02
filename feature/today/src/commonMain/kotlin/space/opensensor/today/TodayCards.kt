package space.opensensor.today

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import space.opensensor.data.SyncProgress
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.ble.TransportKind
import space.opensensor.data.history.DeviceCapabilities
import space.opensensor.data.history.Metrics
import space.opensensor.data.history.TodaySoFar
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.DeviceStatus
import space.opensensor.data.protocol.LiveReading
import space.opensensor.designsystem.AppIcons
import space.opensensor.designsystem.BigValue
import space.opensensor.designsystem.BodyText
import space.opensensor.designsystem.BrandCard
import space.opensensor.designsystem.CardHeader
import space.opensensor.designsystem.CardTone
import space.opensensor.designsystem.Eyebrow
import space.opensensor.designsystem.FitText
import space.opensensor.designsystem.InfoButton
import space.opensensor.designsystem.InfoContent
import space.opensensor.designsystem.MonoFamily
import space.opensensor.designsystem.OutlinePillButton
import space.opensensor.designsystem.PeacockExpression
import space.opensensor.designsystem.PeacockPortrait
import space.opensensor.designsystem.PillButton
import space.opensensor.designsystem.QcFlagLine
import space.opensensor.designsystem.StatLine
import space.opensensor.designsystem.StatusDot
import space.opensensor.designsystem.TickingText
import space.opensensor.designsystem.WarningNote
import space.opensensor.designsystem.describe
import space.opensensor.designsystem.drawnNumbers
import space.opensensor.designsystem.drawnShortCode
import space.opensensor.designsystem.drawnUnit
import space.opensensor.designsystem.drawnValue
import space.opensensor.designsystem.labelText
import space.opensensor.designsystem.listSeparator
import space.opensensor.designsystem.metricLabel
import space.opensensor.designsystem.notAvailableText
import space.opensensor.designsystem.nowEpochMillis
import space.opensensor.designsystem.peacockExpressionFor
import space.opensensor.designsystem.pm25CorrectionInfo
import space.opensensor.designsystem.pm25Label
import space.opensensor.designsystem.preferredLanguage
import space.opensensor.designsystem.readsPlain
import space.opensensor.designsystem.rememberNowMillis
import space.opensensor.designsystem.spokenList
import space.opensensor.family.air.AirProperty
import space.opensensor.family.air.Averaging
import space.opensensor.family.air.NowReading
import space.opensensor.family.air.Pm25Basis
import space.opensensor.family.air.QcFlags
import space.opensensor.family.air.airNow
import space.opensensor.family.air.pmGated
import space.opensensor.family.air.pmState
import space.opensensor.family.air.pmValid
import space.opensensor.model.Datastream
import space.opensensor.model.SensorNames
import space.opensensor.model.ThingDatastream
import space.opensensor.settings.DetailLevel
import space.opensensor.strings.bytesText
import space.opensensor.strings.rememberAgoFormatter
import space.opensensor.strings.resolve
import space.opensensor.strings.resources.device_unnamed
import space.opensensor.strings.resources.now_waiting
import space.opensensor.strings.resources.row_groups
import space.opensensor.strings.resources.sync_action
import space.opensensor.strings.resources.sync_all_here
import space.opensensor.strings.resources.sync_listing
import space.opensensor.strings.resources.sync_running
import space.opensensor.strings.resources.sync_some_failed
import space.opensensor.strings.resources.unit_bytes
import space.opensensor.strings.uptimeText
import space.opensensor.today.resources.Res
import space.opensensor.today.resources.board_ambient_note
import space.opensensor.today.resources.board_battery_critical
import space.opensensor.today.resources.board_battery_low
import space.opensensor.today.resources.board_battery_ok
import space.opensensor.today.resources.board_battery_settling
import space.opensensor.today.resources.board_charging
import space.opensensor.today.resources.board_discharging
import space.opensensor.today.resources.board_external_power
import space.opensensor.today.resources.board_millivolts
import space.opensensor.today.resources.board_temp
import space.opensensor.today.resources.board_temp_label
import space.opensensor.today.resources.board_temp_unsupported
import space.opensensor.today.resources.board_title
import space.opensensor.today.resources.board_usb_millivolts
import space.opensensor.today.resources.clock_actions_explain
import space.opensensor.today.resources.clock_generation
import space.opensensor.today.resources.clock_host
import space.opensensor.today.resources.clock_last_sample
import space.opensensor.today.resources.clock_network
import space.opensensor.today.resources.clock_none
import space.opensensor.today.resources.clock_none_explain
import space.opensensor.today.resources.clock_rtc
import space.opensensor.today.resources.clock_set
import space.opensensor.today.resources.clock_title
import space.opensensor.today.resources.clock_unknown
import space.opensensor.today.resources.device_boot
import space.opensensor.today.resources.device_checks_not_run
import space.opensensor.today.resources.device_config_read
import space.opensensor.today.resources.device_connected_over
import space.opensensor.today.resources.device_default
import space.opensensor.today.resources.device_dictionary
import space.opensensor.today.resources.device_firmware
import space.opensensor.today.resources.device_id
import space.opensensor.today.resources.device_link
import space.opensensor.today.resources.device_max_read
import space.opensensor.today.resources.device_metrics_left_out
import space.opensensor.today.resources.device_payload
import space.opensensor.today.resources.device_protocol
import space.opensensor.today.resources.device_schema
import space.opensensor.today.resources.device_schema_cols
import space.opensensor.today.resources.device_thing
import space.opensensor.today.resources.device_title
import space.opensensor.today.resources.env_title
import space.opensensor.today.resources.env_unsupported
import space.opensensor.today.resources.flush
import space.opensensor.today.resources.fresh_none
import space.opensensor.today.resources.fresh_stale
import space.opensensor.today.resources.fresh_updated
import space.opensensor.today.resources.now_last_reading
import space.opensensor.today.resources.now_live_value
import space.opensensor.today.resources.now_right_now
import space.opensensor.today.resources.now_sample_number
import space.opensensor.today.resources.now_sensor_name
import space.opensensor.today.resources.now_unrated_simple
import space.opensensor.today.resources.particles_title
import space.opensensor.today.resources.readings_absent
import space.opensensor.today.resources.readings_cf1
import space.opensensor.today.resources.readings_title
import space.opensensor.today.resources.storage_buffered
import space.opensensor.today.resources.storage_codec
import space.opensensor.today.resources.storage_degraded
import space.opensensor.today.resources.storage_dropped
import space.opensensor.today.resources.storage_errors
import space.opensensor.today.resources.storage_failed
import space.opensensor.today.resources.storage_files_this_boot
import space.opensensor.today.resources.storage_full
import space.opensensor.today.resources.storage_heap
import space.opensensor.today.resources.storage_microsd
import space.opensensor.today.resources.storage_missed
import space.opensensor.today.resources.storage_none
import space.opensensor.today.resources.storage_not_mounted
import space.opensensor.today.resources.storage_open
import space.opensensor.today.resources.storage_open_row_groups
import space.opensensor.today.resources.storage_partial
import space.opensensor.today.resources.storage_problem
import space.opensensor.today.resources.storage_status_age
import space.opensensor.today.resources.storage_title
import space.opensensor.today.resources.storage_uptime
import space.opensensor.today.resources.storage_used_of
import space.opensensor.today.resources.sync_away
import space.opensensor.today.resources.sync_empty
import space.opensensor.today.resources.sync_estimated_detail
import space.opensensor.today.resources.sync_explain
import space.opensensor.today.resources.sync_last
import space.opensensor.today.resources.sync_new
import space.opensensor.today.resources.sync_stop
import space.opensensor.today.resources.sync_unplaced_detail
import space.opensensor.today.resources.sync_unplaced_simple
import space.opensensor.today.resources.today_average
import space.opensensor.today.resources.today_none
import space.opensensor.today.resources.today_none_clock
import space.opensensor.today.resources.today_of_the_day
import space.opensensor.today.resources.today_readings_since_midnight
import space.opensensor.today.resources.today_so_far
import space.opensensor.units.UnitFormatter
import space.opensensor.strings.resources.Res as SharedRes

/** The display units for Today's readings, provided by [TodayScreen] from its `units` parameter. */
internal val LocalTodayUnits = staticCompositionLocalOf { UnitFormatter.Metric }

/** The size bins (label, column) LIVE shows for [reading]'s thing, found by property. None without a thing. */
internal fun particleBins(reading: LiveReading?): List<Pair<String, String>> =
    reading?.airNow?.bins.orEmpty()
        .filter { reading?.declares(it.name) == true }
        .map { AirProperty.binLabel(it.property?.id.orEmpty()) to it.name }

/** The PM10 and PM1 columns LIVE shows for the sensor [reading] is read by, in that order. */
internal fun particleSizes(reading: LiveReading?): List<ThingDatastream> =
    reading?.airNow?.let { listOfNotNull(reading.column(it.pm10), reading.column(it.pm1)) }.orEmpty().filter { reading?.declares(it.name) == true }

/** The column of [ds] on [live]'s thing, with its labels and display unit. */
private fun LiveReading?.column(ds: Datastream?): ThingDatastream? = ds?.let { this?.thing?.datastream(it.name) }

/** The column's label from the app profile in the app's language. */
@Composable
internal fun ThingDatastream.localLabel(): String = label(preferredLanguage())

/** A temperature in the reader's units, the unit from the column. */
@Composable
private fun TemperatureValue(datastream: ThingDatastream, reading: LiveReading?, modifier: Modifier = Modifier) {
    val units = LocalTodayUnits.current
    val unit = datastream.displayUnit.orEmpty()
    BigValue(datastream.localLabel(), valueText(units.value(reading?.value(datastream.name), unit)), units.unit(unit), modifier)
}

/**
 * True while a reading received at [receivedAtEpochMs] is younger than [STALE_AFTER_MS]. Flips once
 * at the moment it goes stale instead of ticking every second.
 */
@Composable
internal fun rememberIsFresh(receivedAtEpochMs: Long?): Boolean {
    val fresh by produceState(
        initialValue = receivedAtEpochMs != null && nowEpochMillis() - receivedAtEpochMs <= STALE_AFTER_MS,
        receivedAtEpochMs,
    ) {
        if (receivedAtEpochMs == null) {
            value = false
            return@produceState
        }
        val remaining = receivedAtEpochMs + STALE_AFTER_MS - nowEpochMillis()
        value = remaining >= 0
        if (remaining >= 0) {
            delay(remaining + 1)
            value = false
        }
    }
    return fresh
}

/**
 * "Updated 5 s ago" with a dot that greys out when the reading is stale. A leaf, it owns the 1 Hz
 * clock so the card around it does not recompose every second.
 */
@Composable
internal fun FreshnessLabel(receivedAtEpochMs: Long?, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    val now = rememberNowMillis()
    val ageMs = receivedAtEpochMs?.let { now - it }
    val stale = ageMs == null || ageMs > STALE_AFTER_MS
    val ago = rememberAgoFormatter()
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        StatusDot(if (stale) color.copy(alpha = 0.4f) else color, size = 8)
        Text(
            when {
                ageMs == null -> stringResource(Res.string.fresh_none)
                stale -> stringResource(Res.string.fresh_stale, ago(ageMs))
                else -> stringResource(Res.string.fresh_updated, ago(ageMs))
            },
            style = MaterialTheme.typography.labelSmall,
            color = color,
        )
    }
}

/** The title of a card and the age of its reading, which moves below the title when one line has no room for both. */
@Composable
internal fun CardHeaderWithAge(title: String, receivedAtEpochMs: Long?, color: Color = MaterialTheme.colorScheme.onSurfaceVariant, info: InfoContent? = null) {
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Eyebrow(title, color = color, heading = true, modifier = Modifier.weight(1f, fill = false))
            if (info != null) InfoButton(info, tint = color)
        }
        FreshnessLabel(receivedAtEpochMs, color = color)
    }
}

/**
 * The hero of Today, PM2.5 now as a peacock, a big number, the mood in words and one line of
 * advice. The number is the NowCast of the last 12 hours when the phone archive has them, else the
 * live sample, corrected when its RH is valid and raw otherwise, and one short line says which
 * (#93). The sensor's own state comes before any number. A live sample a quality check flagged
 * (#91) keeps its number, Detailed says why it is suspect and Simple leaves its mood out. Colour is
 * never the only carrier, the mood is also a word and a character expression.
 */
@Composable
internal fun MetricHeroCard(
    reading: NowReading,
    live: LiveReading?,
    receivedAtEpochMs: Long?,
    level: DetailLevel,
    modifier: Modifier = Modifier,
) {
    val fresh = rememberIsFresh(receivedAtEpochMs)
    val mood = (reading as? NowReading.Reading)?.takeIf { showsMood(it, level) }?.mood
    val averaging = (reading as? NowReading.Reading)?.averaging ?: Averaging.LIVE
    val onCard = MaterialTheme.colorScheme.onPrimaryContainer
    val quiet = heroQuiet(onCard, MaterialTheme.colorScheme.primaryContainer)
    val fontScale = LocalDensity.current.fontScale

    BoxWithConstraints(modifier.fillMaxWidth()) {
        val portraitSize = if (maxWidth < 340.dp) 136.dp else 176.dp
        // Large text or a narrow card puts the peacock above the number, so the value keeps the width.
        val stacked = heroStacked(maxWidth, fontScale)
        BrandCard(tone = CardTone.HERO) {
            val title = stringResource(if (fresh) Res.string.now_right_now else Res.string.now_last_reading)
            CardHeaderWithAge(
                title,
                receivedAtEpochMs,
                color = quiet,
                info = InfoContent(title, stringResource(averagingNoteRes(averaging, level)), stringResource(nowInfoBodyRes(level)), pm25CorrectionInfo()),
            )
            Spacer(Modifier.height(4.dp))
            val portrait: @Composable () -> Unit = {
                PeacockPortrait(
                    expression = when (reading) {
                        is NowReading.Reading -> if (!fresh) {
                            PeacockExpression.SLEEPING
                        } else if (mood == null) {
                            PeacockExpression.CONFUSED
                        } else {
                            peacockExpressionFor(mood)
                        }
                        NowReading.Waiting -> PeacockExpression.CONFUSED
                        is NowReading.SensorNotReady -> when (reading.state.cls?.name.takeUnless { reading.state.absent }) {
                            "warming" -> PeacockExpression.WORKING
                            "stale", "sleeping" -> PeacockExpression.SLEEPING
                            else -> PeacockExpression.CONCERNED
                        }
                    },
                    size = portraitSize,
                )
            }
            val body: @Composable (Modifier) -> Unit = { bodyModifier ->
                when (reading) {
                    // Value, unit and metric name read as one element ("12, µg/m³, PM2.5").
                    is NowReading.Reading -> Column(bodyModifier.semantics(mergeDescendants = true) {}) {
                        val value = fmtPm(reading.primary)
                        val pm25 = live.column(live?.airNow?.pm25)
                        FitText(
                            value,
                            style = if (value.length > 2 || portraitSize < 176.dp) MaterialTheme.typography.displayMedium else MaterialTheme.typography.displayLarge,
                            color = if (fresh) onCard else quiet,
                            maxLines = 1,
                        )
                        FitText("${pm25Label(reading.basis, pm25?.sensorName)}  ${pm25?.displayUnit.orEmpty()}", style = MaterialTheme.typography.titleMedium, color = quiet)
                        // Every level says what the number averages, in one short line.
                        FitText(stringResource(averagingLineRes(reading.averaging, level)), style = MaterialTheme.typography.bodyMedium, color = quiet)
                        if (level.detailed && reading.averaging == Averaging.NOWCAST) {
                            FitText(stringResource(Res.string.now_live_value, fmtPm(reading.live)), style = MaterialTheme.typography.bodyMedium, color = quiet)
                        }
                        // Detailed shows the sensor's own value second, under the corrected live one.
                        val raw = reading.raw
                        if (level.detailed && reading.liveBasis == Pm25Basis.CORRECTED && raw != null) {
                            FitText("${pm25Label(Pm25Basis.RAW, pm25?.sensorName)}  ${fmtPm(raw)}", style = MaterialTheme.typography.bodyMedium, color = quiet)
                        }
                    }
                    NowReading.Waiting -> BodyText(
                        stringResource(SharedRes.string.now_waiting),
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = bodyModifier,
                        heading = true,
                    )
                    is NowReading.SensorNotReady -> Column(bodyModifier) {
                        // On a board with several particle sensors, the one this state is of.
                        live.column(live?.airNow?.pm25)?.sensorName?.takeUnless { reading.state.absent }?.let {
                            FitText(stringResource(Res.string.now_sensor_name, it), style = MaterialTheme.typography.titleMedium, color = quiet)
                        }
                        BodyText(reading.state.titleText(), style = MaterialTheme.typography.headlineSmall, heading = true)
                        BodyText(reading.state.hintText(), style = MaterialTheme.typography.bodyMedium, color = quiet)
                    }
                }
            }
            if (stacked) {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    portrait()
                    Spacer(Modifier.height(8.dp))
                    body(Modifier.fillMaxWidth())
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    portrait()
                    Spacer(Modifier.width(14.dp))
                    body(Modifier.weight(1f))
                }
            }
            if (reading is NowReading.Reading && level.detailed && reading.flags != QcFlags.NONE) {
                Spacer(Modifier.height(8.dp))
                QcFlagLine(reading.flags, color = quiet)
            }
            if (reading is NowReading.Reading && mood != null) {
                Spacer(Modifier.height(16.dp))
                // The mood and its comparison read as one element, under each other where there is no room beside the mood.
                val one = Modifier.semantics(mergeDescendants = true) {}
                if (stacked) {
                    Column(one, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        MoodPill(mood)
                        BodyText(mood.comparisonText(), style = MaterialTheme.typography.bodySmall, color = quiet)
                    }
                } else {
                    Row(one, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        MoodPill(mood)
                        BodyText(mood.comparisonText(), style = MaterialTheme.typography.bodySmall, color = quiet, modifier = Modifier.weight(1f))
                    }
                }
                // What to do is for the air now, so an old reading says none of it.
                if (fresh) {
                    Spacer(Modifier.height(12.dp))
                    BodyText(stringResource(heroLineRes(mood, level)), style = MaterialTheme.typography.bodyLarge)
                }
            } else if (reading is NowReading.Reading) {
                // Simple leaves the step of a flagged live value out, the number still shows as measured.
                Spacer(Modifier.height(16.dp))
                BodyText(stringResource(Res.string.now_unrated_simple), style = MaterialTheme.typography.bodyLarge)
            }
            if (level.developer) {
                live?.sample?.seq?.let {
                    Text(stringResource(Res.string.now_sample_number, it), style = MaterialTheme.typography.labelSmall, color = quiet, modifier = Modifier.padding(top = 6.dp))
                }
            }
        }
    }
}

/**
 * Temperature (and humidity where the profile shows it). The hero on a device without a particle
 * sensor, and a second card under the air on an ambient-sensing board. While `INFO` is pending it
 * waits quietly. Only a dictionary the app does not bundle says that live values are not supported,
 * never a missing or null value.
 */
@Composable
internal fun EnvironmentCard(
    support: LiveSupport,
    capabilities: DeviceCapabilities,
    live: LiveReading?,
    receivedAtEpochMs: Long?,
    hero: Boolean,
    modifier: Modifier = Modifier,
) {
    BrandCard(modifier = modifier, tone = if (hero) CardTone.SOFT else CardTone.PLAIN) {
        CardHeaderWithAge(stringResource(Res.string.env_title), receivedAtEpochMs)
        Spacer(Modifier.height(12.dp))
        when (support) {
            LiveSupport.PENDING -> {
                Text(stringResource(SharedRes.string.now_waiting), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                return@BrandCard
            }
            LiveSupport.UNSUPPORTED -> {
                Text(stringResource(Res.string.env_unsupported), style = MaterialTheme.typography.bodyMedium)
                return@BrandCard
            }
            LiveSupport.READY -> Unit
        }
        val temperature = capabilities.temperature
        val humidity = capabilities.humidity
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            temperature?.let { TemperatureValue(it, live, Modifier.weight(1f)) }
            humidity?.let { BigValue(it.localLabel(), valueText(live?.value(it.name)), it.displayUnit.orEmpty(), Modifier.weight(1f)) }
        }
        if (live == null) {
            Spacer(Modifier.height(8.dp))
            Text(stringResource(SharedRes.string.now_waiting), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * Today so far: the local day's real average from the phone archive, with how much of the day it
 * covers. Without timed readings it says what to do next instead of showing a number.
 */
@Composable
internal fun TodaySoFarCard(today: TodaySoFar?, clockMissing: Boolean, level: DetailLevel, modifier: Modifier = Modifier, onHistory: (() -> Unit)? = null) {
    BrandCard(modifier = modifier, tone = CardTone.SOFT) {
        Eyebrow(stringResource(Res.string.today_so_far), heading = true)
        today?.let { FitText(metricLabel(it.metric), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Spacer(Modifier.height(8.dp))
        if (today == null) {
            // The Clock card is Developer only, so every level reads here why no timed readings show yet.
            Text(
                stringResource(if (clockMissing) Res.string.today_none_clock else Res.string.today_none),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            TodaySoFarNumbers(today, level)
        }
        if (onHistory != null) {
            Spacer(Modifier.height(6.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            StationLinkRow(StationLink.HISTORY, onHistory)
        }
    }
}

@Composable
private fun TodaySoFarNumbers(today: TodaySoFar, level: DetailLevel) {
    // The average is what the card is for. How much of the day it stands on is small below it.
    Column(Modifier.semantics(mergeDescendants = true) {}) {
        val average = stringResource(Res.string.today_average, drawnNumbers(todayMean(today)), drawnUnit(LocalTodayUnits.current.unit(today.metric.unit)))
        FitText(average, Modifier.readsPlain(average), style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(2.dp))
        BodyText(
            stringResource(Res.string.today_of_the_day, (today.coverage * 100).toInt()),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (level.detailed) {
        Spacer(Modifier.height(6.dp))
        Text(
            pluralStringResource(Res.plurals.today_readings_since_midnight, today.validRows, today.validRows),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Smart Sync: the sync state in words and the one primary action of Today. The hero owns the page's
 * character, so this card adds no repeated portrait. Detailed adds how earlier readings were placed.
 */
@Composable
internal fun SmartSyncCard(
    sync: SyncProgress,
    archive: TodayArchive,
    enabled: Boolean,
    level: DetailLevel,
    onSync: () -> Unit,
    modifier: Modifier = Modifier,
    onStop: (() -> Unit)? = null,
    listing: Boolean = false,
    newFiles: Int? = null,
    away: Boolean = false,
    listedAtMs: Long? = null,
) {
    val mood = syncMood(sync, archive, listing, newFiles, away, rememberAllFilesHere(sync, newFiles, listedAtMs))
    val lastSynced = listOfNotNull(sync.finishedAtEpochMs, archive.lastSyncedMs).maxOrNull()
    BrandCard(modifier = modifier, tone = CardTone.SOFT) {
        val title = stringResource(SharedRes.string.sync_action)
        CardHeader(title, info = InfoContent(title, stringResource(Res.string.sync_explain)))
        val line = when (mood) {
            SyncMood.RUNNING -> pluralStringResource(SharedRes.plurals.sync_running, sync.filesTotal, sync.filesDone, sync.filesTotal)
            SyncMood.LISTING -> stringResource(SharedRes.string.sync_listing)
            SyncMood.NEW -> pluralStringResource(Res.plurals.sync_new, newFiles ?: 0, newFiles ?: 0)
            SyncMood.CAUGHT_UP -> stringResource(SharedRes.string.sync_all_here)
            SyncMood.SOME_FAILED -> pluralStringResource(SharedRes.plurals.sync_some_failed, sync.failures.size, sync.failures.size)
            SyncMood.STOPPED, SyncMood.FAILED -> syncEndLine(sync, level).resolve()
            SyncMood.AWAY -> stringResource(Res.string.sync_away)
            SyncMood.EMPTY -> stringResource(Res.string.sync_empty)
            SyncMood.READY -> null
        }
        // The sync state in words changes while the user waits, so screen readers hear it.
        if (line != null) BodyText(line, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleLarge)
        if (lastSynced != null && mood in SAYS_LAST_SYNC) LastSynced(lastSynced, alone = line == null)
        if (mood == SyncMood.RUNNING || mood == SyncMood.LISTING) {
            Spacer(Modifier.height(10.dp))
            // Without a byte total yet (the file list or the plan is still being read, or the platform counts files only) the bar runs.
            if (mood == SyncMood.RUNNING && sync.bytesTotal > 0) {
                LinearProgressIndicator(progress = { sync.fraction }, modifier = Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
        if (archive.unplacedRows > 0) {
            Text(
                if (level.detailed) {
                    pluralStringResource(Res.plurals.sync_unplaced_detail, archive.unplacedRows.toPluralCount(), archive.unplacedRows)
                } else {
                    stringResource(Res.string.sync_unplaced_simple)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp),
            )
        } else if (level.detailed && archive.estimatedRows > 0) {
            Text(
                pluralStringResource(Res.plurals.sync_estimated_detail, archive.estimatedRows.toPluralCount(), archive.estimatedRows),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        // The one Sync of this thing. Stop stands in its place while this phone's own run is going.
        when {
            onStop != null -> {
                Spacer(Modifier.height(14.dp))
                OutlinePillButton(stringResource(Res.string.sync_stop), onClick = onStop)
            }
            !enabled -> Unit
            // Nothing is known to be missing, so it only asks the sensor again.
            mood == SyncMood.CAUGHT_UP -> {
                Spacer(Modifier.height(14.dp))
                OutlinePillButton(stringResource(SharedRes.string.sync_action), onClick = onSync)
            }
            else -> {
                Spacer(Modifier.height(14.dp))
                PillButton(stringResource(SharedRes.string.sync_action), onClick = onSync)
            }
        }
    }
}

private val SAYS_LAST_SYNC = setOf(SyncMood.NEW, SyncMood.CAUGHT_UP, SyncMood.AWAY, SyncMood.READY)

/** [allFilesHere] as time goes on. It looks at the clock each second and redraws the card only when the answer turns. */
@Composable
private fun rememberAllFilesHere(sync: SyncProgress, newFiles: Int?, listedAtMs: Long?): Boolean {
    fun now() = allFilesHere(sync, newFiles, listedAtMs, nowEpochMillis())
    var here by remember(sync, newFiles, listedAtMs) { mutableStateOf(now()) }
    LaunchedEffect(sync, newFiles, listedAtMs) {
        while (here) {
            delay(1000)
            here = now()
        }
    }
    return here
}

/** A leaf that owns the clock. It stands [alone] when nothing else is known about the files of the sensor. */
@Composable
private fun LastSynced(epochMs: Long, alone: Boolean) {
    val age = rememberAgoFormatter(seconds = false)(rememberNowMillis() - epochMs)
    BodyText(
        stringResource(Res.string.sync_last, age),
        style = if (alone) MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyMedium,
        color = if (alone) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private fun Long.toPluralCount(): Int = coerceIn(0, Int.MAX_VALUE.toLong()).toInt()

/**
 * Developer level: the logger's automatically synchronized clock in words, with the anchor
 * generation and the last sample's UTC instant. The phone sets the clock on its own.
 */
@Composable
internal fun ClockCard(status: DeviceStatus?, live: LiveReading?, modifier: Modifier = Modifier) {
    val synced = status?.utcSynced
    val label = when (status?.clockSource) {
        1 -> stringResource(Res.string.clock_host)
        2 -> stringResource(Res.string.clock_rtc)
        3 -> stringResource(Res.string.clock_network)
        0 -> stringResource(Res.string.clock_none)
        else -> when (synced) {
            true -> stringResource(Res.string.clock_set)
            false -> stringResource(Res.string.clock_none)
            null -> stringResource(Res.string.clock_unknown)
        }
    }
    BrandCard(modifier = modifier) {
        CardHeader(stringResource(Res.string.clock_title), info = InfoContent(stringResource(Res.string.clock_title), stringResource(Res.string.clock_actions_explain)))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusDot(
                when (synced) {
                    true -> MaterialTheme.colorScheme.secondary
                    false -> MaterialTheme.colorScheme.error
                    null -> MaterialTheme.colorScheme.outline
                },
            )
            Text(label, style = MaterialTheme.typography.bodyLarge)
        }
        if (synced == false) {
            Text(
                stringResource(Res.string.clock_none_explain),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        status?.gen?.let {
            Text(stringResource(Res.string.clock_generation, it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        live?.utc?.let { instant ->
            val shown = stringResource(Res.string.clock_last_sample, drawnValue(instant.toString()))
            Text(
                shown,
                Modifier.readsPlain(shown),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontFamily = MonoFamily,
            )
        }
    }
}

/**
 * Detailed level: the other particle sizes beside the hero's PM2.5. Developer adds the CF=1 raw
 * values, which are a sensor-internal correction and easy to misread. A status that is not valid hides
 * them all. Without a status gate ([pmGated]) each value stands on its own.
 */
@Composable
internal fun ReadingsCard(live: LiveReading?, receivedAtEpochMs: Long?, level: DetailLevel, modifier: Modifier = Modifier) {
    val showPm = live != null && (!live.pmGated || live.pmValid)
    val sizes = particleSizes(live).map { it to if (showPm) live?.value(it.name) else null }
    BrandCard(modifier = modifier) {
        CardHeaderWithAge(stringResource(Res.string.readings_title), receivedAtEpochMs)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            for ((pm, value) in sizes) {
                BigValue(pm.localLabel(), valueText(value), pm.displayUnit.orEmpty(), Modifier.weight(1f))
            }
        }
        if (live?.pmValid != true && sizes.all { (_, value) -> value == null }) {
            val state = live?.pmState
            Text(
                when {
                    live == null -> stringResource(SharedRes.string.now_waiting)
                    state == null || state.valid -> stringResource(Res.string.readings_absent)
                    else -> state.titleText()
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val cf1 = live?.airNow?.cf1.orEmpty().map { ds -> ds?.let { live?.value(it.name) } }
        if (level.developer && showPm && cf1.any { it != null }) {
            Spacer(Modifier.height(10.dp))
            Text(
                stringResource(Res.string.readings_cf1, valueText(cf1[0]), valueText(cf1[1]), valueText(cf1[2])),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Detailed level: particle counts per 0.1 L by size bin, only the bins the board's field table has. */
@Composable
internal fun ParticlesCard(live: LiveReading?, modifier: Modifier = Modifier) {
    val counts = particleBins(live).map { (label, column) -> label to live?.value(column)?.toLong() }
    BrandCard(modifier = modifier) {
        // Not uppercased. "µ".uppercase() is the Greek capital mu, which once rendered as "(MM)".
        val sensor = live.column(live?.airNow?.gt03)?.sensorName
        Eyebrow(SensorNames.label(stringResource(Res.string.particles_title), sensor), uppercase = false, heading = true)
        Spacer(Modifier.height(8.dp))
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            counts.forEach { (label, n) ->
                // The count and its size bin read as one element. The padding keeps full rows of four digits apart.
                Column(Modifier.semantics(mergeDescendants = true) {}.padding(horizontal = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(n?.toString() ?: notAvailableText(), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                    FitText(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
            }
        }
    }
}

/**
 * Detailed level: the board's own temperature and the battery, both only when the thing has them.
 * The battery columns come from [BoardPower] by observed property. The battery state (CoreS3
 * `charging_status`, Waveshare `bstate`) is a word beside the icon, never colour alone. Millivolts
 * and USB voltage are Developer facts. Before `INFO` ([LiveSupport.PENDING]) the note waits quietly
 * and never says unsupported (#152).
 */
@Composable
internal fun BoardCard(
    support: LiveSupport,
    live: LiveReading?,
    capabilities: DeviceCapabilities,
    power: BoardPower,
    showTemperature: Boolean,
    level: DetailLevel,
    modifier: Modifier = Modifier,
) {
    val temperature = capabilities.temperature
    BrandCard(modifier = modifier) {
        Eyebrow(stringResource(Res.string.board_title), heading = true)
        Spacer(Modifier.height(8.dp))
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (showTemperature) {
                Column(Modifier.weight(1f)) {
                    if (temperature != null) {
                        TemperatureValue(temperature, live)
                    } else {
                        BigValue(stringResource(Res.string.board_temp_label), notAvailableText(), LocalTodayUnits.current.unit("°C"))
                    }
                    BodyText(
                        stringResource(
                            when {
                                support == LiveSupport.PENDING -> SharedRes.string.now_waiting
                                temperature == null -> Res.string.board_temp_unsupported
                                capabilities.ambientTemperature -> Res.string.board_ambient_note
                                else -> Res.string.board_temp
                            },
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            power.battery?.let { battery -> BatteryValue(battery, power, live, level, Modifier.weight(1f)) }
        }
    }
}

/** Battery label, percent and state, read as one element. */
@Composable
private fun BatteryValue(battery: ThingDatastream, power: BoardPower, live: LiveReading?, level: DetailLevel, modifier: Modifier = Modifier) {
    val state = power.stateOf(live)
    Column(modifier.semantics(mergeDescendants = true) {}) {
        Eyebrow(battery.localLabel(), uppercase = false)
        Row(verticalAlignment = Alignment.Bottom) {
            Icon(
                if (state?.charging == true) AppIcons.BatteryChargingFull else AppIcons.BatteryStd,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 8.dp),
            )
            Text(live?.value(battery.name)?.let(::batteryPercentText) ?: notAvailableText(), style = MaterialTheme.typography.displaySmall)
            Spacer(Modifier.width(4.dp))
            FitText(
                battery.displayUnit.orEmpty(),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 7.dp),
                maxLines = 1,
            )
        }
        val stateText = state?.let { batteryStateText(it) }
        val millivolts = power.millivolts?.let { live?.value(it.name) }?.toInt()?.let { stringResource(Res.string.board_millivolts, it) }
        val usb = power.usbMillivolts?.let { live?.value(it.name) }?.toInt()?.takeIf { it > 0 }?.let { stringResource(Res.string.board_usb_millivolts, it) }
        val detail = buildList {
            stateText?.let(::add)
            if (level.developer) {
                millivolts?.let(::add)
                usb?.let(::add)
            }
        }
        if (detail.isNotEmpty()) {
            BodyText(spokenList(detail, listSeparator()), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The battery state in words. A class the app does not know shows the template's own name. */
@Composable
private fun batteryStateText(state: BatteryState): String = when (state.kind) {
    BatteryState.Kind.CHARGING -> stringResource(Res.string.board_charging)
    BatteryState.Kind.DISCHARGING -> stringResource(Res.string.board_discharging)
    BatteryState.Kind.EXTERNAL_POWER -> stringResource(Res.string.board_external_power)
    BatteryState.Kind.OK -> stringResource(Res.string.board_battery_ok)
    BatteryState.Kind.LOW -> stringResource(Res.string.board_battery_low)
    BatteryState.Kind.CRITICAL -> stringResource(Res.string.board_battery_critical)
    BatteryState.Kind.SETTLING -> stringResource(Res.string.board_battery_settling)
    BatteryState.Kind.OTHER -> state.name
}

/**
 * Detailed level: the logger's storage counters and microSD use. Problem counters appear in Detailed
 * only when they are not zero. Developer adds codec, retained partial files, uptime and free heap.
 * **Finalize buffered rows** sits here, beside the buffered count it empties.
 */
@Composable
internal fun StorageCard(
    status: DeviceStatus?,
    receivedAtEpochMs: Long?,
    level: DetailLevel,
    enabled: Boolean,
    onFlush: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BrandCard(modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Eyebrow(stringResource(Res.string.storage_title), modifier = Modifier.weight(1f), heading = true)
            if (receivedAtEpochMs != null) {
                val template = stringResource(Res.string.storage_status_age)
                val ago = rememberAgoFormatter()
                TickingText({ now -> fill(template, ago(now - receivedAtEpochMs)) })
            }
        }
        Spacer(Modifier.height(8.dp))
        if (status == null) {
            Text(stringResource(Res.string.storage_none), color = MaterialTheme.colorScheme.onSurfaceVariant)
            // Finalize needs no status, so it stays reachable before the first STATUS arrives.
            Spacer(Modifier.height(12.dp))
            OutlinePillButton(stringResource(Res.string.flush), onClick = onFlush, enabled = enabled)
            return@BrandCard
        }
        val warn = MaterialTheme.colorScheme.error
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // `status.fin` counts files finalized since the device booted, not the card total.
            Counter(stringResource(Res.string.storage_files_this_boot), status.fin)
            Counter(stringResource(Res.string.storage_buffered), status.buf?.toLong())
            // Firmware v6 keeps an open multi-row-group file on the card between batches.
            status.open?.let { Counter(stringResource(Res.string.storage_open), it.toLong()) }
            if (level.developer || (status.drop ?: 0) > 0) Counter(stringResource(Res.string.storage_dropped), status.drop, if ((status.drop ?: 0) > 0) warn else null)
            if (level.developer || (status.err ?: 0) > 0) Counter(stringResource(Res.string.storage_errors), status.err, if ((status.err ?: 0) > 0) warn else null)
            if (level.developer || (status.miss ?: 0) > 0) Counter(stringResource(Res.string.storage_missed), status.miss, if ((status.miss ?: 0) > 0) warn else null)
        }
        Spacer(Modifier.height(10.dp))
        StatLine(
            stringResource(Res.string.storage_microsd),
            when {
                status.sd == null -> notAvailableText()
                !status.sdMounted -> stringResource(Res.string.storage_not_mounted)
                else -> stringResource(
                    Res.string.storage_used_of,
                    status.sdUsedKib?.let { bytesText(it * 1024).resolve() } ?: "?",
                    status.sdKib?.let { bytesText(it * 1024).resolve() } ?: "?",
                )
            },
            valueColor = if (status.sd == 0) warn else MaterialTheme.colorScheme.onSurface,
        )
        if (level.developer) {
            status.openRowGroups?.let { StatLine(stringResource(Res.string.storage_open_row_groups), pluralStringResource(SharedRes.plurals.row_groups, it, it)) }
            StatLine(stringResource(Res.string.storage_codec), status.codec ?: notAvailableText())
            StatLine(stringResource(Res.string.storage_partial), status.part?.toString() ?: notAvailableText())
            StatLine(stringResource(Res.string.storage_uptime), status.upSeconds?.let { uptimeText(it).resolve() } ?: notAvailableText())
            StatLine(stringResource(Res.string.storage_heap), status.heap?.let { bytesText(it).resolve() } ?: notAvailableText())
        }
        if (status.storageFailed) {
            Spacer(Modifier.height(8.dp))
            WarningNote(stringResource(Res.string.storage_failed))
        }
        if (status.sdFull || status.sdDegraded) {
            Spacer(Modifier.height(8.dp))
            WarningNote(stringResource(if (status.sdFull) Res.string.storage_full else Res.string.storage_degraded))
        }
        Spacer(Modifier.height(12.dp))
        OutlinePillButton(stringResource(Res.string.flush), onClick = onFlush, enabled = enabled)
    }
}

@Composable
private fun Counter(label: String, value: Long?, color: Color? = null) {
    // The number and its label read as one element. A problem count also gets a warning icon, so
    // colour is never the only cue.
    Column(Modifier.semantics(mergeDescendants = true) {}) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (color != null) {
                Icon(AppIcons.Warning, contentDescription = stringResource(Res.string.storage_problem), tint = color, modifier = Modifier.size(18.dp))
            }
            Text(value?.toString() ?: notAvailableText(), style = MaterialTheme.typography.titleLarge, color = color ?: MaterialTheme.colorScheme.onSurface)
        }
        FitText(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Today's mean in the reader's units. PM2.5 keeps its own rounding. */
@Composable
private fun todayMean(today: TodaySoFar): String =
    if (today.metric.basis != null) {
        fmtPm(today.primaryMean.toDouble())
    } else {
        valueText(LocalTodayUnits.current.value(today.primaryMean.toDouble(), today.metric.unit))
    }

/**
 * The device card. Simple names the device and how it is connected. Detailed adds firmware and
 * protocol. Developer adds every identifier the firmware reports and the link details, with the
 * [endpoint] where the platform shows one. Today and Android's Device settings show the same card.
 */
@Composable
fun DeviceInfoCard(
    name: String?,
    info: DeviceInfo?,
    connection: ConnectionState,
    transport: TransportKind?,
    level: DetailLevel,
    modifier: Modifier = Modifier,
    pairingRepair: Boolean = false,
    configReadAtEpochMs: Long? = null,
    leftOut: Metrics.LeftOut? = null,
    endpoint: String? = null,
) {
    BrandCard(modifier = modifier) {
        Eyebrow(stringResource(Res.string.device_title), heading = true)
        Spacer(Modifier.height(6.dp))
        Text(name ?: stringResource(SharedRes.string.device_unnamed), style = MaterialTheme.typography.titleLarge)
        Text(
            if (connection.isReady && transport != null) {
                stringResource(Res.string.device_connected_over, transport.labelText())
            } else {
                connection.describe(level.developer, pairingRepair)
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (level.detailed) {
            Spacer(Modifier.height(8.dp))
            StatLine(stringResource(Res.string.device_firmware), info?.fw?.let { drawnValue(it) } ?: notAvailableText())
            StatLine(stringResource(Res.string.device_protocol), info?.proto?.let { "v$it" } ?: notAvailableText())
        }
        if (level.developer) {
            StatLine(stringResource(Res.string.device_schema), stringResource(Res.string.device_schema_cols, info?.schema ?: notAvailableText(), info?.cols?.toString() ?: notAvailableText()))
            StatLine(stringResource(Res.string.device_thing), info?.thing?.let { drawnValue(it) } ?: notAvailableText())
            StatLine(stringResource(Res.string.device_id), info?.dev?.let { drawnValue(it) } ?: notAvailableText())
            StatLine(stringResource(Res.string.device_boot), info?.boot?.let { drawnShortCode(it, 16) } ?: notAvailableText())
            StatLine(stringResource(Res.string.device_dictionary), info?.dict?.let { drawnShortCode(it, 12) } ?: notAvailableText())
            // A check that did not run leaves values without flags, so it is named here and never looks passed.
            leftOut?.let { left ->
                if (left.metrics.isNotEmpty()) StatLine(stringResource(Res.string.device_metrics_left_out), spokenList(left.metrics, listSeparator()))
                if (left.checks.isNotEmpty()) StatLine(stringResource(Res.string.device_checks_not_run), spokenList(left.checks, listSeparator()))
            }
            StatLine(stringResource(Res.string.device_max_read), info?.maxRead?.let { stringResource(SharedRes.string.unit_bytes, it.toString()) } ?: stringResource(Res.string.device_default))
            val payload = (connection as? ConnectionState.Ready)?.mtu?.takeIf { it > 3 }?.let { stringResource(Res.string.device_payload, it - 3) }
            StatLine(
                stringResource(Res.string.device_link),
                spokenList(listOfNotNull(transport?.labelText(), endpoint?.let { drawnValue(it) }, payload), listSeparator()).ifEmpty { notAvailableText() },
            )
            if (configReadAtEpochMs != null) {
                val label = stringResource(Res.string.device_config_read)
                val ago = rememberAgoFormatter()
                TickingText({ now -> "$label ${ago(now - configReadAtEpochMs)}" }, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
