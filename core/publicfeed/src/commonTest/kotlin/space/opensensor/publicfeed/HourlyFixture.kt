package space.opensensor.publicfeed

import space.opensensor.data.history.parquet.MemoryRangeSource

/**
 * The hourly cells fixture (tools/discover-fixture/make_hourly_fixture.py), made up cells around seven
 * cities in the layout of the hourly feed. Test sources only, no app ships it.
 */
object HourlyFixture {
    /** The fixture file of [window] at [res], for [fixtureBytes]. */
    fun path(window: FeedWindow, res: Int): String =
        "hourly-cells/cells/window=${window.key}/date=2026-10-08/hour=10/h3_res=$res/data.parquet"

    suspend fun cells(window: FeedWindow, res: Int, ranges: List<LongRange>? = null): CellsTable {
        val path = path(window, res)
        return ParquetFeedReader().readCells(MemoryRangeSource(fixtureBytes(path), path), ranges)
    }
}
