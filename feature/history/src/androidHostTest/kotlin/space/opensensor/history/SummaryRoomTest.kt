package space.opensensor.history

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import space.opensensor.data.history.HistoryPoint
import space.opensensor.data.history.HistoryRange
import space.opensensor.data.history.HistorySeries
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics
import space.opensensor.uitest.Phone
import space.opensensor.uitest.PhonePage
import space.opensensor.units.UnitFormatter
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The figures below a chart keep their room, the longest of them too. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SummaryRoomTest {
    init {
        AirFamily.install()
    }

    private fun texts(phone: Phone, range: HistoryRange): List<TextLayoutResult> {
        val series = HistorySeries(AirMetrics.PM25, range, 0, 86_400, listOf(HistoryPoint(0, 60, 112.4f, 112.4f, 388.5f, 1f)), 1_234, 1_234, 112.4f, 388.5f, binned = true)
        return PhonePage(phone) {
            // As wide as in the card of the chart.
            OpenSensorTheme { Column(Modifier.fillMaxWidth().padding(horizontal = 36.dp)) { Summary(series, UnitFormatter.Metric, stepNamed = false) {} } }
        }.use { page ->
            assertEquals(emptyList(), page.cutTexts(), "$phone, $range")
            page.nodes().flatMap { node -> mutableListOf<TextLayoutResult>().also { node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(it) } }
        }
    }

    @Test
    fun noFigureIsPressedIntoAColumnOfLetters() {
        for (width in listOf(320, 411)) {
            for (arabic in listOf(false, true)) {
                for (font in listOf(1f, 2f)) {
                    for (range in HistoryRange.entries) {
                        val phone = Phone(arabic, font, width)
                        val texts = texts(phone, range)
                        assertTrue(texts.any { "234" in it.layoutInput.text.text }, "$phone says the count of readings")
                        for (text in texts) assertTrue(text.lineCount == 1, "$phone, $range breaks '${text.layoutInput.text.text}' into ${text.lineCount} lines")
                    }
                }
            }
        }
    }

    @Test
    fun aDaySaysItsShareAtTheRingOnly() {
        fun shares(range: HistoryRange) = texts(Phone(width = 411), range).count { it.layoutInput.text.text.endsWith(" %") }
        assertEquals(0, shares(HistoryRange.DAY))
        assertEquals(1, shares(HistoryRange.WEEK))
    }
}
