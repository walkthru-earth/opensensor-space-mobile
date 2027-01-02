package space.opensensor.history

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import space.opensensor.archive.ArchiveIndex
import space.opensensor.archive.ArchiveKey
import space.opensensor.archive.ArchiveRecord
import space.opensensor.archive.ArchiveStore
import space.opensensor.archive.PartialMeta
import space.opensensor.archive.PartialWriter
import space.opensensor.data.history.CellTrack
import space.opensensor.data.history.DaySpan
import space.opensensor.data.history.FileTemplates
import space.opensensor.data.history.HistoryRange
import space.opensensor.data.history.HistorySeriesReader
import space.opensensor.data.history.HistoryTiers
import space.opensensor.data.history.LocationSource
import space.opensensor.data.history.MetricCatalog
import space.opensensor.data.history.Resolution
import space.opensensor.data.history.ServedTemplates
import space.opensensor.data.history.TierBucket
import space.opensensor.data.history.TrackRow
import space.opensensor.data.history.UtcColumns
import space.opensensor.data.history.parquet.ByteReader
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics
import space.opensensor.family.air.WhoGuidelines
import space.opensensor.model.BoardTemplate
import space.opensensor.model.BundledCatalog
import space.opensensor.model.Datastream
import space.opensensor.model.ObservedProperty
import space.opensensor.model.Role
import space.opensensor.model.TemplateKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Instant

/** The shared History state over a fake archive, without a device or a platform database. */
class HistoryControllerTest {
    init {
        AirFamily.install()
    }

    private val nowS = 1_790_769_600L // 2026-09-30T12:00Z
    private val todayEndS = 1_790_812_800L // 2026-10-01T00:00Z
    private val lastReadingS = 1_789_909_200L // 2026-09-20T13:00Z
    private val lastDayEndS = 1_789_948_800L // 2026-09-21T00:00Z
    private val day = 86_400L

    private companion object {
        const val NS_PER_S = 1_000_000_000L
        const val CELL = 0x887576970bfffffL
    }

    private class Store : ArchiveStore {
        override suspend fun partialLengths(thing: String): Map<String, Long> = emptyMap()
        override suspend fun openPartial(key: ArchiveKey, meta: PartialMeta): PartialWriter = error("read only")
        override suspend fun discardPartial(key: ArchiveKey) = Unit
        override suspend fun exists(key: ArchiveKey): Boolean = false
        override suspend fun reader(key: ArchiveKey, partial: Boolean): ByteReader = error("no file is read in this test")
        override suspend fun commit(key: ArchiveKey) = Unit
        override suspend fun listFinal(thing: String?): List<ArchiveKey> = emptyList()
    }

    private class Index(records: List<ArchiveRecord>) : ArchiveIndex {
        val rows = MutableStateFlow(records)

        /** How often a collector asked for every record. History asks for narrow flows only. */
        var allObserved = 0
        override fun observeAll(): Flow<List<ArchiveRecord>> = rows.also { allObserved++ }
        override fun observeLatestTimed(): Flow<Map<String, Long?>> = rows.map(ArchiveIndex::latestTimedEnds)
        override fun observeThing(thing: String): Flow<List<ArchiveRecord>> = rows.map { list -> list.filter { it.thing == thing } }
        override suspend fun get(key: ArchiveKey): ArchiveRecord? = rows.value.firstOrNull { it.key == key }
        override suspend fun put(record: ArchiveRecord) {
            rows.value = rows.value.filterNot { it.key == record.key } + record
        }
        override suspend fun remove(key: ArchiveKey) {
            rows.value = rows.value.filterNot { it.key == key }
        }
        override suspend fun unindexed(limit: Int): List<ArchiveRecord> = emptyList()

        // No rows on the timeline, so the Day reader never opens a file.
        override suspend fun timeline(thing: String, fromNs: Long, toNs: Long): List<ArchiveRecord> = emptyList()
        override suspend fun indexedForThing(thing: String): List<ArchiveRecord> = rows.value.filter { it.thing == thing && it.isIndexed }
        override suspend fun things(): List<String> = rows.value.map { it.thing }.distinct()
    }

    private class Tiers(private val metricIds: Set<String>) : HistoryTiers {
        override fun observe(thing: String, metricId: String, tier: Resolution, fromS: Long, toS: Long): Flow<List<TierBucket>> = flowOf(emptyList())
        override fun observeDays(thing: String): Flow<DaySpan> = flowOf(DaySpan(1, 1_789_862_400L, 1_789_862_400L))
        override fun observeMetricsWithData(thing: String): Flow<Set<String>> = flowOf(metricIds)
    }

