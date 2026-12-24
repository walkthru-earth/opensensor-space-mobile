package space.opensensor.today

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import org.jetbrains.compose.resources.stringResource
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.history.Metrics
import space.opensensor.model.BoardTemplate
import space.opensensor.model.BundledCatalog
import space.opensensor.model.RowCheck
import space.opensensor.model.RowValues
import space.opensensor.model.SensorFamily
import space.opensensor.settings.DetailLevel
import space.opensensor.today.resources.Res
import space.opensensor.today.resources.device_checks_not_run
import space.opensensor.today.resources.device_metrics_left_out
import kotlin.test.Test

/** Developer names what a board does not get, so a check that did not run never looks passed. */
@OptIn(ExperimentalTestApi::class)
class DeviceInfoCardTest {
    private val template = BundledCatalog.templates.first()
    private val column = template.datastreams.last().name

    /** Declares a stored column as its own metric, and judges it with [rules]. */
    private inner class Clashing(private val rules: String, declared: String? = null) : SensorFamily {
        override val derivedUnits = listOfNotNull(declared).associateWith { "%" }

        override fun rowChecks(template: BoardTemplate): List<RowCheck> = listOf(
            object : RowCheck {
                override val id = rules
                override val columns = listOf(column)
                override val judged = setOf(column)

                override fun flags(timeMs: LongArray, values: List<RowValues>) = IntArray(timeMs.size)
            },
        )
    }

    private fun render(level: DetailLevel, families: List<SensorFamily>, lines: Int) = runComposeUiTest {
        var titles = emptyList<String>()
        val left = Metrics.leftOut(template, families)
        setContent {
            MaterialTheme {
                titles = listOf(stringResource(Res.string.device_metrics_left_out), stringResource(Res.string.device_checks_not_run))
                DeviceInfoCard(name = null, info = null, connection = ConnectionState.Disconnected, transport = null, level = level, leftOut = left)
            }
        }
        (titles + listOf(column, "second-rules")).forEach { onAllNodesWithText(it).assertCountEquals(lines) }
        onAllNodesWithText("first-rules").assertCountEquals(0)
    }

    private val clash = listOf(Clashing("first-rules", declared = column), Clashing("second-rules"))

    @Test
    fun developerNamesTheMetricAndTheCheckLeftOut() = render(DetailLevel.DEVELOPER, clash, lines = 1)

    @Test
    fun theOtherLevelsAndABoardWithoutAClashSayNothing() {
        render(DetailLevel.DETAILED, clash, lines = 0)
        render(DetailLevel.DEVELOPER, emptyList(), lines = 0)
    }
}
