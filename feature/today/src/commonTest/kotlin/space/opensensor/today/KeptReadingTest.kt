package space.opensensor.today

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.history.DaySpan
import space.opensensor.data.history.HistoryRange
import space.opensensor.data.history.HistorySeries
import space.opensensor.data.history.HistoryTiers
import space.opensensor.data.history.HistoryWindow
import space.opensensor.data.history.LatestReading
import space.opensensor.data.history.MetricSpec
import space.opensensor.data.history.Resolution
import space.opensensor.data.history.TierBucket
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.LiveSample
import space.opensensor.designsystem.LinkRetry
import space.opensensor.family.air.AirMetrics
import space.opensensor.settings.DetailLevel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the Station page says of a sensor that is not here. */
class KeptReadingTest {
    init {
        installAir()
    }

    private val day = 1_767_225_600L
    private val kept = KeptReading(LatestReading(day + 900, 12f, AirMetrics.PM25))
    private val ready = ConnectionState.Ready(247)
    private val sample = LiveSample.parse("""{"st":4,"pm25":14.9}""")

    private fun state(snapshot: TodaySnapshot, last: KeptReading? = kept, level: DetailLevel = DetailLevel.SIMPLE) = TodayUiState(snapshot, level, kept = last)

    @Test
    fun aSensorThatIsAwayShowsWhatThisPhoneKept() {
        val away = state(TodaySnapshot())
        assertTrue(away.away)
        assertTrue(away.showsKept)
        assertTrue(state(TodaySnapshot(), KeptReading(null)).showsKept, "an empty phone says so and does not wait")
        assertFalse(state(TodaySnapshot(), last = null).showsKept, "the archive is still being read")
    }

    @Test
    fun itStaysWhileTheSensorConnectsAndGoesWithTheFirstSample() {
        listOf(ConnectionState.Connecting, ready).forEach {
            val link = state(TodaySnapshot(connection = it))
            assertTrue(link.showsKept, "$it")
            assertFalse(link.away, "$it")
            assertFalse(state(TodaySnapshot(connection = it), KeptReading(null)).showsKept, "$it waits for its first reading")
        }
        assertFalse(state(TodaySnapshot(reconnecting = LinkRetry(1, 3, "lost"))).away)
        assertFalse(state(TodaySnapshot(connection = ready, live = sample, liveAtEpochMs = 1)).showsKept)
    }

    @Test
    fun withoutALinkTheNewerOfTheLastSampleAndTheArchiveIsShown() {
        val keptMs = (day + 900) * 1000
        assertFalse(state(TodaySnapshot(live = sample, liveAtEpochMs = keptMs + 1)).showsKept)
        assertTrue(state(TodaySnapshot(live = sample, liveAtEpochMs = keptMs - 1)).showsKept)
        val ahead = KeptReading(LatestReading(kotlin.time.Clock.System.now().epochSeconds + 86_400, 12f, AirMetrics.PM25))
        assertFalse(state(TodaySnapshot(live = sample, liveAtEpochMs = keptMs), ahead).showsKept, "a wrong clock does not make it newer")
    }

    @Test
    fun aSensorNeverReadSinceTheStartHasNoCardThatOnlyWaits() {
        val cards = state(TodaySnapshot(), level = DetailLevel.DETAILED).cards
        assertEquals(listOf(TodayCard.NOW, TodayCard.TODAY_SO_FAR, TodayCard.SMART_SYNC), cards)
        assertTrue(TodayCard.STORAGE in state(TodaySnapshot(), last = null, level = DetailLevel.DETAILED).cards)
    }

    private val corrected = AirMetrics.PM25_CORRECTED

    private val tiers = object : HistoryTiers {
        override fun observe(thing: String, metricId: String, tier: Resolution, fromS: Long, toS: Long): Flow<List<TierBucket>> =
            flowOf(if (thing == "st-1" && metricId == corrected.id) listOf(TierBucket(day, 90, 90, 0, 12f, 9f, 15f, 10_000)) else emptyList())
        override fun observeDays(thing: String) = flowOf(DaySpan(1, day, day))
        override fun observeMetricsWithData(thing: String) = flowOf(setOf(corrected.id))
    }
    private val metrics = { _: String -> flowOf(listOf(corrected, AirMetrics.PM25)) }

    @Test
    fun theReadingComesFromTheArchiveOfTheSavedThing() = runTest {
        val reading = keptReading(flowOf("st-1"), tiers, metrics).first().reading
        assertEquals(day + 900 to 12f, reading?.let { it.endEpochS to it.mean })
        assertEquals(KeptReading(null), keptReading(flowOf(null), tiers, metrics).first())
        assertEquals(KeptThing("st-1", listOf(corrected)), keptThing(flowOf("st-1"), tiers, metrics).first())
        assertNull(keptThing(flowOf(""), tiers, metrics).first())
    }

    @Test
    fun todaySoFarNeedsNoLinkEither() = runTest {
        val asked = mutableListOf<String>()
        val observe = { thing: String, metric: MetricSpec, window: HistoryWindow ->
            asked += thing
            flowOf(HistorySeries(metric, HistoryRange.DAY, window.fromS, window.toS, emptyList(), validRows = 90, expectedRows = 900, mean = 12f, max = null, binned = false)) as Flow<HistorySeries>
        }
        val info = flowOf<DeviceInfo?>(null)
        val today = todaySoFar(info, observe, TimeZone.UTC, flowOf(day), flowOf(emptyList()), keptThing(flowOf("st-1"), tiers, metrics)).filterNotNull().first()
        assertEquals(12f to corrected.id, today.primaryMean to today.metric.id)
        assertEquals(setOf("st-1"), asked.toSet())
    }
}