    private val clock = object : Clock {
        override fun now(): Instant = Instant.fromEpochSeconds(nowS)
    }

    /**
     * A board no bundled template describes, served in the test, with its `opensensor:primary` on its
     * own column. Its dict sorts after every bundled one, so the union lists the bundled primaries first.
     */
    private val soil = BoardTemplate(
        key = TemplateKey("ff".repeat(32), desc = "ee".repeat(32)),
        id = "acme-soil-v1",
        schema = "acme-soil-v1",
        title = null,
        keywords = emptyList(),
        instruments = emptyList(),
        defaultSampleIntervalS = 10.0,
        protoMin = 1,
        primaryDatetime = UtcColumns.EVENT_NS,
        datastreams = listOf(
            Datastream(UtcColumns.EVENT_NS, "int64", Role("auxiliaryInformation")),
            Datastream("soil_temperature_c", "float", Role.PHYSICAL_MEASUREMENT, unit = "Cel"),
            Datastream("soil_moisture_percent", "float", Role.PHYSICAL_MEASUREMENT, unit = "%"),
        ),
        liveKeys = emptyMap(),
        dictionaryHref = null,
        primary = "soil_moisture_percent",
    )

    private fun record(thing: String) = ArchiveRecord(
        thing = thing,
        name = "thing=$thing/year=2026/month=09/day=20/data_1300.parquet",
        bytes = 10,
        crc32 = 1,
        sha256 = "s",
        syncedAtEpochMs = 1,
        sourceDevice = "fake",
        indexedAtEpochMs = 1,
        utcRows = 10,
        firstUtcNs = (lastReadingS - 3_600) * 1_000_000_000L,
        lastUtcNs = lastReadingS * 1_000_000_000L,
    )

    private fun TestScope.controller(
        metricIds: Set<String> = setOf(AirMetrics.AMBIENT_TEMP.id, AirMetrics.HUMIDITY.id),
        index: Index = Index(listOf(record("s1"))),
        current: String = "s1",
        things: List<String> = listOf("s1"),
        trackWindow: ((String, Long, Long) -> Flow<CellTrack>)? = null,
        served: ServedTemplates = ServedTemplates(catalog = MetricCatalog()),
        severalSensors: Boolean = false,
        sensorNames: Flow<Map<String, SensorName>> = flowOf(emptyMap()),
        own: List<String>? = null,
    ): HistoryController {
        val store = Store()
        val tiers = Tiers(metricIds)
        val reader = HistorySeriesReader(store, index, tiers, io = StandardTestDispatcher(testScheduler))
        return HistoryController(
            scope = backgroundScope,
            reader = reader,
            tiers = tiers,
            index = index,
            catalog = served.catalog,
            templates = FileTemplates.over(served),
            currentThing = flowOf(current),
            things = flowOf(things),
            zone = TimeZone.UTC,
            clock = clock,
            tickMs = 3_600_000,
            trackWindow = trackWindow,
            severalSensors = severalSensors,
            sensorNames = sensorNames,
            own = own?.let { flowOf(it) },
        )
    }

    @Test
    fun boardsNameDifferentSensorsAndNeverTheGenerationsOfOne() = runTest {
        val index = Index(listOf(record("s1"), record("s2").copy(dictionarySha256 = soil.key.dict, templateSha256 = soil.key.desc)))
        val one = controller(index = index, things = listOf("s1", "s2"))
        assertNull(one.state.first { !it.initializing }.boards)

        val served = ServedTemplates(catalog = MetricCatalog())
        val several = controller(index = index, things = listOf("s1", "s2"), served = served, severalSensors = true)
        assertEquals(mapOf<String, String?>("s1" to null, "s2" to null), several.state.first { !it.initializing }.boards)
        served.add(soil.copy(title = "Acme Soil with a probe"))
        assertEquals("Acme Soil", several.state.first { it.boards?.get("s2") != null }.boards?.get("s2"), "a template that came after its file")
    }

    @Test
    fun aNewNameOfASensorShowsWhileHistoryIsOpen() = runTest {
        val names = MutableStateFlow(mapOf("s1" to SensorName("OS-787b")))
        val history = controller(index = Index(listOf(record("s1"))), severalSensors = true, sensorNames = names)
        assertEquals("OS-787b", history.state.first { !it.initializing }.sensorNames["s1"]?.name)
        names.value = mapOf("s1" to SensorName("Kitchen"))
        assertEquals("Kitchen", history.state.first { it.sensorNames["s1"]?.name != "OS-787b" }.sensorNames["s1"]?.name)
    }

