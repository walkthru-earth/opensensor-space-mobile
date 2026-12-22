package space.opensensor.data.history

import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics
import space.opensensor.model.BundledCatalog
import space.opensensor.model.Thing
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** History over a board with three sensors for one quantity, the bundled Waveshare template (firmware #292). */
class SeveralSensorsTest {
    init {
        AirFamily.install()
    }

    private val template = BundledCatalog.templates.single { it.id == "waveshare-sim7670g-telemetry-v7" }
    private val crowpanel = BundledCatalog.templates.single { it.id == "crowpanel-epaper-telemetry-v1" }
    private val union = MetricCatalog().union.value
    private val shown = Metrics.pickerOrder(union.filter { template.datastream(it.column) != null }, template)

    private fun day(mean: Float) = listOf(TierBucket(86_400, 100, 100, 0, mean, mean, mean, 10_000))

    @Test
    fun eachSensorKeepsItsOwnMetric() {
        val property = assertNotNull(shown.firstOrNull { it.id == AirFamily.PM25_ATMOSPHERIC }).property
        val pm25 = shown.filter { it.property == property }
        assertEquals(listOf("pm25_epa", "pm25_atmospheric_ug_m3", "pm25_mass_ug_m3", "sps30_pm25_mass_ug_m3"), pm25.map { it.id })
        assertEquals(listOf("PMS5003T", "PMS5003T", "SEN63C", "SPS30"), pm25.map { it.sensorName })
        assertEquals(pm25.size, pm25.map { it.label }.toSet().size)
        // Only the column the view corrects is behind it. The other sensors have no corrected view.
        assertEquals(listOf("pm25_epa", "pm25_mass_ug_m3", "sps30_pm25_mass_ug_m3"), Metrics.withoutViewedRaw(pm25).map { it.id })
    }

    @Test
    fun oneColumnShowsAsEachBoardNamesIt() {
        val spec = assertNotNull(union.firstOrNull { it.id == "pm25_mass_ug_m3" })
        val here = Metrics.pickerOrder(listOf(spec), template).single()
        val there = Metrics.pickerOrder(listOf(spec), crowpanel).single()
        assertEquals("SEN63C PM2.5 mass concentration", here.label)
        assertEquals("PM2.5 mass concentration", there.label)
        assertNull(there.sensorName)
        // It is the CrowPanel's headline and not this board's.
        assertEquals(false to true, here.primary to there.primary)
    }

    @Test
    fun theHeadlineIsTheFirstSensorAndAnotherOnlyUnderItsOwnName() {
        assertEquals("pm25_epa", Metrics.defaultOf(shown)?.id)
        val all = mapOf("pm25_atmospheric_ug_m3" to day(9f), "pm25_mass_ug_m3" to day(20f), "sps30_pm25_mass_ug_m3" to day(30f))
        assertEquals("PMS5003T" to 9f, LatestDays.latest(all, shown)?.let { it.metric.sensorName to it.mean })
        // Without a reading of the first sensor the next one shows, named, never in the first one's place.
        val without = LatestDays.latest(all - "pm25_atmospheric_ug_m3" + ("co2_ppm" to day(500f)), shown)
        assertEquals("SEN63C" to 20f, without?.let { it.metric.sensorName to it.mean })
    }

    @Test
    fun aThingReadsItsMetricsUnderItsOwnNames() {
        val thing = Thing.join("w", template)
        val stored = assertNotNull(AirMetrics.pm25(thing))
        val corrected = assertNotNull(AirMetrics.pm25Corrected(thing))
        assertTrue(corrected.sameSource(stored))
        assertEquals("PMS5003T", MetricCatalog.shared.tiered(corrected, template)?.sensorName)
        assertEquals("PMS5003T", MetricCatalog.shared.tiered(stored, template)?.sensorName)
    }
}
