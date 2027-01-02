package space.opensensor.discover

import space.opensensor.publicfeed.CellRow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What the Discover sheet shows for a state, the order of [sheetBody]. */
class SheetBodyTest {
    private val row = CellRow(0x85283473fffffffL, devices = 3, updatedEpochMs = 1_000L, stats = emptyMap())

    @Test
    fun aFailedLoadShowsItsRetryEvenBeforeTheFirstRunCardIsDismissed() {
        val s = DiscoverUiState(firstRun = true, loadFailed = true)
        assertEquals(SheetBody.LOAD_FAILED, s.sheetBody(showAll = false, simple = true))
    }

    @Test
    fun publicSensorsOffShowsBeforeTheFirstRunCardAndOnlyOnceTheHostSaidSo() {
        assertEquals(SheetBody.PUBLIC_OFF, DiscoverUiState(publicSensors = false, loading = false).sheetBody(showAll = false, simple = true))
        assertEquals(SheetBody.PUBLIC_OFF, DiscoverUiState(publicSensors = false, firstRun = true).sheetBody(showAll = false, simple = false))
        // Before the saved switch is read the sheet never says that it is off.
        assertEquals(SheetBody.IN_VIEW, DiscoverUiState(publicSensors = null).sheetBody(showAll = false, simple = true))
        assertEquals(SheetBody.IN_VIEW, DiscoverUiState(publicSensors = true).sheetBody(showAll = false, simple = true))
    }

    @Test
    fun aMapThatFailedShowsBeforeAnythingThatNeedsOne() {
        for (state in listOf(DiscoverUiState(), DiscoverUiState(firstRun = true), DiscoverUiState(publicSensors = false), DiscoverUiState(loadFailed = true))) {
            for (showAll in listOf(true, false)) assertEquals(SheetBody.MAP_FAILED, state.sheetBody(showAll, simple = true, MapTrouble.FAILED))
        }
    }

    @Test
    fun aSlowMapTakesOnlyThePlaceOfTheLoadingLine() {
        for (firstRun in listOf(true, false)) assertEquals(SheetBody.MAP_SLOW, DiscoverUiState(firstRun = firstRun).sheetBody(showAll = false, simple = true, MapTrouble.SLOW))
        assertEquals(SheetBody.IN_VIEW, DiscoverUiState(rows = listOf(row)).sheetBody(showAll = false, simple = true, MapTrouble.SLOW))
        assertEquals(SheetBody.IN_VIEW, DiscoverUiState(loading = false).sheetBody(showAll = false, simple = true, MapTrouble.SLOW))
        assertEquals(SheetBody.LOAD_FAILED, DiscoverUiState(loadFailed = true).sheetBody(showAll = false, simple = true, MapTrouble.SLOW))
        assertEquals(SheetBody.PUBLIC_OFF, DiscoverUiState(publicSensors = false).sheetBody(showAll = false, simple = true, MapTrouble.SLOW))
    }

    @Test
    fun theFirstRunCardShowsWhenNothingFailed() {
        assertEquals(SheetBody.FIRST_RUN, DiscoverUiState(firstRun = true).sheetBody(showAll = false, simple = false))
    }

    @Test
    fun whereNoSensorCanBeAddedThereIsNoFirstCard() {
        assertEquals(SheetBody.IN_VIEW, DiscoverUiState(firstRun = true).sheetBody(showAll = false, simple = true, firstCard = false))
    }

    @Test
    fun aSelectedCellAndUnavailableKeepTheirPlace() {
        assertEquals(SheetBody.UNAVAILABLE, DiscoverUiState(available = false, loadFailed = true).sheetBody(showAll = false, simple = false))
        assertEquals(SheetBody.SIMPLE_CELL, DiscoverUiState(selected = row, firstRun = true).sheetBody(showAll = false, simple = true))
        assertEquals(SheetBody.CELL, DiscoverUiState(selected = row).sheetBody(showAll = false, simple = false))
        assertEquals(SheetBody.ALL_PROPERTIES, DiscoverUiState(selected = row).sheetBody(showAll = true, simple = false))
        assertEquals(SheetBody.IN_VIEW, DiscoverUiState().sheetBody(showAll = false, simple = false))
    }

    @Test
    fun everyBodyBesideTheMapPinsListsTheOwnThings() {
        // The pins are drawn in every state. Only a cell and the property list replace the list.
        val listed = setOf(SheetBody.UNAVAILABLE, SheetBody.MAP_FAILED, SheetBody.MAP_SLOW, SheetBody.PUBLIC_OFF, SheetBody.LOAD_FAILED, SheetBody.FIRST_RUN, SheetBody.IN_VIEW)
        SheetBody.entries.forEach { body ->
            if (body in listed) assertTrue(body.listsOwn, "$body") else assertFalse(body.listsOwn, "$body")
        }
    }

    @Test
    fun publicSensorsOffComesBeforeAnOpenPropertyList() {
        for (simple in listOf(true, false)) {
            assertEquals(SheetBody.PUBLIC_OFF, DiscoverUiState(publicSensors = false, loading = false).sheetBody(showAll = true, simple = simple))
            assertEquals(SheetBody.ALL_PROPERTIES, DiscoverUiState(publicSensors = true).sheetBody(showAll = true, simple = simple))
        }
    }
}