    @Test
    fun theTrackIsReadForDayAndWeekOnlyAndIsNullWhileItsSpanLoads() = runTest {
        val asked = mutableListOf<Long>()
        // A window's rows arrive only once the test releases it, as a slow index read would.
        val released = MutableStateFlow(emptySet<Long>())
        val c = controller(
            trackWindow = { _, fromNs, _ ->
                asked += fromNs
                released.filter { fromNs in it }.map { CellTrack.of(listOf(TrackRow(fromNs + 60 * NS_PER_S, CELL, LocationSource.GNSS.wire))) }
            },
        )
        val day = c.state.first { !it.initializing && it.toS == lastDayEndS }
        runCurrent()
        assertNull(c.track.value, "nothing until the Day's rows are read")
        released.value = asked.toSet()
        runCurrent()
        val t = assertNotNull(c.track.value)
        assertEquals("s1", t.thing)
        assertEquals(day.window, t.window)

        c.page(-1)
        runCurrent()
        assertNull(c.track.value, "never the track of the span before while the new one loads")

        for (range in listOf(HistoryRange.MONTH, HistoryRange.YEAR)) {
            val before = asked.size
            c.setRange(range)
            runCurrent()
            released.value = asked.toSet()
            runCurrent()
            assertNull(c.track.value, "$range")
            assertEquals(before, asked.size, "$range reads no track")
        }

        c.setRange(HistoryRange.WEEK)
        runCurrent()
        released.value = asked.toSet()
        runCurrent()
        val week = assertNotNull(c.track.value)
        assertEquals(c.state.value.window, week.window)
        assertEquals(HistoryRange.WEEK, c.state.value.range)
    }

    @Test
    fun aTemplateThatComesAfterTheFileBringsItsScaleAtOnce() = runTest {
        val bundled = BundledCatalog.templates.first()
        fun board(digit: String, edit: (Datastream) -> Datastream) = bundled.copy(
            key = TemplateKey(digit.repeat(64), digit.repeat(64)),
            datastreams = bundled.datastreams.map { if (it.name == AirFamily.PM25) edit(it) else it },
        )
        val served = ServedTemplates()
        served.add(board("1") { it.copy(property = ObservedProperty("urn:example:pollen"), scale = null) })
        val late = board("2") { it }
        val union = served.catalog.union.value
        val file = record("s1").copy(dictionarySha256 = late.dict, templateSha256 = late.key.desc)
        val c = controller(metricIds = setOf(AirFamily.PM25), index = Index(listOf(file)), served = served)
        fun scale() = c.state.value.availableMetrics.single { it.id == AirFamily.PM25 }.healthScale?.id
        c.state.first { !it.initializing && it.availableMetrics.isNotEmpty() }
        assertNull(scale())
        served.add(late)
        runCurrent()
        assertEquals(union, served.catalog.union.value, "the union stays equal, so only the templates tell")
        assertEquals(WhoGuidelines.PM25_ID, scale())
    }

    @Test
    fun opensOnTheLastDayWithReadingsAndAMetricThatHasData() = runTest {
        val c = controller()
        val s = c.state.first { !it.initializing && it.toS == lastDayEndS && it.metric == AirMetrics.AMBIENT_TEMP }
        assertEquals("s1", s.thing)
        assertEquals(HistoryRange.DAY, s.range)
        assertEquals(todayEndS, s.nowToS)
        assertTrue(s.canPageForward)
        assertEquals(1, s.files.withTime)
        assertEquals(1, s.days.count)
        assertTrue(AirMetrics.PM25 !in s.availableMetrics)
    }

    @Test
    fun opensOnCorrectedPm25WhenTheArchiveHasIt() = runTest {
        val waveshare = BundledCatalog.templates.single { it.id == "waveshare-sim7670g-telemetry-v8" }
        val file = record("s1").copy(dictionarySha256 = waveshare.dict, templateSha256 = waveshare.key.desc)
        val c = controller(metricIds = setOf(AirMetrics.PM25_CORRECTED.id, AirMetrics.PM25.id, AirMetrics.HUMIDITY.id), index = Index(listOf(file)))
        val s = c.state.first { !it.initializing && it.toS == lastDayEndS }
        assertEquals(AirMetrics.PM25_CORRECTED.id, s.metric.id)
        assertEquals(listOf(AirMetrics.PM25_CORRECTED.id, AirMetrics.PM25.id), s.availableMetrics.take(2).map { it.id })
    }

