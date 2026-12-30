package space.opensensor.files

import androidx.compose.runtime.Composable
import kotlinx.datetime.LocalDate
import space.opensensor.designsystem.formatBrowserDate
import kotlin.time.Duration.Companion.days

/** The web app exports nothing. Its files came from an export or a sensor, and their owner still has those. */
@Composable
actual fun rememberExportPresenter(): ExportPresenter? = null

actual fun formatLocalDay(date: LocalDate): String = formatBrowserDate(date.toEpochDays() * 1.days.inWholeMilliseconds, "EEE d MMM y")
