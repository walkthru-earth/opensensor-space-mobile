package space.opensensor.discover

import org.w3c.dom.Element
import space.opensensor.publicfeed.FeedProperty
import space.opensensor.units.UnitFormatter
import space.opensensor.units.UnitSystem
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DiscoverFormatTest {
    private fun p(precision: Double?) = FeedProperty("x", "X", "u", "Air", precision)

    @Test
    fun valuesFollowTheDictionaryPrecision() {
        assertEquals("14", formatValue(13.6, p(1.0)))
        assertEquals("21.5", formatValue(21.5, p(0.5)))
        assertEquals("430", formatValue(430.0, p(10.0)))
        assertEquals("-3.0", formatValue(-3.0, p(0.5)))
        assertEquals("0.1", formatValue(0.06, p(null)))
    }

    @Test
    fun imperialConvertsLabelsOnly() {
        val imperial = UnitFormatter(UnitSystem.IMPERIAL)
        val temp = FeedProperty("temperature", "Temperature", "°C", "Weather", 0.5)
        val pm = FeedProperty("pm25", "PM2.5", "µg/m³", "Air", 1.0)
        assertEquals("70.7", formatValue(21.5, temp, imperial))
        assertEquals("°F", unitLabel(temp, imperial))
        assertEquals("21.5", formatValue(21.5, temp))
        assertEquals("°C", unitLabel(temp))
        assertEquals("14", formatValue(13.6, pm, imperial))
        assertEquals("µg/m³", unitLabel(pm, imperial))
    }

    @Test
    fun imperialKeepsThePrecisionOfTheProperty() {
        val imperial = UnitFormatter(UnitSystem.IMPERIAL)
        assertEquals("71", formatValue(21.5, FeedProperty("t", "T", "°C", "Weather", 1.0), imperial))
        assertEquals("70.70", formatValue(21.5, FeedProperty("t", "T", "°C", "Weather", 0.01), imperial))
        assertEquals("29.92", formatValue(1013.25, FeedProperty("p", "P", "hPa", "Weather"), imperial))
    }

    @Test
    fun theDecimalsFollowTheDeclaredPrecision() {
        val expected = listOf(10.0 to 0, 1.0 to 0, 0.5 to 1, 0.1 to 1, 0.05 to 2, 0.01 to 2, 0.001 to 3, 0.0001 to 4, 1e-6 to 6, 1e-12 to 6)
        for ((precision, decimals) in expected) assertEquals(decimals, decimalsOf(precision), "$precision")
        for (undeclared in listOf(null, 0.0, -1.0, Double.NaN)) assertEquals(1, decimalsOf(undeclared), "$undeclared")
        assertEquals("0.013", formatValue(0.013, p(0.001)))
        assertEquals("0.013", formatMean(0.013, p(0.001), UnitFormatter.Metric))
    }

    @Test
    fun aMeanFollowsTheAverageRuleOfHistory() {
        val m = UnitFormatter.Metric
        assertEquals("13.6", formatMean(13.6, p(1.0), m))
        assertEquals("612", formatMean(612.4, p(null), m))
        assertEquals("0.04", formatMean(0.04, p(0.01), m))
    }

    @Test
    fun copyFollowsTheCopyRules() {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/commonMain/composeResources/values/strings.xml"))
        val all = listOf("string", "item").flatMap { tag ->
            val nodes = doc.getElementsByTagName(tag)
            (0 until nodes.length).map { (nodes.item(it) as Element).textContent }
        }
        assertTrue(all.size > 50)
        val broken = all.filter {
            val sentence = it.replace(Regex("%\\d+\\$[a-z]"), "X")
            '—' in sentence || '–' in sentence || ';' in sentence || ':' in sentence || "%%" in sentence || "\\'" in sentence
        }
        assertTrue(broken.isEmpty(), "copy rule violations $broken")
    }
}
