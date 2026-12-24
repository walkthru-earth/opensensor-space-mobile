package space.opensensor.ui.scan

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import space.opensensor.data.history.FileTemplates
import space.opensensor.data.history.MetricCatalog
import space.opensensor.data.history.Metrics
import space.opensensor.data.history.ServedTemplates
import space.opensensor.data.local.database.MetricBucket
import space.opensensor.data.local.database.ThingTemplateKey
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics
import space.opensensor.family.air.WhoGuidelines
import space.opensensor.model.BundledCatalog
import space.opensensor.model.Datastream
import space.opensensor.model.ObservedProperty
import space.opensensor.model.TemplateKey

@OptIn(ExperimentalCoroutinesApi::class)
class LatestDaysTest {
    init {
        AirFamily.install()
    }

    private fun day(thing: String, metric: String, startS: Long, mean: Float, valid: Int = 100) = MetricBucket(
        thing = thing, metricId = metric, resolution = 86_400L, startEpochS = startS,
        rows = 100, validRows = valid, estimatedRows = 0, mean = mean, min = mean, max = mean, sampleIntervalMs = 10_000,
    )

    private val corrected = AirMetrics.PM25_CORRECTED.id
    private val raw = AirMetrics.PM25.id

    @Test
    fun `each thing shows its main metric, corrected when that is the newest day and raw otherwise`() {
        val metrics = MetricCatalog.shared.union.value
        val rows = metrics.map { m ->
            when (m.id) {
                corrected -> listOf(day("humid", corrected, 172_800, 8f), day("old-rh", corrected, 0, 7f))
                raw -> listOf(
                    day("humid", raw, 172_800, 11f),
                    day("cores3", raw, 172_800, 20f),
                    day("old-rh", raw, 86_400, 12f),
                    day("empty", raw, 86_400, 0f, valid = 0),
                )
                AirMetrics.HUMIDITY.id -> listOf(day("empty", AirMetrics.HUMIDITY.id, 86_400, 50f))
                else -> emptyList()
            }
        }
        val waveshare = BundledCatalog.templates.single { it.id == "waveshare-sim7670g-telemetry-v8" }
        val out = latestDays(rows, metrics, listOf("humid", "old-rh", "empty").associateWith { waveshare })
        assertEquals(corrected to 8f, out.getValue("humid").let { it.metric.id to it.mean })
        // No humidity sensor, so raw.
        assertEquals(raw to 20f, out.getValue("cores3").let { it.metric.id to it.mean })
        // The humidity sensor stopped, the newest day is raw only, so it shows raw.
        assertEquals(raw to 12f, out.getValue("old-rh").let { it.metric.id to it.mean })
        // Only humidity has data, so humidity is its main metric, never a PM2.5 day without rows.
        assertEquals(AirMetrics.HUMIDITY.id, out.getValue("empty").metric.id)
        assertNull(out["none"])
    }

    @Test
    fun `a thing is judged by its own board`() {
        val bundled = BundledCatalog.templates.first()
        val pollen = bundled.copy(
            key = TemplateKey("ce".repeat(32), "ce".repeat(32)),
            datastreams = bundled.datastreams.map { if (it.name == AirFamily.PM25) it.copy(property = ObservedProperty("urn:example:pollen"), scale = null) else it },
        )
        for (metrics in listOf(Metrics.catalogOf(listOf(bundled, pollen)), Metrics.catalogOf(listOf(pollen, bundled)))) {
            val rows = metrics.map { m -> if (m.id == AirFamily.PM25) listOf(day("air", m.id, 86_400, 80f), day("pollen", m.id, 86_400, 80f)) else emptyList() }
            val out = latestDays(rows, metrics, mapOf("air" to bundled, "pollen" to pollen))
            assertEquals(WhoGuidelines.PM25_ID, out.getValue("air").metric.healthScale?.id)
            assertNull(out.getValue("pollen").metric.healthScale)
        }
    }

    @Test
    fun `a template that comes after the file brings its scale at once`() = runTest {
        val bundled = BundledCatalog.templates.first()
        fun board(digit: String, edit: (Datastream) -> Datastream) = bundled.copy(
            key = TemplateKey(digit.repeat(64), digit.repeat(64)),
            datastreams = bundled.datastreams.map { if (it.name == AirFamily.PM25) edit(it) else it },
        )
        val served = ServedTemplates()
        served.add(board("1") { it.copy(property = ObservedProperty("urn:example:pollen"), scale = null) })
        val late = board("2") { it }
        val union = served.catalog.union.value
        val keys = flowOf(listOf(ThingTemplateKey("a", late.dict, late.key.desc, 1, 1)))
        val seen = mutableListOf<String?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            observeLatestDays(served.catalog, FileTemplates.over(served), { m -> flowOf(if (m == AirFamily.PM25) listOf(day("a", m, 86_400, 80f)) else emptyList()) }, keys)
                .collect { seen += it.getValue("a").metric.healthScale?.id }
        }
        runCurrent()
        assertNull(seen.last())
        served.add(late)
        runCurrent()
        assertEquals("the union stays equal, so only the templates tell", union, served.catalog.union.value)
        assertEquals(WhoGuidelines.PM25_ID, seen.last())
    }

    @Test
    fun `a thing names its value by its own board`() {
        val metrics = MetricCatalog.shared.union.value
        val mass = "pm25_ug_m3"
        val rows = metrics.map { m -> if (m.id == mass) listOf(day("three", mass, 86_400, 7f), day("one", mass, 86_400, 9f)) else emptyList() }
        val boards = BundledCatalog.templates.associateBy { it.id }
        val out = latestDays(
            rows,
            metrics,
            mapOf("three" to boards.getValue("waveshare-sim7670g-telemetry-v8"), "one" to boards.getValue("crowpanel-epaper-telemetry-v2")),
        )
        assertEquals("PMS5003T" to 7f, out.getValue("three").let { it.metric.sensorName to it.mean })
        assertEquals("PM2.5 mass concentration · PMS5003T", out.getValue("three").metric.label)
        assertNull(out.getValue("one").metric.sensorName)
        assertEquals("PM2.5 mass concentration", out.getValue("one").metric.label)
    }
}
