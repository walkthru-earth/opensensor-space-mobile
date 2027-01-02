package space.opensensor.history

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.datetime.TimeZone
import space.opensensor.data.history.HistoryColumn
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import space.opensensor.units.UnitFormatter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * #119. A screen reader steps through the Day ring one hour at a time after the day summary, and the
 * hour nodes sit on the ring inside its bounds, also at 200 percent font size.
 */
@OptIn(ExperimentalTestApi::class)
class DayRingSemanticsTest {
    init {
        AirFamily.install()
    }

    private fun hour(index: Int, mean: Float?, estimated: Boolean = false) = HistoryColumn(
        startS = index * HOUR,
        endS = (index + 1) * HOUR,
        mean = mean,
        max = mean,
        coverage = if (mean == null) 0f else 1f,
        estimatedShare = if (estimated) 1f else 0f,
    )

    // 3 µg/m³ is within the guideline, 22 within interim target 4, 40 within interim target 2. 05:00 is empty.
    private val day = (0 until 24).map { h ->
        when (h) {
            0 -> hour(h, 3f)
            5 -> hour(h, null)
            12 -> hour(h, 40f, estimated = true)
            else -> hour(h, 22f)
        }
    }

    private data class Spoken(val text: String, val order: Float?, val node: SemanticsNode)

    private fun described(root: SemanticsNode): List<Spoken> {
        val out = ArrayList<Spoken>()
        fun walk(node: SemanticsNode) {
            node.config.getOrElseNullable(SemanticsProperties.ContentDescription) { null }?.let {
                out += Spoken(it.joinToString(), node.config.getOrElseNullable(SemanticsProperties.TraversalIndex) { null }, node)
            }
            node.children.forEach(::walk)
        }
        walk(root)
        return out
    }

    /** Renders the ring, checks the summary and the hour nodes, and returns what each hour says in order. */
    private suspend fun rendered(showStep: Boolean, fontScale: Float = 1f): List<String> {
        var said = emptyList<String>()
        render {
            setContent {
                val base = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale)) {
                    MaterialTheme {
                        Box(Modifier.width(360.dp)) {
                            DayRing(day, AirMetrics.PM25, 0, DAY, mean = 20f, coverage = 0.96f, nowS = null, selected = null, zone = TimeZone.UTC, units = UnitFormatter.Metric, showStep = showStep)
                        }
                    }
                }
            }
            awaitContent()
            val spoken = described(onRoot(useUnmergedTree = true).fetchSemanticsNode())
            val summary = spoken.single { it.order == -1f }
            assertTrue("through the day" in summary.text, summary.text)
            val hours = spoken.filter { (it.order ?: -1f) >= 0f }.sortedBy { it.order }
            assertEquals(23, hours.size, hours.joinToString { it.text })
            assertEquals("00:00", hours.first().text.substringBefore(","))
            assertEquals("23:00", hours.last().text.substringBefore(","))
            assertTrue(hours.none { it.text.startsWith("05:00") }, "an empty hour has no node")
            val ring = summary.node.boundsInRoot
            for (h in hours) {
                val b = h.node.boundsInRoot
                assertTrue(b.width > 0f && ring.contains(b.center), "${h.text} at $b is outside the ring $ring")
            }
            said = hours.map { it.text }
        }
        return said
    }

    /** The registry scale's own name for step [index], so a reworded registry needs no test change. */
    private fun step(index: Int): String = AirMetrics.PM25.healthScale!!.names[index].get("en")

    @Test
    fun detailedReadsEachHourWithItsWhoStep() = renderTests {
        val said = rendered(showStep = true)
        assertEquals("00:00, 3.0 µg/m³, Fresh air, ${step(0)}", said.first())
        assertTrue("12:00, 40.0 µg/m³, Poor, ${step(3)}, estimated time" in said, said.joinToString("\n"))
    }

    @Test
    fun simpleReadsEachHourAndNeverNamesWho() = renderTests {
        val said = rendered(showStep = false)
        assertEquals("00:00, 3.0 µg/m³, Fresh air", said.first())
        assertTrue(said.none { "WHO" in it }, said.joinToString("\n"))
    }

    @Test
    fun theDayThatRunsSaysThatItsShareIsOfTheDaySoFar() = renderTests {
        suspend fun summary(nowS: Long?): String {
            var said = ""
            render {
                setContent {
                    MaterialTheme { DayRing(day, AirMetrics.PM25, 0, DAY, mean = 20f, coverage = 0.62f, nowS = nowS, selected = null, zone = TimeZone.UTC, units = UnitFormatter.Metric, showStep = false) }
                }
                awaitContent()
                said = described(onRoot(useUnmergedTree = true).fetchSemanticsNode()).single { it.order == -1f }.text
            }
            return said
        }
        val running = summary(nowS = 13 * HOUR)
        assertTrue("62 % of the day so far" in running, running)
        val over = summary(nowS = DAY + HOUR)
        assertTrue("62 % of the day" in over && "so far" !in over, over)
    }

    @Test
    fun hourNodesStayOnTheRingAtTwiceTheFontSize() = renderTests {
        rendered(showStep = false, fontScale = 2f)
    }

    private companion object {
        const val HOUR = 3_600L
        const val DAY = 24 * HOUR
    }
}
