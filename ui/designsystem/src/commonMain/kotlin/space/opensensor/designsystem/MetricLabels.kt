package space.opensensor.designsystem

import androidx.compose.runtime.Composable
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import space.opensensor.data.history.MetricSpec
import space.opensensor.designsystem.resources.Res
import space.opensensor.designsystem.resources.pm25_corrected
import space.opensensor.designsystem.resources.pm25_correction_info
import space.opensensor.designsystem.resources.pm25_raw
import space.opensensor.family.air.Pm25Basis
import space.opensensor.family.air.WhoGuidelines
import space.opensensor.model.SensorNames

/** The short label of a PM2.5 basis, "PM2.5 corrected" or "PM2.5 raw", on every chart and card. */
fun pm25LabelRes(basis: Pm25Basis): StringResource = when (basis) {
    Pm25Basis.CORRECTED -> Res.string.pm25_corrected
    Pm25Basis.RAW -> Res.string.pm25_raw
}

/** [pm25LabelRes] in words, followed by [sensor] where several sensors of the board measure it ([SensorNames]). */
@Composable
fun pm25Label(basis: Pm25Basis, sensor: String? = null): String = SensorNames.label(stringResource(pm25LabelRes(basis)), sensor)

/** What corrected and raw mean, one line for the info sheet of a PM2.5 card. */
@Composable
fun pm25CorrectionInfo(): String = stringResource(Res.string.pm25_correction_info)

/**
 * A metric's display label in the app's language, English where the board gives no other. The PM2.5
 * views say whether they are raw or corrected. Where several sensors measure it, it names the sensor.
 */
@Composable
fun metricLabel(metric: MetricSpec): String =
    metricLabelRes(metric)?.let { SensorNames.label(stringResource(it), metric.sensorName) } ?: metric.label(preferredLanguage())

/**
 * The app label that replaces a metric's registry label, set for the two views of a column on the
 * WHO PM2.5 scale and null otherwise. A raw or corrected view of any other quantity keeps its own label.
 * The raw one needs it, since a stored column is labelled by the registry, which does not say raw.
 */
fun metricLabelRes(metric: MetricSpec): StringResource? =
    metric.basis?.takeIf { metric.healthScale?.id == WhoGuidelines.PM25.id }?.let(::pm25LabelRes)
