package space.opensensor.map

import space.opensensor.publicfeed.H3Grid
import space.opensensor.publicfeed.H3Index
import space.opensensor.publicfeed.LatLng
import space.opensensor.publicfeed.platformH3Grid
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The real bundled Natural Earth 10m file, read from the module as the app reads it from its resources. */
class CountryIndexTest {
    private val file = File("src/commonMain/composeResources/${CountryIndex.FILE}")
    private val index: CountryIndex by lazy {
        assertTrue(file.isFile, "bundled countries missing at ${file.absolutePath}")
        CountryIndex.parse(file.readBytes())
    }
    private val h3 = platformH3Grid()

    private fun cellAt(lat: Double, lng: Double): String = H3Index.toHex(h3.latLngToCell(lat, lng, 8))

    @Test
    fun theFileStaysSmallAndHoldsEveryCountry() {
        assertTrue(file.length() < 1_500_000, "bundled countries are ${file.length()} bytes")
        assertTrue(index.size > 240, "expected Natural Earth 10m countries, got ${index.size}")
    }

    @Test
    fun smallAndCoastalPlacesGetTheirOwnCountry() {
        // Each one is the resolution 8 cell of the city centre.
        val places = listOf(
            Triple("Singapore", 1.2903, 103.8520) to "SG",
            Triple("Hong Kong", 22.2800, 114.1588) to "HK",
            Triple("Ramallah", 31.9038, 35.2034) to "PS",
            Triple("Manama", 26.2235, 50.5876) to "BH",
            Triple("Valletta", 35.8989, 14.5146) to "MT",
            Triple("Mumbai", 18.9398, 72.8355) to "IN",
            Triple("Macau", 22.1987, 113.5439) to "MO",
            Triple("Port Louis", -20.1609, 57.5012) to "MU",
            Triple("Accra", 5.6037, -0.1870) to "GH",
        )
        for ((place, code) in places) {
            val (name, lat, lng) = place
            assertEquals(code, index.countryForCell(h3, cellAt(lat, lng)), name)
        }
    }

    @Test
    fun inlandAndNearBorderPlacesGetTheirOwnCountry() {
        val places = listOf(
            Triple("Kabul", 34.5553, 69.2075) to "AF",
            Triple("La Paz", -16.4897, -68.1193) to "BO",
            Triple("Ulaanbaatar", 47.8864, 106.9057) to "MN",
            Triple("Geneva", 46.2044, 6.1432) to "CH",
            Triple("Strasbourg", 48.5734, 7.7521) to "FR",
            Triple("Windsor", 42.3149, -83.0364) to "CA",
            Triple("Ciudad Juarez", 31.6904, -106.4245) to "MX",
            Triple("Johor Bahru", 1.4927, 103.7414) to "MY",
        )
        for ((place, code) in places) {
            val (name, lat, lng) = place
            assertEquals(code, index.countryForCell(h3, cellAt(lat, lng)), name)
        }
    }

    @Test
    fun aPointGetsTheCountryThatContainsIt() {
        assertEquals("GH", index.countryFor(5.6037, -0.1870), "Accra")
        assertEquals("FR", index.countryFor(48.5734, 7.7521), "Strasbourg")
        assertNull(index.countryFor(0.0, 0.0), "Gulf of Guinea")
    }

    @Test
    fun seaAndBorderCellsGetNoCountry() {
        assertNull(index.countryForCell(h3, cellAt(0.0, 0.0)), "Gulf of Guinea")
        // The Rhine bridge between Strasbourg and Kehl, where the river is the border.
        assertNull(index.countryForCell(h3, cellAt(48.5717, 7.8008)), "FR and DE")
        // A Basel cell by the French border. The coarser 0.01 degree file put it in FR.
        val basel = index.countryForCell(h3, "881f83836dfffff")
        assertTrue(basel == null || basel == "CH", "Basel got $basel")
        // A cell whose corners fall in two countries never guesses, wherever its centre is.
        val straddling = object : H3Grid by h3 {
            override fun cellToLatLng(cell: Long): LatLng = LatLng(30.0444, 31.2357) // Cairo, EG
            override fun cellToBoundary(cell: Long): List<LatLng> = listOf(LatLng(30.0444, 31.2357), LatLng(24.7136, 46.6753)) // Riyadh, SA
        }
        assertNull(index.countryForCell(straddling, "883e564a01fffff"))
    }
}
