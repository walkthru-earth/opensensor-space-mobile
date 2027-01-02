package space.opensensor.discover

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import space.opensensor.data.history.CellTrack
import space.opensensor.data.history.LatestReading
import space.opensensor.data.history.TrackRow
import space.opensensor.data.history.parquet.ParquetFile
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics
import space.opensensor.family.air.WhoStep
import space.opensensor.map.CameraRest
import space.opensensor.net.BodyLimit
import space.opensensor.net.HttpRangeEngine
import space.opensensor.net.HttpRangeResponse
import space.opensensor.net.HttpTransportException
import space.opensensor.publicfeed.CellRow
import space.opensensor.publicfeed.CellStat
import space.opensensor.publicfeed.CellsFileInfo
import space.opensensor.publicfeed.CellsTable
import space.opensensor.publicfeed.DiscoverCollection
import space.opensensor.publicfeed.FeedPartition
import space.opensensor.publicfeed.FeedProperty
import space.opensensor.publicfeed.FeedSnapshot
import space.opensensor.publicfeed.FeedWindow
import space.opensensor.publicfeed.GeoBounds
import space.opensensor.publicfeed.H3Grid
import space.opensensor.publicfeed.H3Index
import space.opensensor.publicfeed.LatLng
import space.opensensor.publicfeed.OpenAqAggregatesFeed
import space.opensensor.publicfeed.PublicFeed
import space.opensensor.publicfeed.ViewportCover
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DiscoverControllerTest {
    init {
        AirFamily.install()
    }

    private val cellA = 0x85283473fffffffL
    private val cellB = 0x8528347bfffffffL

    // A real feed describes its PM2.5 with a scale, here the WHO one the app ships.
    private val pm25 = DiscoverCollection.BUNDLED.describe(listOf(FeedProperty("pm25", "PM2.5", "µg/m³", "Air"))).single()

    /** pm25 per window. A is 10, 30 and 80 (7 days, 24 hours, last hour). B is 5 in every window. */
    private fun value(cell: Long, window: FeedWindow): Double = when {
        cell == cellB -> 5.0
        window == FeedWindow.WEEK -> 10.0
        window == FeedWindow.DAY -> 30.0
        else -> 80.0
    }

    private inner class FakeFeed(
        override val windows: List<FeedWindow> = FeedWindow.entries,
        /** What [latest] answers. A newer one is a new day published while the screen is open. */
        var partition: FeedPartition = FeedPartition("2026-10-12", 10),
        override val isDaily: Boolean = false,
        private val updatedMs: Long = 1_000L,
        /** When set, PM2.5 is dated by its own older day, as a folded daily cell does. */
        private val pmUpdatedMs: Long? = null,
        override val foldsSharedSensors: Boolean = false,
    ) : PublicFeed {
        override val available = true

        /** The partitions this feed has files for, each with what it adds to every [value]. */
        val published = mutableMapOf(partition to 0.0)
        val calls = mutableListOf<Pair<FeedWindow, List<LongRange>?>>()

        /** True makes [latest] throw, like a manifest that cannot be read. */
        var latestFails = false

        /** Holds the next [latest] calls, a slow manifest. */
        var latestGate: CompletableDeferred<Unit>? = null

        /** True makes every viewport read throw. */
        var viewportFails = false

        /** Holds the single-cell reads of one cell, the window reads of a selection. */
        val gates = mutableMapOf<Long, CompletableDeferred<Unit>>()

        /** Holds the next viewport reads, the ones that are not for a single cell. Never a single-cell read. */
        var viewportGate: CompletableDeferred<Unit>? = null

        /** How many more times a single-cell read throws before it succeeds. */
        val failures = mutableMapOf<Pair<Long, FeedWindow>, Int>()

        override suspend fun latest(): FeedPartition {
            latestGate?.await()
            if (latestFails) throw IllegalStateException("manifest failed")
            return partition
        }

        /** When set, [snapshot] answers a kept index read at this time, as a feed offline does. */
        var cachedAt: Long? = null

        /** How many times the index was asked for. */
        var snapshots = 0

        /** True answers an index that names no partition, a feed with nothing published. */
        var nothingPublished = false

        /** True answers every viewport read with no rows. */
        var noCells = false

        override suspend fun snapshot(): FeedSnapshot {
            snapshots++
            val partition = latest()
            return FeedSnapshot(partition.takeUnless { nothingPublished }, cachedAt)
        }

        /** When set, the only resolution this feed lists, so every zoom snaps to it. */
        var listedRes: Int? = null

        /** The resolution of every [cells] read. */
        val resolutions = mutableListOf<Int>()

        override suspend fun resolutionFor(res: Int): Int = listedRes ?: res

        override suspend fun cells(partition: FeedPartition, window: FeedWindow, res: Int, ranges: List<LongRange>?): CellsTable {
            calls += window to ranges
            resolutions += res
            // Another feed's partition names files this feed does not have.
            val offset = published[partition] ?: throw IllegalStateException("no file for $partition")
            val single = ranges?.singleOrNull()?.takeIf { it.first == it.last }?.first
            if (single != null) {
                gates[single]?.await()
                val left = failures[single to window] ?: 0
                if (left > 0) {
                    failures[single to window] = left - 1
                    throw IllegalStateException("read failed")
                }
            } else {
                viewportGate?.await()
                if (viewportFails) throw IllegalStateException("viewport failed")
            }
            val rows = listOf(cellA, cellB)
                .filter { c -> !noCells && (ranges == null || ranges.any { c in it }) }
                .map { c -> CellRow(c, devices = 3, updatedEpochMs = updatedMs, stats = mapOf("pm25" to CellStat(3, value(c, window) + offset, null, null)), updatedByProperty = pmUpdatedMs?.let { mapOf("pm25" to it) }.orEmpty()) }
            return CellsTable(CellsFileInfo(window = null, h3Res = res, properties = listOf(pm25)), rows, 1, 1)
        }
    }

    /** Every viewport covers A and B. Outlines are a small triangle, enough for the GeoJSON. */
    private object FakeGrid : H3Grid {
        override fun latLngToCell(lat: Double, lng: Double, res: Int) = 0x85283473fffffffL
        override fun cellToLatLng(cell: Long) = LatLng(37.0, -122.0)
        override fun cellToBoundary(cell: Long) = listOf(LatLng(37.0, -122.0), LatLng(37.1, -122.0), LatLng(37.0, -122.1))
        override fun polygonToCells(ring: List<LatLng>, res: Int) = listOf(0x85283473fffffffL, 0x8528347bfffffffL)
    }

    private class MemoryPrefs : DiscoverPrefs {
        var saved = DiscoverSaved(firstRunDone = true)
        override suspend fun load() = saved
        override suspend fun save(saved: DiscoverSaved) {
            this.saved = saved
        }
    }

    /**
     * The controller runs in backgroundScope, which advanceUntilIdle does not drive. Past the 400 ms
     * camera rest, then everything due now.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun TestScope.settle() {
        advanceTimeBy(1_000)
        runCurrent()
    }

    /** Past every retry of a failed window read, 1 s then 2 s. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun TestScope.retriesDone() {
        advanceTimeBy(5_000)
        runCurrent()
    }

    private fun TestScope.controller(
        feed: PublicFeed,
        /** What the host reported before the camera rested. Null, nothing yet. */
        publicSensors: Boolean? = true,
        turnedOn: () -> Unit = {},
        prefs: MemoryPrefs = MemoryPrefs(),
        io: CoroutineDispatcher = StandardTestDispatcher(testScheduler),
        nowMs: Long = 1_000L,
        grid: H3Grid = FakeGrid,
        countryAt: suspend (LatLng) -> String? = { null },
    ): DiscoverController {
        val c = DiscoverController(
            backgroundScope,
            feed,
            grid,
            prefs,
            "UTC",
            now = { nowMs },
            io = io,
            savePublicSensorsOn = { turnedOn() },
            countryAt = countryAt,
        )
        if (publicSensors != null) c.onPublicSensors(publicSensors)
        // Zoom 6.25 reads resolution 5, the resolution of both test cells.
        c.onCamera(CameraRest(GeoBounds(-122.01, 36.99, -121.99, 37.01), zoom = 6.25, lat = 37.0, lng = -122.0))
        settle()
        return c
    }

    @Test
    fun selectingACellReadsItsOtherTwoWindowsForThatCellOnly() = runTest {
        val feed = FakeFeed()
        val c = controller(feed)
        feed.calls.clear()
        c.selectCell(H3Index.toHex(cellA))
        settle()
        assertEquals(setOf(FeedWindow.WEEK, FeedWindow.LAST_HOUR), feed.calls.map { it.first }.toSet())
        assertTrue(feed.calls.all { it.second == listOf(cellA..cellA) })
        val windows = c.state.value.selectedWindows
        assertEquals(setOf(FeedWindow.WEEK, FeedWindow.DAY, FeedWindow.LAST_HOUR), windows.keys)
        assertTrue(windows.values.all { it?.h3 == cellA })
        val summary = c.state.value.selectedSummary(pm25)!!
        assertEquals(listOf(WhoStep.GUIDELINE, WhoStep.IT3, WhoStep.ABOVE_IT1), summary.blocks.map { it.step })
        assertEquals(30.0, summary.value)
    }

    @Test
    fun aZoomTheFeedHasNoFileForReadsTheNearestListedResolution() = runTest {
        val feed = FakeFeed().apply { listedRes = 5 }
        val c = controller(feed)
        feed.resolutions.clear()
        // Zoom 9 asks for resolution 7, which this feed does not list.
        c.onCamera(CameraRest(GeoBounds(-122.01, 36.99, -121.99, 37.01), zoom = 9.0, lat = 37.0, lng = -122.0))
        settle()
        assertEquals(7, ViewportCover.resolutionForZoom(9.0))
        assertEquals(5, c.state.value.res)
        assertEquals(listOf(5), feed.resolutions.distinct())
        assertEquals(setOf(cellA, cellB), c.state.value.rows.map { it.h3 }.toSet())
    }

    @Test
    fun aSlowReadForAnEarlierCellNeverLandsOnTheNewOne() = runTest {
        val feed = FakeFeed()
        val c = controller(feed)
        val slow = CompletableDeferred<Unit>()
        feed.gates[cellA] = slow
        c.selectCell(H3Index.toHex(cellA))
        settle()
        c.selectCell(H3Index.toHex(cellB))
        settle()
        slow.complete(Unit)
        settle()
        val windows = c.state.value.selectedWindows
        assertEquals(cellB, c.state.value.selected?.h3)
        assertEquals(3, windows.size)
        assertTrue(windows.values.all { it?.h3 == cellB }, "stale rows $windows")
    }

    @Test
    fun clearingTheSelectionClearsTheWindows() = runTest {
        val c = controller(FakeFeed())
        c.selectCell(H3Index.toHex(cellA))
        settle()
        c.selectCell(null)
        settle()
        assertTrue(c.state.value.selectedWindows.isEmpty())
        assertNull(c.state.value.selectedSummary(pm25))
    }

    @Test
    fun changingTheWindowRereadsTheOthersForTheSelectedCell() = runTest {
        val feed = FakeFeed()
        val c = controller(feed)
        c.selectCell(H3Index.toHex(cellA))
        settle()
        feed.calls.clear()
        c.selectWindow(FeedWindow.LAST_HOUR)
        settle()
        val cellReads = feed.calls.filter { it.second == listOf(cellA..cellA) }.map { it.first }.toSet()
        assertEquals(setOf(FeedWindow.WEEK, FeedWindow.DAY), cellReads)
        assertEquals(3, c.state.value.selectedWindows.size)
        assertEquals(30.0, c.state.value.selectedSummary(pm25)?.value)
    }

    @Test
    fun aCellTappedBeforeTheNewWindowLoadsNeverShowsTheOldWindowsValue() = runTest {
        val c = controller(FakeFeed())
        c.selectWindow(FeedWindow.WEEK)
        // The rows on screen are still the 24 hour ones, now filed under the 7 day window.
        c.selectCell(H3Index.toHex(cellA))
        assertTrue(c.state.value.selectedWindows.isEmpty())
        assertNull(c.state.value.selectedSummary(pm25)?.value)
        settle()
        assertEquals(30.0, c.state.value.selectedSummary(pm25)?.value)
        assertEquals(10.0, c.state.value.selectedWindows[FeedWindow.WEEK]?.mean("pm25"))
        assertEquals(3, c.state.value.selectedWindows.size)
    }

    @Test
    fun aPanAtTheSameCellWindowAndResolutionDoesNotRereadTheWindows() = runTest {
        val feed = FakeFeed()
        val c = controller(feed)
        c.selectCell(H3Index.toHex(cellA))
        settle()
        feed.calls.clear()
        c.onCamera(CameraRest(GeoBounds(-122.02, 36.98, -121.98, 37.02), zoom = 6.25, lat = 37.0, lng = -122.0))
        settle()
        assertTrue(feed.calls.isNotEmpty(), "the pan reads the viewport")
        assertTrue(feed.calls.none { it.second == listOf(cellA..cellA) }, "reread ${feed.calls}")
        assertEquals(3, c.state.value.selectedWindows.size)
        assertEquals(30.0, c.state.value.selectedSummary(pm25)?.value)
    }

    @Test
    fun aTapMadeDuringTheViewportReadIsNotRevertedWhenItLands() = runTest {
        val feed = FakeFeed()
        val c = controller(feed)
        val gate = CompletableDeferred<Unit>()
        feed.viewportGate = gate
        c.onCamera(CameraRest(GeoBounds(-122.02, 36.98, -121.98, 37.02), zoom = 6.25, lat = 37.0, lng = -122.0))
        settle()
        c.selectCell(H3Index.toHex(cellA))
        gate.complete(Unit)
        settle()
        assertEquals(cellA, c.state.value.selected?.h3)
    }

    @Test
    fun aWindowReadThatFailsEveryRetryLeavesItsKeyOutAndThePanReadsItAgain() = runTest {
        val feed = FakeFeed()
        val c = controller(feed)
        feed.failures[cellA to FeedWindow.WEEK] = 3
        c.selectCell(H3Index.toHex(cellA))
        retriesDone()
        // A failed read is not "read, no value". Its key stays out, so the sheet does not say n/a.
        assertEquals(setOf(FeedWindow.DAY, FeedWindow.LAST_HOUR), c.state.value.selectedWindows.keys)
        assertEquals(setOf(FeedWindow.WEEK), c.state.value.failedWindows)
        assertEquals(3, feed.calls.count { it.first == FeedWindow.WEEK && it.second == listOf(cellA..cellA) })
        feed.calls.clear()
        c.onCamera(CameraRest(GeoBounds(-122.02, 36.98, -121.98, 37.02), zoom = 6.25, lat = 37.0, lng = -122.0))
        settle()
        assertEquals(listOf(FeedWindow.WEEK), feed.calls.filter { it.second == listOf(cellA..cellA) }.map { it.first })
        assertEquals(10.0, c.state.value.selectedWindows[FeedWindow.WEEK]?.mean("pm25"))
        assertEquals(3, c.state.value.selectedWindows.size)
        assertTrue(c.state.value.failedWindows.isEmpty())
    }

    /** The map on the last hour, so the 24 hour row of a selected cell comes from its own read. */
    private fun TestScope.onTheLastHour(feed: FakeFeed): DiscoverController {
        val c = controller(feed)
        c.selectWindow(FeedWindow.LAST_HOUR)
        settle()
        return c
    }

    @Test
    fun aDayReadThatFailsEveryRetryEndsFailedNeverNotMeasured() = runTest {
        val feed = FakeFeed()
        val c = onTheLastHour(feed)
        feed.failures[cellA to FeedWindow.DAY] = 3
        c.selectCell(H3Index.toHex(cellA))
        settle()
        assertEquals(SimpleHeadline.LOADING, c.state.value.simpleHeadline(), "still retrying")
        retriesDone()
        assertEquals(3, feed.calls.count { it.first == FeedWindow.DAY && it.second == listOf(cellA..cellA) })
        assertEquals(setOf(FeedWindow.DAY), c.state.value.failedWindows)
        assertEquals(SimpleHeadline.FAILED, c.state.value.simpleHeadline())
    }

    @Test
    fun aDayReadThatFailsOnceLandsAfterTheRetry() = runTest {
        val feed = FakeFeed()
        val c = onTheLastHour(feed)
        feed.failures[cellA to FeedWindow.DAY] = 1
        c.selectCell(H3Index.toHex(cellA))
        retriesDone()
        assertEquals(2, feed.calls.count { it.first == FeedWindow.DAY && it.second == listOf(cellA..cellA) })
        assertTrue(c.state.value.failedWindows.isEmpty())
        assertEquals(SimpleHeadline.SHOWN, c.state.value.simpleHeadline())
        assertEquals(30.0, c.state.value.selectedSummary(pm25)?.value)
    }

    @Test
    fun retryFromTheSheetReadsTheFailedWindowAgain() = runTest {
        val feed = FakeFeed()
        val c = onTheLastHour(feed)
        feed.failures[cellA to FeedWindow.DAY] = 3
        c.selectCell(H3Index.toHex(cellA))
        retriesDone()
        assertEquals(SimpleHeadline.FAILED, c.state.value.simpleHeadline())
        feed.calls.clear()
        c.retryWindows()
        assertEquals(SimpleHeadline.LOADING, c.state.value.simpleHeadline(), "a retry shows loading again")
        settle()
        assertEquals(listOf(FeedWindow.DAY), feed.calls.filter { it.second == listOf(cellA..cellA) }.map { it.first })
        assertTrue(c.state.value.failedWindows.isEmpty())
        assertEquals(30.0, c.state.value.selectedSummary(pm25)?.value)
    }

    @Test
    fun aNewSelectionClearsTheFailedWindows() = runTest {
        val feed = FakeFeed()
        val c = onTheLastHour(feed)
        feed.failures[cellA to FeedWindow.DAY] = 3
        c.selectCell(H3Index.toHex(cellA))
        retriesDone()
        c.selectCell(H3Index.toHex(cellB))
        assertTrue(c.state.value.failedWindows.isEmpty())
    }

    @Test
    fun aCancelledWindowReadStopsInsteadOfReadingTheNextWindow() = runTest {
        val feed = FakeFeed()
        val c = controller(feed)
        feed.gates[cellA] = CompletableDeferred()
        c.selectCell(H3Index.toHex(cellA))
        settle()
        assertEquals(1, feed.calls.count { it.second == listOf(cellA..cellA) })
        // Selecting B cancels A's reads. The cancelled read must not go on to A's next window.
        c.selectCell(H3Index.toHex(cellB))
        settle()
        assertEquals(1, feed.calls.count { it.second == listOf(cellA..cellA) }, "reads ${feed.calls}")
        assertEquals(cellB, c.state.value.selected?.h3)
        assertEquals(3, c.state.value.selectedWindows.size)
    }

    private fun liveFeed() = FakeFeed(windows = listOf(FeedWindow.DAY, FeedWindow.WEEK), partition = FeedPartition("2026-10-08", 0))

    @Test
    fun aPanAfterAFailedWindowKeepsItFailedUntilTheRereadLands() = runTest {
        val feed = FakeFeed()
        val c = onTheLastHour(feed)
        feed.failures[cellA to FeedWindow.DAY] = 3
        c.selectCell(H3Index.toHex(cellA))
        retriesDone()
        assertEquals(SimpleHeadline.FAILED, c.state.value.simpleHeadline())
        feed.failures[cellA to FeedWindow.DAY] = 1
        c.onCamera(CameraRest(GeoBounds(-122.02, 36.98, -121.98, 37.02), zoom = 6.25, lat = 37.0, lng = -122.0))
        settle()
        // The pan rereads the failed window, and the sheet does not flip back to loading meanwhile.
        assertEquals(SimpleHeadline.FAILED, c.state.value.simpleHeadline())
        assertEquals(setOf(FeedWindow.DAY), c.state.value.failedWindows)
        retriesDone()
        assertEquals(SimpleHeadline.SHOWN, c.state.value.simpleHeadline())
        assertTrue(c.state.value.failedWindows.isEmpty())
    }

    @Test
    fun aWindowChangeClearsTheFailedWindows() = runTest {
        val feed = FakeFeed()
        val c = onTheLastHour(feed)
        feed.failures[cellA to FeedWindow.DAY] = 3
        c.selectCell(H3Index.toHex(cellA))
        retriesDone()
        assertEquals(setOf(FeedWindow.DAY), c.state.value.failedWindows)
        c.selectWindow(FeedWindow.WEEK)
        assertTrue(c.state.value.failedWindows.isEmpty())
    }

    @Test
    fun retryWithNothingMissingReadsNothing() = runTest {
        val feed = FakeFeed()
        val c = controller(feed)
        c.selectCell(H3Index.toHex(cellA))
        settle()
        feed.calls.clear()
        c.retryWindows()
        settle()
        assertTrue(feed.calls.isEmpty())
        assertEquals(3, c.state.value.selectedWindows.size)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun theDayWindowIsReadFirstSoAFailingWindowNeverDelaysIt() = runTest {
        val feed = FakeFeed()
        val c = controller(feed)
        c.selectWindow(FeedWindow.WEEK)
        settle()
        feed.failures[cellA to FeedWindow.LAST_HOUR] = 3
        c.selectCell(H3Index.toHex(cellA))
        runCurrent()
        assertTrue(FeedWindow.DAY in c.state.value.selectedWindows, "the 24 hours lands before the last hour retries")
        assertEquals(SimpleHeadline.SHOWN, c.state.value.simpleHeadline())
    }

    /** Real on the 7 day map with cell A selected, every window read, on 8 Oct. */
    private fun TestScope.realWeekWithCellA(live: FakeFeed): DiscoverController {
        val c = controller(live)
        c.selectWindow(FeedWindow.WEEK)
        settle()
        c.selectCell(H3Index.toHex(cellA))
        settle()
        assertEquals(30.0, c.state.value.selectedSummary(pm25)?.value)
        return c
    }

    /** [next] is published, every value 50 higher, and the camera rests again. 9 Oct by default. */
    private fun TestScope.nextDayAndPan(c: DiscoverController, live: FakeFeed, next: FeedPartition = FeedPartition("2026-10-09", 0)) {
        live.partition = next
        live.published[next] = 50.0
        pan(c)
        settle()
    }

    /** A camera rest equal to the last one reads nothing, so a second pan needs its own [zoom]. */
    private fun pan(c: DiscoverController, zoom: Double = 6.25) {
        c.onCamera(CameraRest(GeoBounds(-122.02, 36.98, -121.98, 37.02), zoom = zoom, lat = 37.0, lng = -122.0))
    }

    @Test
    fun aNewPartitionRereadsEverySelectedWindow() = runTest {
        // The map and its date move to 9 Oct, so the 24 hour headline must too (#108).
        val live = liveFeed()
        val c = realWeekWithCellA(live)
        nextDayAndPan(c, live)
        val s = c.state.value
        assertEquals(LocalDate(2026, 10, 9), s.dataDate)
        assertEquals(60.0, s.selectedWindows[FeedWindow.WEEK]?.mean("pm25"))
        assertEquals(80.0, s.selectedWindows[FeedWindow.DAY]?.mean("pm25"))
        assertEquals(80.0, s.selectedSummary(pm25)?.value)
    }

    @Test
    fun aNewHourOfTheSameDayRereadsEverySelectedWindow() = runTest {
        // Keying on the date alone would keep the old values.
        val live = liveFeed()
        val c = realWeekWithCellA(live)
        nextDayAndPan(c, live, FeedPartition("2026-10-08", 1))
        assertEquals(80.0, c.state.value.selectedWindows[FeedWindow.DAY]?.mean("pm25"))
        assertEquals(60.0, c.state.value.selectedWindows[FeedWindow.WEEK]?.mean("pm25"))
    }

    @Test
    fun aRepublishOfTheSameDayRereadsEverySelectedWindow() = runTest {
        // A new manifest generation replaces the files under the same date and hour.
        val live = liveFeed()
        val c = realWeekWithCellA(live)
        nextDayAndPan(c, live, FeedPartition("2026-10-08", 0, generation = "g2"))
        assertEquals(80.0, c.state.value.selectedWindows[FeedWindow.DAY]?.mean("pm25"))
        assertEquals(60.0, c.state.value.selectedWindows[FeedWindow.WEEK]?.mean("pm25"))
    }

    @Test
    fun aWindowResultOfTheOldPartitionIsDroppedWhileTheNewViewportLoads() = runTest {
        // 9 Oct is asked for, its viewport read is held, and the 8 Oct window read lands meanwhile.
        oldWindowResultIsDropped(FeedPartition("2026-10-09", 0))
    }

    @Test
    fun aWindowResultOfTheOldGenerationIsDroppedWhileTheRepublishLoads() = runTest {
        // Only the generation changes. A guard on the date and hour alone would let the old value land.
        oldWindowResultIsDropped(FeedPartition("2026-10-08", 0, generation = "g2"))
    }

    /**
     * The 24 hour read of cell A on 8 Oct is held, then [next] is published and its viewport read held.
     * The old read lands meanwhile. Its job is not cancelled yet, so only the result guard keeps it out.
     */
    private fun TestScope.oldWindowResultIsDropped(next: FeedPartition) {
        val live = liveFeed()
        val c = controller(live)
        c.selectWindow(FeedWindow.WEEK)
        settle()
        val slow = CompletableDeferred<Unit>()
        live.gates[cellA] = slow
        c.selectCell(H3Index.toHex(cellA))
        settle()
        val viewport = CompletableDeferred<Unit>()
        live.viewportGate = viewport
        live.partition = next
        live.published[next] = 50.0
        pan(c)
        settle()
        slow.complete(Unit)
        settle()
        assertNull(c.state.value.selectedWindows[FeedWindow.DAY], "an old value landed after $next was chosen")
        viewport.complete(Unit)
        settle()
        assertEquals(80.0, c.state.value.selectedWindows[FeedWindow.DAY]?.mean("pm25"))
    }

    @Test
    fun theMapJudgesStaleOnTheShownPropertysOwnDate() = runTest {
        // The cell has something from 8 Oct, but its PM2.5 is from 5 Oct (#109).
        val endOf = { d: Int -> LocalDate(2026, 10, d + 1).toEpochDays() * 86_400_000L }
        val live = FakeFeed(
            windows = listOf(FeedWindow.DAY, FeedWindow.WEEK),
            partition = FeedPartition("2026-10-08", 0),
            isDaily = true,
            updatedMs = endOf(8),
            pmUpdatedMs = endOf(5),
        )
        val c = controller(live, nowMs = endOf(8))
        val json = c.state.value.geoJson
        assertTrue("\"stale\":true" in json, json)
        assertFalse("\"stale\":false" in json, json)
    }

    @Test
    fun aSlowReadOfTheOldPartitionNeverLandsOverTheNewOne() = runTest {
        val live = liveFeed()
        val c = controller(live)
        c.selectWindow(FeedWindow.WEEK)
        settle()
        // The 24 hours of 8 Oct is held until 9 Oct is on screen.
        val slow = CompletableDeferred<Unit>()
        live.gates[cellA] = slow
        c.selectCell(H3Index.toHex(cellA))
        settle()
        nextDayAndPan(c, live)
        slow.complete(Unit)
        settle()
        assertEquals(80.0, c.state.value.selectedWindows[FeedWindow.DAY]?.mean("pm25"))
        assertEquals(60.0, c.state.value.selectedWindows[FeedWindow.WEEK]?.mean("pm25"))
    }

    @Test
    fun aRecreatedMapResumesAtTheLastCameraInsteadOfFittingTheRegionAgain() = runTest {
        val c = controller(FakeFeed())
        // First launch, no saved camera, so the map fits the time zone region once.
        assertTrue(c.state.value.start is StartView.Region)
        // After the camera rests, a map built again (a rotation) starts where the camera was.
        assertEquals(StartView.Camera(SavedCamera(37.0, -122.0, 6.25)), c.resumeStart())
    }

    @Test
    fun aCameraIsNotSavedWhileTheFirstFitIsPending() = runTest {
        val feed = FakeFeed()
        val prefs = MemoryPrefs()
        val c = DiscoverController(backgroundScope, feed, FakeGrid, prefs, "UTC", now = { 1_000L }, io = StandardTestDispatcher(testScheduler), countryAt = { null })
        c.onPublicSensors(true)
        val skipped = CameraRest(GeoBounds(-122.01, 36.99, -121.99, 37.01), zoom = 6.25, lat = 37.0, lng = -122.0, fitPending = true)
        c.onCamera(skipped)
        settle()
        assertTrue(feed.calls.isNotEmpty(), "the view is still read")
        c.selectWindow(FeedWindow.WEEK)
        settle()
        // A map built again after a rotation, and the next launch, still open on the region to fit.
        assertTrue(c.resumeStart() is StartView.Region)
        assertNull(prefs.saved.camera)
        // The fit ran or the person moved the map, so the view is one to come back to.
        c.onCamera(skipped.copy(fitPending = false))
        settle()
        assertEquals(StartView.Camera(SavedCamera(37.0, -122.0, 6.25)), c.resumeStart())
        assertEquals(SavedCamera(37.0, -122.0, 6.25), prefs.saved.camera)
    }

    @Test
    fun aRotationInsideTheSaveDelayComesBackToTheView() = runTest {
        val c = DiscoverController(backgroundScope, FakeFeed(), FakeGrid, MemoryPrefs(), "UTC", now = { 1_000L }, io = StandardTestDispatcher(testScheduler), countryAt = { null })
        c.onPublicSensors(true)
        settle()
        val early = CameraRest(GeoBounds(-122.01, 36.99, -121.99, 37.01), zoom = 3.0, lat = 36.0, lng = -121.0, fitPending = true)
        c.onCamera(early)
        assertTrue(c.resumeStart() is StartView.Region, "the view before the fit is not kept")
        // The map is built again at once, long before the 400 ms are over.
        c.onCamera(early.copy(zoom = 6.25, lat = 37.0, lng = -122.0, fitPending = false))
        assertEquals(StartView.Camera(SavedCamera(37.0, -122.0, 6.25)), c.resumeStart())
        // The person's own pan right after the fit wins over it.
        c.onCamera(early.copy(zoom = 9.0, lat = 38.0, lng = -120.0, fitPending = false))
        assertEquals(StartView.Camera(SavedCamera(38.0, -120.0, 9.0)), c.resumeStart())
    }

    @Test
    fun aRealDailyCellIsJudgedAgainstThePartitionDateNotTheClock() = runTest {
        // Rows that ran to 8 Oct end at midnight UTC on 9 Oct. The phone reads them 98 hours later.
        val endOfDay = LocalDate(2026, 10, 9).toEpochDays() * 86_400_000L
        val live = FakeFeed(
            windows = listOf(FeedWindow.DAY, FeedWindow.WEEK),
            partition = FeedPartition("2026-10-08", 0),
            isDaily = true,
            updatedMs = endOfDay,
        )
        val c = controller(live, nowMs = endOfDay + 98 * 3_600_000L)
        val s = c.state.value
        assertTrue(s.daily)
        assertEquals(LocalDate(2026, 10, 8), s.dataDate)
        assertTrue(s.rows.isNotEmpty())
        assertTrue("\"stale\":false" in s.geoJson, s.geoJson)
        assertFalse("\"stale\":true" in s.geoJson, s.geoJson)
    }

    /** Every request this feed got, its index and its cells files. */
    private fun FakeFeed.requests() = snapshots + calls.size

    /** No reading, colour, date or label of the feed is left on screen. */
    private fun assertNothingPublic(s: DiscoverUiState) {
        assertTrue(s.rows.isEmpty() && s.dictionary.isEmpty() && s.ranked.isEmpty() && s.chips.isEmpty())
        assertTrue(s.selectedWindows.isEmpty() && s.failedWindows.isEmpty())
        assertEquals(DiscoverUiState.EMPTY_GEOJSON, s.geoJson)
        assertNull(s.property)
        assertNull(s.scale)
        assertNull(s.selected)
        assertNull(s.dataDate)
        assertNull(s.cachedAtEpochMs)
        assertNull(s.newestUpdateEpochMs)
    }

    @Test
    fun publicSensorsOnReadsTheFeedWithNoOtherChoice() = runTest {
        val feed = liveFeed()
        val c = controller(feed)
        val s = c.state.value
        assertEquals(true, s.publicSensors)
        assertFalse(s.loading)
        assertEquals(setOf(cellA, cellB), s.rows.map { it.h3 }.toSet())
        assertEquals(LocalDate(2026, 10, 8), s.dataDate)
    }

    @Test
    fun publicSensorsOffMakesNoRequestWhateverTheUserDoes() = runTest {
        val feed = liveFeed()
        val c = controller(feed, publicSensors = false)
        pan(c)
        settle()
        c.selectWindow(FeedWindow.WEEK)
        settle()
        c.selectCell(H3Index.toHex(cellA))
        c.retry()
        c.retryWindows()
        retriesDone()
        assertEquals(0, feed.requests())
        val s = c.state.value
        assertEquals(false, s.publicSensors)
        assertFalse(s.loading)
        assertFalse(s.loadFailed)
        assertNothingPublic(s)
        assertEquals(SheetBody.PUBLIC_OFF, s.sheetBody(showAll = false, simple = true))
    }

    /** An HTTP client that records each URL and has no network. */
    private class OfflineEngine : HttpRangeEngine {
        val urls = mutableListOf<String>()

        override suspend fun get(url: String, range: String?, ifRange: String?, ifNoneMatch: String?, limit: BodyLimit): HttpRangeResponse {
            urls += url
            throw HttpTransportException("offline")
        }
    }

    @Test
    fun theOpenAqFeedSendsNothingWhileOffAndOfflineWithNothingKeptIsAnError() = runTest {
        val engine = OfflineEngine()
        val c = controller(OpenAqAggregatesFeed(engine), publicSensors = false)
        pan(c)
        settle()
        assertEquals(emptyList(), engine.urls)
        c.onPublicSensors(true)
        settle()
        assertEquals(listOf("${OpenAqAggregatesFeed.DEFAULT_ROOT}/collection.json"), engine.urls)
        assertTrue(c.state.value.loadFailed)
        assertNothingPublic(c.state.value)
        assertEquals(SheetBody.LOAD_FAILED, c.state.value.sheetBody(showAll = false, simple = true))
    }

    /** Serves one manifest and [cells] for every resolution. */
    private class CellsEngine(private val cells: ByteArray) : HttpRangeEngine {
        override suspend fun get(url: String, range: String?, ifRange: String?, ifNoneMatch: String?, limit: BodyLimit): HttpRangeResponse {
            val bytes = when {
                url.endsWith("manifest.json") -> """{"as_of":"2026-10-08","generation":"g"}""".encodeToByteArray()
                url.endsWith(".parquet") -> cells
                else -> return HttpRangeResponse(404, null, null, null, ByteArray(0))
            }
            return HttpRangeResponse(200, "\"e\"", null, null, bytes)
        }
    }

    @Test
    fun aCellsFileWithTextWhereNumbersBelongIsAnErrorWithRetry() = runTest {
        val day = LocalDate(2026, 10, 8).toEpochDays().toInt()
        // The two sums overflow, one to -2 GiB and one to a number whose low half is +2 GiB.
        for (second in listOf(Long.MAX_VALUE - 2_147_483_646, Long.MAX_VALUE - 2_147_483_647)) {
            val file = cellsWithTextDevices(cellA, day, listOf(Long.MAX_VALUE, second))
            assertEquals(listOf(Long.MAX_VALUE, second), ParquetFile.wrap(file).metadata.rowGroups.map { it.columns[2].totalUncompressedSize })
            val c = controller(OpenAqAggregatesFeed(CellsEngine(file)))
            assertTrue(c.state.value.loadFailed)
            assertFalse(c.state.value.loading)
            assertEquals(LocalDate(2026, 10, 8), c.state.value.dataDate, "the index was read, the cells were not")
            assertTrue(c.state.value.rows.isEmpty())
            assertEquals(DiscoverUiState.EMPTY_GEOJSON, c.state.value.geoJson)
            assertEquals(SheetBody.LOAD_FAILED, c.state.value.sheetBody(showAll = false, simple = true))
        }
    }

    @Test
    fun noRequestLeavesBeforeTheSavedSwitchIsRead() = runTest {
        val feed = liveFeed()
        val c = controller(feed, publicSensors = null)
        assertEquals(0, feed.requests())
        assertNull(c.state.value.publicSensors)
        assertTrue(c.state.value.loading, "not known yet, so neither off nor empty")
        c.onPublicSensors(true)
        settle()
        assertEquals(2, c.state.value.rows.size)
    }

    @Test
    fun turningPublicSensorsOnFromTheSheetSavesItAndReadsOnceTheHostReportsIt() = runTest {
        val feed = liveFeed()
        var saved = 0
        val c = controller(feed, publicSensors = false, turnedOn = { saved++ })
        c.turnOnPublicSensors()
        settle()
        assertEquals(1, saved)
        assertEquals(0, feed.requests(), "the saved switch decides, not the tap")
        c.onPublicSensors(true)
        settle()
        assertEquals(2, c.state.value.rows.size)
        // On already, so there is nothing to save. The same report again reads nothing.
        val requests = feed.requests()
        c.turnOnPublicSensors()
        c.onPublicSensors(true)
        settle()
        assertEquals(1, saved)
        assertEquals(requests, feed.requests())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun publicSensorsOffClearsTheMapAndStopsAReadThatIsRetrying() = runTest {
        val feed = liveFeed()
        val c = controller(feed)
        FeedWindow.entries.forEach { feed.failures[cellA to it] = 3 }
        c.selectCell(H3Index.toHex(cellA))
        runCurrent()
        assertTrue(feed.calls.any { it.second == listOf(cellA..cellA) }, "the first window read went out")
        // Settings turns public sensors off while the read waits for its retry.
        c.onPublicSensors(false)
        val requests = feed.requests()
        retriesDone()
        assertEquals(requests, feed.requests(), "no request after public sensors is off")
        assertNothingPublic(c.state.value)
    }

    @Test
    fun publicSensorsOffWhileTheIndexAnswersReadsNoCellsAndShowsNone() = runTest {
        val feed = liveFeed().apply { latestGate = CompletableDeferred() }
        // Unconfined io resumes the gated index read at once, so its answer is queued on the
        // controller before the switch reaches the loader.
        val c = controller(feed, io = Dispatchers.Unconfined)
        feed.latestGate!!.complete(Unit)
        c.onPublicSensors(false)
        settle()
        assertTrue(feed.calls.isEmpty(), "reads ${feed.calls}")
        assertFalse(c.state.value.loading)
        assertNothingPublic(c.state.value)
    }

    @Test
    fun aFeedThatPublishesNothingIsEmptyNotFailed() = runTest {
        val feed = liveFeed().apply { nothingPublished = true }
        val s = controller(feed).state.value
        assertFalse(s.loadFailed)
        assertFalse(s.loading)
        assertTrue(feed.calls.isEmpty())
        assertNothingPublic(s)
        assertEquals(SheetBody.IN_VIEW, s.sheetBody(showAll = false, simple = true))
    }

    @Test
    fun aViewWithNoCellsIsEmptyNotFailed() = runTest {
        val s = controller(liveFeed().apply { noCells = true }).state.value
        assertFalse(s.loadFailed)
        assertFalse(s.loading)
        assertTrue(s.rows.isEmpty())
        assertEquals(LocalDate(2026, 10, 8), s.dataDate)
    }

    @Test
    fun aFailedLoadIsAnErrorWithRetryNeverAValue() = runTest {
        val live = liveFeed().apply { viewportFails = true }
        val c = controller(live)
        val s = c.state.value
        assertTrue(s.loadFailed)
        assertFalse(s.loading)
        assertTrue(s.rows.isEmpty())
        assertEquals(DiscoverUiState.EMPTY_GEOJSON, s.geoJson)
        live.viewportFails = false
        c.retry()
        assertFalse(c.state.value.loadFailed)
        assertTrue(c.state.value.loading)
        settle()
        assertFalse(c.state.value.loadFailed)
        assertEquals(2, c.state.value.rows.size)
    }

    @Test
    fun aSavedLastHourShowsTheDayAndChoosingTheDaySavesIt() = runTest {
        val prefs = MemoryPrefs().apply { saved = saved.copy(window = FeedWindow.LAST_HOUR) }
        val live = liveFeed()
        val c = controller(live, prefs = prefs)
        assertEquals(FeedWindow.DAY, c.state.value.window)
        assertEquals(FeedWindow.LAST_HOUR, prefs.saved.window, "the coercion alone is not saved")
        c.selectWindow(FeedWindow.LAST_HOUR)
        assertEquals(FeedWindow.DAY, c.state.value.window)
        settle()
        assertTrue(live.calls.none { it.first == FeedWindow.LAST_HOUR })
        c.selectWindow(FeedWindow.DAY)
        settle()
        assertEquals(FeedWindow.DAY, prefs.saved.window)
    }

    @Test
    fun aRealCellReadsOnlyTheRealWindowsAndHasTwoBlocks() = runTest {
        val live = liveFeed()
        val c = controller(live)
        live.calls.clear()
        c.selectCell(H3Index.toHex(cellA))
        settle()
        assertEquals(listOf(FeedWindow.WEEK), live.calls.map { it.first })
        assertEquals(setOf(FeedWindow.DAY, FeedWindow.WEEK), c.state.value.selectedWindows.keys)
        assertEquals(listOf(WhoStep.GUIDELINE, WhoStep.IT3), c.state.value.selectedSummary(pm25)!!.blocks.map { it.step })
        assertEquals(SimpleHeadline.SHOWN, c.state.value.simpleHeadline())
    }

    @Test
    fun anUnreadableManifestIsAnErrorAndRetryReadsItAgain() = runTest {
        val live = liveFeed().apply { latestFails = true }
        val c = controller(live)
        assertTrue(c.state.value.loadFailed)
        assertTrue(live.calls.isEmpty())
        live.latestFails = false
        c.retry()
        settle()
        assertFalse(c.state.value.loadFailed)
        assertEquals(LocalDate(2026, 10, 8), c.state.value.dataDate)
        assertEquals(2, c.state.value.rows.size)
    }

    private val ownUuid = "3f6c2a9e-8d41-4b7a-9e2c-5a1d0b7c4e11"

    private fun ownThing(cell: Long = cellA, name: String = "Rooftop", key: String = ownUuid) = OwnThing(key, name, H3Index.toHex(cell), updatedEpochMs = 500L)

    @Test
    fun ownThingsNeverReachThePublicSource() = runTest {
        val feed = FakeFeed()
        val c = controller(feed)
        // The own Thing stands in cell A, a cell the public feed also reports. The shared cell is allowed.
        c.showOwnThings(listOf(ownThing()))
        settle()
        val s = c.state.value
        assertTrue(s.geoJson.contains(H3Index.toHex(cellA)), "the public source still draws cell A")
        assertFalse(s.geoJson.contains(ownUuid), "no own Thing UUID in the public source")
        assertFalse(s.geoJson.contains("Rooftop"), "no own Thing name in the public source")
        assertEquals(1, s.own.size)
        assertFalse(s.ownGeoJson.contains(ownUuid), "the own source carries an index, never the UUID")
        assertFalse(s.ownGeoJson.contains("Rooftop"), "the own source carries an index, never the name")
        assertTrue(s.ownGeoJson.contains("[-122.0,37.0]"), "the pin stands at the cell centre")
        // A rows reload with the own Things still shown builds the public source again. It stays clean.
        feed.calls.clear()
        c.selectWindow(FeedWindow.WEEK)
        settle()
        assertTrue(feed.calls.any { it.first == FeedWindow.WEEK }, "the rows were read again")
        val reloaded = c.state.value
        assertEquals(FeedWindow.WEEK, reloaded.window)
        assertTrue(reloaded.geoJson.contains(H3Index.toHex(cellA)), "the reloaded public source still draws cell A")
        assertFalse(reloaded.geoJson.contains(ownUuid), "no own Thing UUID after a rows reload")
        assertFalse(reloaded.geoJson.contains("Rooftop"), "no own Thing name after a rows reload")
        assertEquals(1, reloaded.own.size)
    }

    /** [FakeGrid] that counts the cell centres asked, one per own Thing per source build. */
    private class CountingGrid : H3Grid by FakeGrid {
        var centres = 0
        override fun cellToLatLng(cell: Long): LatLng {
            centres++
            return FakeGrid.cellToLatLng(cell)
        }
    }

    /** A server that answers 404 for every address, as when the files of the feed were moved or deleted. */
    private class GoneEngine : HttpRangeEngine {
        val urls = mutableListOf<String>()

        override suspend fun get(url: String, range: String?, ifRange: String?, ifNoneMatch: String?, limit: BodyLimit): HttpRangeResponse {
            urls += url
            return HttpRangeResponse(404, null, null, null, ByteArray(0))
        }
    }

    @Test
    fun aFeedThatIsGoneIsSaidWithRetryAndLeavesTheOwnThings() = runTest {
        val engine = GoneEngine()
        val c = controller(OpenAqAggregatesFeed(engine))
        c.showOwnThings(listOf(ownThing()))
        settle()
        val root = OpenAqAggregatesFeed.DEFAULT_ROOT
        assertEquals(listOf("$root/collection.json", "$root/manifest.json"), engine.urls, "one try, no loop")
        repeat(2) {
            val s = c.state.value
            assertTrue(s.loadFailed)
            assertFalse(s.loading)
            assertNothingPublic(s)
            assertEquals(SheetBody.LOAD_FAILED, s.sheetBody(showAll = false, simple = true))
            assertEquals("Rooftop", s.own.single().thing.name)
            assertTrue(s.ownGeoJson.contains("[-122.0,37.0]"), "the own pin stays on the map")
            c.retry()
            settle()
        }
    }

    @Test
    fun ownThingsAreRebuiltOnlyWhenTheirKeysChange() = runTest {
        val grid = CountingGrid()
        val c = controller(FakeFeed(), grid = grid)
        c.showOwnThings(listOf(ownThing()))
        settle()
        val built = grid.centres
        c.showOwnThings(listOf(ownThing()))
        settle()
        assertEquals(built, grid.centres, "the same Things keep the same source")
        c.showOwnThings(listOf(ownThing().copy(updatedEpochMs = 900L)))
        settle()
        assertEquals(built + 1, grid.centres, "a newer update builds the source again")
        c.showOwnThings(emptyList())
        settle()
        assertEquals(DiscoverUiState.EMPTY_GEOJSON, c.state.value.ownGeoJson)
        assertTrue(c.state.value.own.isEmpty())
    }

    @Test
    fun aMovingThingsTrackIsItsOwnSourceAndFollowsItsRows() = runTest {
        val c = controller(FakeFeed())
        // Moving with no fix read yet, so no pin until its rows report one.
        c.showOwnThings(listOf(ownThing().copy(cell = "", moving = true)))
        settle()
        assertTrue(c.state.value.own.isEmpty())
        assertEquals(DiscoverUiState.EMPTY_GEOJSON, c.state.value.ownTrackGeoJson)
        val publicSource = c.state.value.geoJson
        val track = CellTrack.of(listOf(TrackRow(1_000_000L, cellA, 2), TrackRow(2_000_000L, null, null), TrackRow(3_000_000L, cellB, 2)))
        c.showOwnTracks(mapOf(ownUuid to track))
        settle()
        val s = c.state.value
        assertEquals(cellB, s.own.single().cell, "the pin stands at the newest fix")
        assertEquals(2, Regex("\"Polygon\"").findAll(s.ownTrackGeoJson).count())
        assertFalse(s.ownTrackGeoJson.contains(ownUuid), "no Thing UUID in the track source")
        assertEquals(publicSource, s.geoJson, "the public source never carries the track")
    }

    @Test
    fun anOwnThingWithoutAWellFormedCellShowsNoPin() = runTest {
        val c = controller(FakeFeed())
        c.showOwnThings(listOf(ownThing(name = "B", key = "b"), OwnThing("x", "Bad", "not-a-cell", 1L), OwnThing("y", "Short", "8528347", 1L), ownThing(cellB, name = "A", key = "a")))
        settle()
        assertEquals(listOf("A", "B"), c.state.value.own.map { it.thing.name })
        assertEquals(2, Regex("\"Point\"").findAll(c.state.value.ownGeoJson).count())
    }

    @Test
    fun aKeptIndexOnAColdOfflineStartShowsItsCellsAsCachedWithItsTime() = runTest {
        val live = liveFeed().apply { cachedAt = 400L }
        val c = controller(live)
        val s = c.state.value
        assertEquals(400L, s.cachedAtEpochMs)
        assertEquals(LocalDate(2026, 10, 8), s.dataDate)
        assertEquals(setOf(cellA, cellB), s.rows.map { it.h3 }.toSet(), "the kept cells are on screen")
        // The network is back. The next load reads it live and the label leaves cached.
        live.cachedAt = null
        pan(c)
        settle()
        assertNull(c.state.value.cachedAtEpochMs)
        // A failed read with nothing kept leaves the label as it was, never cached.
        live.latestFails = true
        pan(c, zoom = 6.26)
        settle()
        assertNull(c.state.value.cachedAtEpochMs)
        // Off, nothing is on screen, so nothing is cached.
        live.cachedAt = 400L
        live.latestFails = false
        pan(c, zoom = 6.27)
        settle()
        assertEquals(400L, c.state.value.cachedAtEpochMs)
        c.onPublicSensors(false)
        settle()
        assertNull(c.state.value.cachedAtEpochMs)
    }

    /** Every view is empty. With [isHeld] the last read left a table in memory. */
    private inner class CoverageFeed(var fails: Boolean = false, var isHeld: Boolean = true) : PublicFeed by liveFeed() {
        val reads = mutableListOf<List<LongRange>?>()

        override suspend fun cells(partition: FeedPartition, window: FeedWindow, res: Int, ranges: List<LongRange>?): CellsTable {
            reads += ranges
            if (fails) throw IllegalStateException("offline")
            return CellsTable(CellsFileInfo(null, res, listOf(pm25)), emptyList(), 1, 1)
        }

        /** One cell in Egypt, two in Ghana and one at sea. */
        override suspend fun heldCells(partition: FeedPartition, window: FeedWindow, res: Int): List<CellRow>? =
            (1L..4L).map { CellRow(it, 1, 1_000L, emptyMap()) }.takeIf { isHeld }
    }

    private val placedGrid = object : H3Grid by FakeGrid {
        override fun cellToLatLng(cell: Long) = LatLng(cell.toDouble(), 0.0)
    }
    private val country: suspend (LatLng) -> String? = { mapOf(1.0 to "EG", 2.0 to "GH", 3.0 to "GH")[it.lat] }

    /** [n] pans, each to its own camera. */
    private fun TestScope.panAround(c: DiscoverController, n: Int) = repeat(n) { i ->
        pan(c, zoom = 6.26 + i * 0.01)
        settle()
    }

    @Test
    fun anEmptyViewNamesTheCountriesFromMemoryWithNoReadOfItsOwn() = runTest {
        val feed = CoverageFeed()
        val c = controller(feed, grid = placedGrid, countryAt = country)
        assertTrue(c.state.value.rows.isEmpty())
        assertEquals(listOf("GH", "EG"), c.state.value.covered)
        assertEquals(1, feed.reads.size, "only the view's own read")
        panAround(c, 5)
        assertEquals(6, feed.reads.size, "one view read per pan")
        assertTrue(feed.reads.none { it == null }, "never the whole feed")
        c.onPublicSensors(false)
        settle()
        assertEquals(emptyList(), c.state.value.covered)
    }

    @Test
    fun anEmptyViewKnowsTheNearestAreaWithDataAndReadsNothingForIt() = runTest {
        val feed = CoverageFeed()
        val c = controller(feed, grid = placedGrid, countryAt = country)
        pan(c)
        settle()
        val reads = feed.reads.size
        // The view is at 37 north, so of the cells at 1 to 4 north the last one is nearest.
        assertEquals(LatLng(4.0, 0.0), c.state.value.dataAt)
        assertEquals(reads, feed.reads.size)
        feed.isHeld = false
        panAround(c, 1)
        assertNull(c.state.value.dataAt, "no way is offered to data that is not in memory")
        feed.isHeld = true
        panAround(c, 2)
        assertEquals(LatLng(4.0, 0.0), c.state.value.dataAt)
        c.onPublicSensors(false)
        settle()
        assertNull(c.state.value.dataAt)
    }

    @Test
    fun repeatedPansWithAFailingFeedAddNoRead() = runTest {
        val feed = CoverageFeed(fails = true)
        val c = controller(feed, grid = placedGrid, countryAt = country)
        panAround(c, 5)
        assertEquals(6, feed.reads.size, "one view read per camera rest and nothing more")
        assertTrue(c.state.value.loadFailed)
        assertEquals(emptyList(), c.state.value.covered)
    }

    @Test
    fun whenNothingIsHeldTheCountriesAreLeftOut() = runTest {
        val feed = CoverageFeed(isHeld = false)
        val c = controller(feed, grid = placedGrid, countryAt = country)
        panAround(c, 5)
        assertEquals(6, feed.reads.size)
        assertEquals(emptyList(), c.state.value.covered)
        assertFalse(c.state.value.loadFailed, "the view itself was read")
    }

    @Test
    fun aRealFeedThatFailsIsAskedNoMoreThanItsIndexPerRest() = runTest {
        // OpenAqAggregatesFeed keeps no index offline, so each rest asks for the index once.
        val engine = OfflineEngine()
        val c = controller(OpenAqAggregatesFeed(engine))
        panAround(c, 5)
        assertEquals(List(6) { "${OpenAqAggregatesFeed.DEFAULT_ROOT}/collection.json" }, engine.urls)
    }

    @Test
    fun nearYouNeedsNearMeAndAnAreaCloseToIt() = runTest {
        // Every cell of this grid is at 37, -122.
        val c = controller(liveFeed())
        assertFalse(c.state.value.nearYou, "the phone's place is not known")
        c.nearMeTarget(37.0, -122.0)
        pan(c)
        settle()
        assertTrue(c.state.value.nearYou)
        // The same areas in view, the phone about 110 km away.
        val far = object : H3Grid by FakeGrid {
            override fun latLngToCell(lat: Double, lng: Double, res: Int) = 1L
            override fun cellToLatLng(cell: Long) = if (cell == 1L) LatLng(38.0, -122.0) else LatLng(37.0, -122.0)
        }
        val d = controller(liveFeed(), grid = far)
        d.nearMeTarget(38.0, -122.0)
        pan(d)
        settle()
        assertTrue(d.state.value.rows.isNotEmpty())
        assertFalse(d.state.value.nearYou)
    }

    private fun status(endS: Long = 900L, shared: Boolean = false, live: Boolean = false) =
        OwnStatus(LatestReading(endS, 12f, AirMetrics.PM25), live = live, shared = shared)

    @Test
    fun ownStatusNeverChangesThePublicCells() = runTest {
        val c = controller(FakeFeed(foldsSharedSensors = true))
        c.showOwnThings(listOf(ownThing()))
        c.selectCell(H3Index.toHex(cellA))
        settle()
        val before = c.state.value
        c.showOwnStatus(mapOf(ownUuid to status(shared = true, live = true)))
        settle()
        val after = c.state.value
        assertEquals(before.rows, after.rows, "no own value is added to or taken from a public row")
        assertEquals(before.selected, after.selected)
        assertEquals(before.selectedWindows, after.selectedWindows)
        assertEquals(before.geoJson, after.geoJson)
        assertEquals(before.ownGeoJson, after.ownGeoJson)
        assertEquals(30.0, after.selectedSummary(pm25)?.value)
    }

    @Test
    fun includesYourSensorShowsOnlyOnceTheSensorSharesIntoAFeedThatFoldsIt() = runTest {
        // A feed that folds in shared sensors. The own Thing stands in cell A.
        val folds = controller(FakeFeed(foldsSharedSensors = true))
        folds.showOwnThings(listOf(ownThing()))
        settle()
        val rowA = folds.state.value.rows.first { it.h3 == cellA }
        val rowB = folds.state.value.rows.first { it.h3 == cellB }
        // No upload yet, hidden.
        assertFalse(folds.state.value.includesOwn(rowA))
        folds.showOwnStatus(mapOf(ownUuid to status(shared = false, live = true)))
        assertFalse(folds.state.value.includesOwn(rowA), "a live link is not a share")
        // A file went up, shown on its cell only.
        folds.showOwnStatus(mapOf(ownUuid to status(shared = true)))
        assertTrue(folds.state.value.includesOwn(rowA))
        assertFalse(folds.state.value.includesOwn(rowB))
        assertFalse(folds.state.value.includesOwn(null))
        // OpenAQ never folds in shared sensors, so it stays hidden even after an upload.
        val openAq = controller(FakeFeed())
        openAq.showOwnThings(listOf(ownThing()))
        openAq.showOwnStatus(mapOf(ownUuid to status(shared = true)))
        settle()
        assertFalse(openAq.state.value.includesOwn(openAq.state.value.rows.first { it.h3 == cellA }))
    }

    @Test
    fun anOwnThingInsideACoarserPublicCellCountsForIt() = runTest {
        val c = controller(FakeFeed(foldsSharedSensors = true))
        // A res 8 own cell under cell A, a res 5 public cell.
        val child = H3Index.fromHex("8828347001fffff")
        assertEquals(cellA, H3Index.parent(child, 5))
        c.showOwnThings(listOf(ownThing(child)))
        c.showOwnStatus(mapOf(ownUuid to status(shared = true)))
        settle()
        assertTrue(c.state.value.includesOwn(c.state.value.rows.first { it.h3 == cellA }))
    }
}