    @Test
    fun opensOnThePrimaryOfTheThingsServedTemplate() = runTest {
        val served = ServedTemplates(catalog = MetricCatalog()).apply { add(soil) }
        val ids = setOf(AirMetrics.PM25.id, "soil_temperature_c", "soil_moisture_percent")
        val soilFile = record("s1").copy(dictionarySha256 = soil.dict, templateSha256 = soil.key.desc)
        val c = controller(metricIds = ids, index = Index(listOf(soilFile)), served = served)
        val s = c.state.first { !it.initializing && it.toS == lastDayEndS }
        assertEquals("soil_moisture_percent", s.metric.id)
        assertTrue(AirMetrics.PM25 in s.availableMetrics)
        assertTrue(s.availableMetrics.any { it.id == "soil_temperature_c" })
    }

    @Test
    fun thePickerListsTheThingsOwnTemplateFirstInItsOrder() = runTest {
        val served = ServedTemplates(catalog = MetricCatalog()).apply { add(soil) }
        val ids = setOf(AirMetrics.PM25.id, AirMetrics.AMBIENT_TEMP.id, "soil_temperature_c", "soil_moisture_percent")
        val soilFile = record("s1").copy(dictionarySha256 = soil.dict, templateSha256 = soil.key.desc)
        val c = controller(metricIds = ids, index = Index(listOf(soilFile)), served = served)
        val s = c.state.first { !it.initializing && it.toS == lastDayEndS }
        assertEquals(listOf("soil_moisture_percent", "soil_temperature_c"), s.availableMetrics.take(2).map { it.id })
        assertEquals(setOf(AirMetrics.PM25.id, AirMetrics.AMBIENT_TEMP.id), s.availableMetrics.drop(2).map { it.id }.toSet())
    }

    @Test
    fun aPickedMetricStaysWhileTheUnionGrows() = runTest {
        val served = ServedTemplates(catalog = MetricCatalog())
        val c = controller(metricIds = setOf(AirMetrics.AMBIENT_TEMP.id, AirMetrics.HUMIDITY.id, "soil_moisture_percent"), served = served)
        c.state.first { !it.initializing && it.metric == AirMetrics.AMBIENT_TEMP }
        c.setMetric(AirMetrics.HUMIDITY)
        served.add(soil)
        val s = c.state.first { st -> st.availableMetrics.any { it.id == "soil_moisture_percent" } }
        assertEquals(AirMetrics.HUMIDITY, s.metric)
    }

    @Test
    fun aCurrentThingWithoutTimedReadingsOpensOnTheOneWithTheLatestWithoutReadingTheWholeIndex() = runTest {
        val untimed = record("s2").copy(utcRows = 0, firstUtcNs = null, lastUtcNs = null)
        val index = Index(listOf(record("s1"), untimed))
        val c = controller(index = index, current = "s2", things = listOf("s1", "s2"))
        assertEquals("s1", c.state.first { !it.initializing && it.thing != null }.thing)
        // A timed reading for the current thing moves History back to it.
        index.rows.value = listOf(record("s1"), record("s2"))
        assertEquals("s2", c.state.first { it.thing == "s2" }.thing)
        assertEquals(0, index.allObserved)
    }

    @Test
    fun pagingNeverPassesNowAndOpenDayShowsThatDay() = runTest {
        val c = controller()
        c.state.first { !it.initializing && it.toS == lastDayEndS }
        c.page(1)
        assertEquals(lastDayEndS + day, c.state.first { it.toS == lastDayEndS + day }.toS)
        repeat(20) { c.page(1) }
        val atNow = c.state.first { it.toS == todayEndS }
        assertFalse(atNow.canPageForward)

        c.setRange(HistoryRange.MONTH)
        assertEquals(HistoryRange.MONTH, c.state.first { it.range == HistoryRange.MONTH }.range)
        c.openDay(1_789_862_400L) // 2026-09-20T00:00Z
        val opened = c.state.first { it.range == HistoryRange.DAY && it.toS == lastDayEndS }
        assertTrue(opened.canPageForward)
        assertEquals(nowS, c.nowS())
    }

    @Test
    fun backFromADayReturnsToTheMonthItWasOpenedFrom() = runTest {
        val c = controller()
        c.state.first { !it.initializing && it.toS == lastDayEndS }
        assertFalse(c.back(), "a page that opened on a day closes")
        c.setRange(HistoryRange.MONTH)
        val month = c.state.first { it.range == HistoryRange.MONTH }.toS
        c.openDay(1_789_862_400L)
        c.state.first { it.range == HistoryRange.DAY }
        assertEquals(HistoryRange.MONTH, c.openedFrom.first { it != null })
        assertTrue(c.back())
        assertEquals(month, c.state.first { it.range == HistoryRange.MONTH }.toS)
        assertFalse(c.back(), "once")

        c.openDay(1_789_862_400L)
        c.setRange(HistoryRange.WEEK)
        assertFalse(c.back(), "a range the person picked is a new start")
    }

