package space.opensensor.publicfeed

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The platform H3 binding, `com.uber:h3` on the JVM, the vendored C library on iOS and `h3-js` in the
 * browser, against one set of vectors from Python `h3` 4.5.0. Degrees agree within 1e-9.
 */
class H3GridVectorsTest {
    private val grid = platformH3Grid()

    private fun assertNear(expected: LatLng, actual: LatLng, what: String) =
        assertTrue(abs(expected.lat - actual.lat) < 1e-9 && abs(expected.lng - actual.lng) < 1e-9, "$what expected $expected, actual $actual")

    @Test
    fun `points index to their cells and cells to their centres`() {
        for (v in POINTS) {
            val cell = grid.latLngToCell(v.at.lat, v.at.lng, v.res)
            assertEquals(v.cell, H3Index.toHex(cell), "${v.at} at ${v.res}")
            assertNear(v.centre, grid.cellToLatLng(cell), v.cell)
        }
    }

    @Test
    fun `outlines of a hexagon and a pentagon and a cell on the antimeridian`() {
        for ((cell, outline) in OUTLINES) {
            val actual = grid.cellToBoundary(H3Index.fromHex(cell))
            assertEquals(outline.size, actual.size, cell)
            outline.forEachIndexed { i, p -> assertNear(p, actual[i], "$cell vertex $i") }
        }
    }

    @Test
    fun `cells inside a polygon`() {
        val berlin = listOf(LatLng(52.50, 13.35), LatLng(52.50, 13.45), LatLng(52.54, 13.45), LatLng(52.54, 13.35))
        assertEquals(
            listOf("871f1d488ffffff", "871f1d489ffffff", "871f1d48affffff", "871f1d48bffffff", "871f1d48cffffff", "871f1d4d4ffffff", "871f1d4d6ffffff"),
            grid.polygonToCells(berlin, 7).map(H3Index::toHex).sorted(),
        )
    }

    @Test
    fun `a ring of cells is one polygon with a hole and two far cells are two polygons`() {
        val accra = H3Index.fromHex("887576970bfffff")
        val union = grid.cellsToMultiPolygon(grid.gridDisk(accra, 1) - accra)
        assertEquals(listOf(listOf(18, 6)), union.map { polygon -> polygon.map { it.size } })
        // The hole is the outline of the cell left out, from any vertex.
        for (p in grid.cellToBoundary(accra)) {
            assertTrue(union[0][1].any { abs(it.lat - p.lat) < 1e-9 && abs(it.lng - p.lng) < 1e-9 }, "$p is not on the hole")
        }

        val far = grid.cellsToMultiPolygon(listOf(accra, H3Index.fromHex("882a100d2dfffff")))
        assertEquals(listOf(listOf(6), listOf(6)), far.map { polygon -> polygon.map { it.size } })
        assertEquals(emptyList(), grid.cellsToMultiPolygon(emptyList()))
    }

    /** Shared code catches `Exception`, so no binding may throw anything else for a bad argument. */
    @Test
    fun `a bad cell and a bad resolution throw an exception shared code can catch`() {
        val bad = H3Index.fromHex("80fffffffffffff") // Base cell 127 does not exist.
        val ring = listOf(LatLng(52.50, 13.35), LatLng(52.50, 13.45), LatLng(52.54, 13.45))
        assertFailsWith<RuntimeException>("cellToLatLng") { grid.cellToLatLng(bad) }
        assertFailsWith<RuntimeException>("cellToBoundary") { grid.cellToBoundary(bad) }
        assertFailsWith<RuntimeException>("gridDisk") { grid.gridDisk(bad, 1) }
        assertFailsWith<RuntimeException>("cellsToMultiPolygon") { grid.cellsToMultiPolygon(listOf(bad)) }
        assertFailsWith<RuntimeException>("latLngToCell") { grid.latLngToCell(52.5, 13.4, 16) }
        assertFailsWith<RuntimeException>("polygonToCells") { grid.polygonToCells(ring, 16) }
        assertFalse(grid.isValidCell(bad))
    }

    private class Point(val at: LatLng, val res: Int, val cell: String, val centre: LatLng)

    private companion object {
        val POINTS = listOf(
            Point(LatLng(5.6037, -0.1870), 8, "887576970bfffff", LatLng(5.601769045318395, -0.18807906256529353)),
            Point(LatLng(52.52, 13.405), 7, "871f1d489ffffff", LatLng(52.52574846527661, 13.409061814348233)),
            Point(LatLng(-33.8688, 151.2093), 5, "85be0e37fffffff", LatLng(-33.90158620217433, 151.2234814725833)),
            Point(LatLng(89.99, 0.0), 3, "830326fffffffff", LatLng(89.61904301305387, 112.80432148922092)),
            Point(LatLng(-16.5, 179.9999), 6, "869b5dc47ffffff", LatLng(-16.492865978378713, 179.96981071104696)),
            Point(LatLng(0.0, 0.0), 0, "8075fffffffffff", LatLng(2.3008821116267466, -5.245390296777324)),
            Point(LatLng(40.7128, -74.0060), 15, "8f2a10728906185", LatLng(40.71280003542533, -74.00599596996743)),
        )

        val OUTLINES = mapOf(
            "887576970bfffff" to listOf(
                LatLng(5.604877563219275, -0.19132642369094582),
                LatLng(5.600970106043235, -0.19204467683924223),
                LatLng(5.597861712437428, -0.18879745033151502),
                LatLng(5.598660521196896, -0.1848317481798961),
                LatLng(5.602568013027744, -0.18411316394230465),
                LatLng(5.6056766614618505, -0.1873606129471829),
            ),
            "8808000001fffff" to listOf(
                LatLng(64.69998050079535, 10.527874877201832),
                LatLng(64.6966108115514, 10.53367023030747),
                LatLng(64.69792466793123, 10.542959653837293),
                LatLng(64.70210666145972, 10.542907346262558),
                LatLng(64.70337741383902, 10.533583269728972),
            ),
            "869b5dc47ffffff" to listOf(
                LatLng(-16.52454594819737, 179.97544885868015),
                LatLng(-16.50151249228233, -179.99931549351788),
                LatLng(-16.469835170274116, 179.99503824687105),
                LatLng(-16.461196665532068, 179.9641763316846),
                LatLng(-16.484218958380108, 179.93895402375048),
                LatLng(-16.51589091380005, 179.94458029177795),
            ),
        )
    }
}
