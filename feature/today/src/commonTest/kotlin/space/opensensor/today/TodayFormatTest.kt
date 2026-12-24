package space.opensensor.today

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import space.opensensor.data.history.DeviceCapabilities
import space.opensensor.data.history.HistoryRange
import space.opensensor.data.history.HistorySeries
import space.opensensor.data.history.HistoryWindow
import space.opensensor.data.history.MetricCatalog
import space.opensensor.data.history.MetricSpec
import space.opensensor.data.history.TodaySoFar
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics
import space.opensensor.family.air.Pm25Basis
import space.opensensor.family.air.WhoGuidelines
import space.opensensor.model.BoardTemplate
import space.opensensor.model.BundledCatalog
import space.opensensor.model.ObservedProperty
import space.opensensor.model.TemplateKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TodayFormatTest {
    init {
        installAir()
    }

    @Test
    fun readingsDropATrailingZero() {
        assertEquals("21", fmt(21.0))
        assertEquals("21.5", fmt(21.46))
        assertEquals("1000.0", fmt(1000.0))
    }

    @Test
    fun fillReplacesEitherPlaceholder() {
        assertEquals("12 s ago", fill("%1\$s s ago", "12"))
        assertEquals("قبل 12 ث", fill("قبل %1\$d ث", "12"))
    }

    @Test
    fun todaySoFarComesFromTheHourlyDayAndIsNullWithoutAThing() = runTest {
        val zone = TimeZone.UTC
        val info = MutableStateFlow<DeviceInfo?>(null)
        val seen = mutableListOf<String>()
        val observe = { id: String, metric: MetricSpec, window: HistoryWindow ->
            seen += id
            flowOf(
                HistorySeries(metric, HistoryRange.DAY, window.fromS, window.toS, emptyList(), validRows = 30, expectedRows = 60, mean = 12.5f, max = 20f, binned = false),
            ) as Flow<HistorySeries>
        }
        assertNull(todaySoFar(info, observe, zone, flowOf(1_767_225_600L)).take(1).toList().single())

        info.value = WAVESHARE.copy(thing = "st-1")
        val value = todaySoFar(info, observe, zone, flowOf(1_767_225_600L)).filterNotNull().first()
        assertEquals(TodaySoFar(12.5f, 30, 0.5f, value.metric), value)
        assertEquals(AirMetrics.PM25_CORRECTED.id to "PMS5003T", value.metric.id to value.metric.sensorName)
        assertEquals(Pm25Basis.CORRECTED, value.metric.basis)
        assertEquals(List(todayMetrics(DeviceCapabilities.from(info.value)).size) { "st-1" }, seen, "each metric is read once, for this thing")
    }

    @Test
    fun todaySoFarOfADayOnlyTheSen63cMeasuredIsUnderItsName() = runTest {
        val observe = { _: String, metric: MetricSpec, window: HistoryWindow ->
            val mean = if (metric.id == "sen6x_pm25_ug_m3") 7.2f else null
            flowOf(
                HistorySeries(metric, HistoryRange.DAY, window.fromS, window.toS, emptyList(), validRows = if (mean == null) 0 else 30, expectedRows = 60, mean = mean, max = mean, binned = false),
            ) as Flow<HistorySeries>
        }
        val value = todaySoFar(MutableStateFlow<DeviceInfo?>(WAVESHARE.copy(thing = "st-1")), observe, TimeZone.UTC, flowOf(1_767_225_600L)).filterNotNull().first()
        assertEquals(7.2f, value.primaryMean)
        assertEquals("SEN63C", value.metric.sensorName)
        assertEquals(Pm25Basis.RAW, value.metric.basis)
    }

    @Test
    fun todaySoFarFallsBackToRawLabelledRawWithoutAValidHumidity() = runTest {
        val observe = { _: String, metric: MetricSpec, window: HistoryWindow ->
            val mean = if (metric.id == AirMetrics.PM25.id) 18f else null
            flowOf(
                HistorySeries(metric, HistoryRange.DAY, window.fromS, window.toS, emptyList(), validRows = if (mean == null) 0 else 30, expectedRows = 60, mean = mean, max = mean, binned = false),
            ) as Flow<HistorySeries>
        }
        val value = todaySoFar(MutableStateFlow<DeviceInfo?>(WAVESHARE.copy(thing = "st-1")), observe, TimeZone.UTC, flowOf(1_767_225_600L)).filterNotNull().first()
        assertEquals(TodaySoFar(18f, 30, 0.5f, value.metric), value)
        assertEquals(AirMetrics.PM25.id to "PMS5003T", value.metric.id to value.metric.sensorName)
        assertEquals(Pm25Basis.RAW, value.metric.basis)
    }

    @Test
    fun todaySoFarFollowsATemplateTheBoardServesAfterInfo() = runTest {
        val bundled = BundledCatalog.template(WAVESHARE.dict!!)!!
        val desc = "ab".repeat(32)
        // The board serves a new revision of its dict without the particle columns.
        val revised = bundled.copy(key = TemplateKey(bundled.dict, desc), datastreams = bundled.datastreams.filterNot { it.name.startsWith("pm") }, primary = null)
        val served = MutableStateFlow<List<BoardTemplate>>(emptyList())
        val asked = MutableStateFlow<List<String>>(emptyList())
        val observe = { _: String, metric: MetricSpec, window: HistoryWindow ->
            asked.value += metric.id
            flowOf(
                HistorySeries(metric, HistoryRange.DAY, window.fromS, window.toS, emptyList(), validRows = 30, expectedRows = 60, mean = 1f, max = 1f, binned = false),
            ) as Flow<HistorySeries>
        }
        val info = MutableStateFlow<DeviceInfo?>(WAVESHARE.copy(thing = "st-1", desc = desc.take(TemplateKey.DESC_PREFIX_HEX)))
        // One subscription across the template update, so the second value comes from the live flow.
        val seen = mutableListOf<TodaySoFar>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            todaySoFar(info, observe, TimeZone.UTC, flowOf(1_767_225_600L), served).filterNotNull().collect { seen += it }
        }
        runCurrent()
        // An unknown desc never borrows the bundled template of its dict (#259), so nothing shows yet.
        assertEquals(emptyList(), seen)
        served.value = listOf(revised)
        runCurrent()
        job.cancel()
        val after = seen.last()
        assertNotEquals(AirMetrics.PM25_CORRECTED.id, after.metric.id, "the served template has no particles")
        assertEquals(todayMetrics(DeviceCapabilities.from(info.value, listOf(revised))).first(), after.metric)
    }

    @Test
    fun todayMetricsKeepOnlyWhatTheHourlyTiersHoldForTheTemplate() {
        val bundled = BundledCatalog.template(WAVESHARE.dict!!)!!
        val desc = "ef".repeat(32)
        // The board serves a template that stores the raw PM2.5 column in another unit.
        val other = bundled.copy(
            key = TemplateKey(bundled.dict, desc),
            datastreams = bundled.datastreams.map { if (it.name == AirFamily.PM25) it.copy(unit = "ug/L") else it },
        )
        val info = WAVESHARE.copy(thing = "st-1", desc = desc.take(TemplateKey.DESC_PREFIX_HEX))
        val metrics = todayMetrics(DeviceCapabilities.from(info, listOf(other)))
        // The tiers bind each catalog spec to a file with inTemplate, which skips a changed unit, so
        // no tier holds this column and Today must not label buckets with it.
        assertEquals(emptyList(), metrics.filter { it.id == AirFamily.PM25 }, "a column in another unit is not tiered")
        metrics.forEach { assertEquals(MetricCatalog.shared.tiered(it, other), it, "${it.id} is the spec the tiers aggregate") }
    }

    /** The bundled boards come first, and their PM2.5 of the same column name is on the WHO scale. */
    @Test
    fun todaySoFarJudgesAColumnByItsOwnBoard() {
        val bundled = BundledCatalog.template(WAVESHARE.dict!!)!!
        val desc = "ce".repeat(32)
        val pollen = bundled.copy(
            key = TemplateKey(bundled.dict, desc),
            datastreams = bundled.datastreams.filter { it.name == AirFamily.PM25 }.map { it.copy(property = ObservedProperty("urn:example:pollen"), scale = null) },
            primary = AirFamily.PM25,
        )
        val info = WAVESHARE.copy(thing = "st-1", desc = desc.take(TemplateKey.DESC_PREFIX_HEX))
        assertEquals(listOf(null), todayMetrics(DeviceCapabilities.from(info, listOf(pollen))).map { it.healthScale })
        assertEquals(WhoGuidelines.PM25_ID, todayMetrics(DeviceCapabilities.from(WAVESHARE)).first().healthScale?.id)
    }

    @Test
    fun todaySoFarOfATemplateWithoutHumidityKeepsTheRawPm25Basis() {
        val bundled = BundledCatalog.template(WAVESHARE.dict!!)!!
        val desc = "cd".repeat(32)
        val dry = bundled.copy(key = TemplateKey(bundled.dict, desc), datastreams = bundled.datastreams.filterNot { it.name == AirFamily.RELATIVE_HUMIDITY })
        val info = WAVESHARE.copy(thing = "st-1", desc = desc.take(TemplateKey.DESC_PREFIX_HEX))
        val metrics = todayMetrics(DeviceCapabilities.from(info, listOf(dry)))
        assertEquals(AirFamily.PM25, metrics.first().id, "no corrected PM2.5 without humidity")
        assertTrue(metrics.all { it.basis == Pm25Basis.RAW })
    }

    @Test
    fun todaySoFarOfAThingWithoutParticlesAveragesItsFirstPrimary() {
        val soil = SoilFixture.capabilities()
        assertEquals(listOf(SoilFixture.MOISTURE), todayMetrics(soil).map { it.id })
        val air = todayMetrics(DeviceCapabilities.from(WAVESHARE))
        // The other particle sensors come last, each under its own column and name, never as the plain one.
        assertEquals(listOf(AirMetrics.PM25_CORRECTED.id, AirMetrics.PM25.id, "sen6x_pm25_ug_m3", "sps30_pm25_ug_m3"), air.map { it.id })
        assertEquals(listOf("PMS5003T", "PMS5003T", "SEN63C", "SPS30"), air.map { it.sensorName })
        assertEquals(listOf(Pm25Basis.CORRECTED, Pm25Basis.RAW, Pm25Basis.RAW, Pm25Basis.RAW), air.map { it.basis })
        assertEquals(emptyList(), todayMetrics(DeviceCapabilities.NONE))
    }

    private companion object {
        val WAVESHARE = DeviceInfo(proto = 3, schema = "waveshare-sim7670g-telemetry-v5", dict = "af5cb12e6541840adcf96908b8c48766f564d10306617aa93329a6cb86492b1c")
    }
}
