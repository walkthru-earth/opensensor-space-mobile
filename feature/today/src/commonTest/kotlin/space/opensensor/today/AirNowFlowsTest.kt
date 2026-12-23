package space.opensensor.today

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import space.opensensor.data.DeviceMessage
import space.opensensor.data.history.HistoryPoint
import space.opensensor.data.history.HistoryRange
import space.opensensor.data.history.HistorySeries
import space.opensensor.data.history.HistoryWindow
import space.opensensor.data.history.MetricSpec
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.LiveSample
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics
import space.opensensor.family.air.Averaging
import space.opensensor.family.air.NowReading
import space.opensensor.family.air.Pm25Basis
import space.opensensor.family.air.Pm25NowCast
import space.opensensor.family.air.QcFlags
import space.opensensor.family.air.QcRules
import space.opensensor.model.BoardTemplate
import space.opensensor.model.BundledCatalog
import space.opensensor.model.TemplateKey
import space.opensensor.settings.DetailLevel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class AirNowFlowsTest {
    init {
        AirFamily.install()
    }

    private val hour = 1_767_225_600L // a whole UTC hour

    /** The AirNow worked example as hourly points, the latest complete hour first, the running hour at 99. */
    private fun airNowHours(): List<HistoryPoint> {
        val means = listOf(21f, null, 35f, 49.2f, 48.6f, 53.7f, 66.2f, 69.2f, 64.9f, 50f, 43f, 34.9f)
        val past = means.mapIndexed { i, m -> HistoryPoint(hour - (i + 1) * 3_600L, hour - i * 3_600L, m, null, null, 1f) }
        return past + HistoryPoint(hour, hour + 3_600, 99f, null, null, 0.2f)
    }

    private fun series(metric: MetricSpec, window: HistoryWindow, points: List<HistoryPoint>) =
        HistorySeries(metric, HistoryRange.DAY, window.fromS, window.toS, points, validRows = 0, expectedRows = 0, mean = null, max = null, binned = false)

    @Test
    fun theNowCastReadsTheTwelveHoursBeforeTheRunningOne() = runTest {
        val windows = mutableListOf<HistoryWindow>()
        val observe = { _: String, metric: MetricSpec, window: HistoryWindow ->
            windows += window
            flowOf(series(metric, window, airNowHours())) as Flow<HistorySeries>
        }
        val cast = pm25NowCast(MutableStateFlow<DeviceInfo?>(WAVESHARE.copy(thing = "st-1")), observe, flowOf(hour)).filterNotNull().first()
        assertEquals(28.4, cast.value, 1e-9)
        assertEquals(Pm25Basis.CORRECTED, cast.basis)
        assertEquals(HistoryWindow(hour - 12 * 3_600, hour, TimeZone.UTC), windows.first())
    }

    @Test
    fun theNowCastFallsBackToRawAndIsNullWithoutTheHours() = runTest {
        val observe = { _: String, metric: MetricSpec, window: HistoryWindow ->
            flowOf(series(metric, window, if (metric.id == AirMetrics.PM25.id) airNowHours() else emptyList())) as Flow<HistorySeries>
        }
        val info = MutableStateFlow<DeviceInfo?>(WAVESHARE.copy(thing = "st-1"))
        assertEquals(Pm25Basis.RAW, pm25NowCast(info, observe, flowOf(hour)).filterNotNull().first().basis)
        val empty = { _: String, metric: MetricSpec, window: HistoryWindow -> flowOf(series(metric, window, emptyList())) as Flow<HistorySeries> }
        assertNull(pm25NowCast(info, empty, flowOf(hour)).take(2).toList().last())
    }

    /** A new hour keeps the last NowCast until its window is read, a new thing drops it first. */
    @Test
    fun aNewHourKeepsTheLastAnswerAndANewThingDropsIt() = runTest {
        val observe = { _: String, metric: MetricSpec, window: HistoryWindow ->
            // The next hour's window reads the same twelve means, shifted by one hour.
            val shift = window.toS - hour
            flowOf(series(metric, window, airNowHours().map { it.copy(startS = it.startS + shift, endS = it.endS + shift) })) as Flow<HistorySeries>
        }
        val info = MutableStateFlow<DeviceInfo?>(WAVESHARE.copy(thing = "st-1"))
        val hours = MutableStateFlow(hour)
        val seen = mutableListOf<Pm25NowCast?>()
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        scope.launch { pm25NowCast(info, observe, hours).collect { seen += it } }
        assertEquals(listOf(null, 28.4), seen.map { it?.value })
        hours.value = hour + 3_600
        assertEquals(listOf(null, 28.4, 28.4), seen.map { it?.value }, "no null between two hours")
        info.value = WAVESHARE.copy(thing = "st-2")
        assertEquals(listOf(null, 28.4, 28.4, null, 28.4), seen.map { it?.value }, "a new thing starts empty")
    }

    /** An unknown desc has no thing until its board serves the template, then the NowCast starts (#259). */
    @Test
    fun theNowCastFollowsATemplateTheBoardServesAfterInfo() = runTest {
        val bundled = BundledCatalog.template(WAVESHARE.dict!!)!!
        val desc = "ab".repeat(32)
        val revised = bundled.copy(key = TemplateKey(bundled.dict, desc))
        val observe = { _: String, metric: MetricSpec, window: HistoryWindow ->
            flowOf(series(metric, window, airNowHours())) as Flow<HistorySeries>
        }
        val info = MutableStateFlow<DeviceInfo?>(WAVESHARE.copy(thing = "st-1", desc = desc.take(TemplateKey.DESC_PREFIX_HEX)))
        val served = MutableStateFlow<List<BoardTemplate>>(emptyList())
        val seen = mutableListOf<Pm25NowCast?>()
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        scope.launch { pm25NowCast(info, observe, flowOf(hour), served).collect { seen += it } }
        assertEquals(listOf(null), seen.map { it?.value }, "no thing before the template is known")
        served.value = listOf(revised)
        assertEquals(28.4, seen.last()?.value, "the served template starts the NowCast in the same session")
    }

    /** A template without humidity drops the corrected candidate and still casts on raw. */
    @Test
    fun aTemplateWithoutHumidityCastsOnRawOnly() = runTest {
        val bundled = BundledCatalog.template(WAVESHARE.dict!!)!!
        val desc = "cd".repeat(32)
        val dry = bundled.copy(key = TemplateKey(bundled.dict, desc), datastreams = bundled.datastreams.filterNot { it.name == AirFamily.RELATIVE_HUMIDITY })
        val asked = mutableListOf<String>()
        val observe = { _: String, metric: MetricSpec, window: HistoryWindow ->
            asked += metric.id
            flowOf(series(metric, window, airNowHours())) as Flow<HistorySeries>
        }
        val info = MutableStateFlow<DeviceInfo?>(WAVESHARE.copy(thing = "st-1", desc = desc.take(TemplateKey.DESC_PREFIX_HEX)))
        val cast = pm25NowCast(info, observe, flowOf(hour), MutableStateFlow(listOf(dry))).filterNotNull().first()
        assertEquals(Pm25Basis.RAW, cast.basis)
        assertEquals(listOf(AirFamily.PM25), asked.distinct(), "the corrected buckets are never read")
    }

    /** A template that stores every PM2.5 column in another unit has no tiered candidate, so no NowCast and no reads. */
    @Test
    fun aTemplateWithoutTieredPm25HasNoNowCast() = runTest {
        val bundled = BundledCatalog.template(WAVESHARE.dict!!)!!
        val desc = "ef".repeat(32)
        val other = bundled.copy(
            key = TemplateKey(bundled.dict, desc),
            datastreams = bundled.datastreams.map { if (it.name.startsWith("pm25")) it.copy(unit = "mg/m3") else it },
        )
        val asked = mutableListOf<String>()
        val observe = { _: String, metric: MetricSpec, window: HistoryWindow ->
            asked += metric.id
            flowOf(series(metric, window, airNowHours())) as Flow<HistorySeries>
        }
        val info = MutableStateFlow<DeviceInfo?>(WAVESHARE.copy(thing = "st-1", desc = desc.take(TemplateKey.DESC_PREFIX_HEX)))
        assertNull(pm25NowCast(info, observe, flowOf(hour), MutableStateFlow(listOf(other))).take(1).toList().single())
        assertEquals(emptyList(), asked)
    }

    @Test
    fun noNowCastWithoutAnAirThing() = runTest {
        val seen = mutableListOf<String>()
        val observe = { id: String, metric: MetricSpec, window: HistoryWindow ->
            seen += id
            flowOf(series(metric, window, airNowHours())) as Flow<HistorySeries>
        }
        assertNull(pm25NowCast(MutableStateFlow<DeviceInfo?>(null), observe, flowOf(hour)).take(1).toList().single())
        assertNull(pm25NowCast(MutableStateFlow<DeviceInfo?>(SoilFixture.info), observe, flowOf(hour)).take(1).toList().single())
        assertEquals(emptyList(), seen)
    }

    private fun live(i: Int, n03: Int = 900) = LiveSample.parse(
        """{"seq":$i,"utc":${1_757_990_410_000_000L + i * 10_000_000L},"st":4,"pm1":8,"pm25":12,"pm10":14,"n03":$n03,"n05":250,"n1":30,"n25":2,"rh":50}""",
    )

    @Test
    fun liveFlagsComeFromOneWindowPerThing() = runTest {
        val a = WAVESHARE.copy(thing = "st-a")
        val snapshots = (1..QcRules.FLATLINE_ROWS).map { TodaySnapshot(address = "AA", info = a, live = live(it)) } +
            TodaySnapshot(address = "AA", info = WAVESHARE.copy(thing = "st-b"), live = live(QcRules.FLATLINE_ROWS + 1))
        val flags = snapshots.asFlow().withLiveQc().map { it.second }.toList()
        assertEquals(QcFlags.NONE, flags[QcRules.FLATLINE_ROWS - 2])
        assertEquals(QcFlags.FLATLINE, flags[QcRules.FLATLINE_ROWS - 1])
        assertEquals(QcFlags.NONE, flags.last(), "a new thing starts a new window")
    }

    @Test
    fun theControllerJudgesTheNowCastAndCarriesTheLiveFlags() = runTest {
        val source = object : TodaySource {
            override val snapshot = MutableStateFlow(TodaySnapshot(address = "AA", info = WAVESHARE.copy(thing = "st-1"), live = live(1)))
            override val notices = MutableSharedFlow<DeviceMessage>()
            override fun sync() = Unit
            override fun flush() = Unit
            override fun stopSync() = Unit
            override fun reconnect() = Unit
            override fun disconnect() = Unit
        }
        val nowCast = MutableStateFlow<Pm25NowCast?>(null)
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        val c = TodayController(scope, source, MutableStateFlow(DetailLevel.DETAILED), nowCast)
        assertEquals(Averaging.LIVE, (c.state.value.airReading as NowReading.Reading).averaging)
        nowCast.value = Pm25NowCast(40.0, Pm25Basis.RAW)
        val cast = c.state.value.airReading as NowReading.Reading
        assertEquals(Averaging.NOWCAST, cast.averaging)
        assertEquals(40.0, cast.primary, 0.0)
        assertEquals(12.0, cast.live, 0.0)
        (2..QcRules.FLATLINE_ROWS).forEach { source.snapshot.value = source.snapshot.value.copy(live = live(it)) }
        assertEquals(QcFlags.FLATLINE, c.state.value.liveFlags)
        assertEquals(QcFlags.FLATLINE, (c.state.value.airReading as NowReading.Reading).flags)
    }

    private companion object {
        val WAVESHARE = DeviceInfo(proto = 3, schema = "waveshare-sim7670g-telemetry-v5", dict = "af5cb12e6541840adcf96908b8c48766f564d10306617aa93329a6cb86492b1c")
    }
}