    @Test
    fun theLatestReadingsAreOneTapAwayFromAnEmptyDay() = runTest {
        val c = controller()
        c.state.first { !it.initializing && it.toS == lastDayEndS }
        c.showNow()
        c.state.first { it.toS == todayEndS }
        c.showLatest()
        assertEquals(lastDayEndS, c.state.first { it.toS == lastDayEndS }.toS)
    }

    @Test
    fun thePageOfASensorOffersTheOthersAndOpensOnItsOwn() = runTest {
        val index = Index(listOf(record("s2"), record("s3")))
        val things = withOtherSensors(flowOf(listOf("s0", "s1")), index).first()
        assertEquals(listOf("s1", "s0"), things.take(2), "the sensor of the page comes first, its newest identity before the one of before")
        assertEquals(setOf("s2", "s3"), things.drop(2).toSet())

        val c = controller(index = index, things = things, severalSensors = true, own = listOf("s0", "s1"))
        assertEquals("s1", c.state.first { it.things.size == 4 }.thing, "it has no readings yet, and another sensor never stands in")
        c.selectThing("s2")
        assertEquals("s2", c.state.first { it.thing == "s2" }.thing)
        c.selectThing(null)
        assertEquals("s1", c.state.first { it.thing == "s1" }.thing)
    }

    @Test
    fun aTapOnAnotherSensorKeepsTheDayOnTheScreen() = runTest {
        val older = record("s2").copy(firstUtcNs = (lastReadingS - 30 * day) * NS_PER_S, lastUtcNs = (lastReadingS - 29 * day) * NS_PER_S)
        val c = controller(index = Index(listOf(record("s1"), older)), things = listOf("s1", "s2"), severalSensors = true, own = listOf("s1"))
        c.state.first { !it.initializing && it.toS == lastDayEndS }
        c.page(1)
        c.state.first { it.toS == lastDayEndS + day }
        c.selectThing("s2")
        c.state.first { !it.initializing && it.thing == "s2" }
        runCurrent()
        assertEquals(lastDayEndS + day, c.state.value.toS, "did the other one see it too?")
        c.showLatest()
        assertEquals(lastDayEndS - 29 * day, c.state.first { it.toS < lastDayEndS }.toS, "one tap away")
        c.selectThing("s1")
        c.state.first { !it.initializing && it.thing == "s1" }
        runCurrent()
        assertEquals(lastDayEndS - 29 * day, c.state.value.toS, "also on the way back")
    }

    @Test
    fun theChipsOfNamedSensorsReadNoFileList() = runTest {
        val named = record("s2").copy(dictionarySha256 = soil.key.dict, templateSha256 = soil.key.desc)
        val index = Index(listOf(record("s1"), named, named.copy(thing = "s3"), record("s4").copy(utcRows = 0, firstUtcNs = null, lastUtcNs = null)))
        val served = ServedTemplates(catalog = MetricCatalog()).apply { add(soil.copy(title = "Acme Soil with a probe")) }
        val things = withOtherSensors(flowOf(listOf("s1")), index)
        assertEquals(listOf("s1", "s2", "s3"), things.first(), "one without a time has no chip")
        val names = mapOf("s1" to SensorName("Kitchen"), "s2" to SensorName("Balcony"))
        val c = controller(index = index, things = things.first(), served = served, severalSensors = true, sensorNames = flowOf(names), own = listOf("s1"))
        val s = c.state.first { !it.initializing && it.boards?.get("s3") != null }
        assertEquals(mapOf("s1" to null, "s2" to null, "s3" to "Acme Soil"), s.boards)
        assertEquals(0, index.allObserved)
    }

    @Test
    fun earlierStopsAtTheFirstArchivedDayAndShowNowReturnsToToday() = runTest {
        val c = controller()
        // The tiers hold one day, 2026-09-20, the day History opens on.
        val first = c.state.first { !it.initializing && it.toS == lastDayEndS && it.days.count == 1 }
        assertFalse(first.canPageBack)
        c.page(1)
        assertTrue(c.state.first { it.toS == lastDayEndS + day }.canPageBack)

        c.showNow()
        val now = c.state.first { it.toS == todayEndS }
        assertFalse(now.canPageForward)
        assertTrue(now.canPageBack)
        // A Year that already reaches back past the first day cannot page earlier.
        c.setRange(HistoryRange.YEAR)
        assertFalse(c.state.first { it.range == HistoryRange.YEAR }.canPageBack)
    }
}
