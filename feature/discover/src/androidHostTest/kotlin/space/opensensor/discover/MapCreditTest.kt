package space.opensensor.discover

import org.w3c.dom.Element
import space.opensensor.map.searchMapInfo
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The bundled place search reads GeoNames under CC BY 4.0, so both maps credit it in their map
 * info, in English and Arabic. Discover lists the `:ui:map` credit with its place search, the area
 * picker of `:ui:map` lists the same line.
 */
class MapCreditTest {
    private fun catalogue(path: String): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(path))
        val nodes = doc.getElementsByTagName("string")
        return (0 until nodes.length).map { nodes.item(it) as Element }.associate { it.getAttribute("name") to it.textContent }
    }

    private fun assertCredit(text: String?, where: String) {
        // CC BY 4.0 section 3(a), the creator, the licence link, the warranty notice and a modified note.
        assertTrue(text != null && "GeoNames" in text && "CC BY 4.0" in text && "creativecommons.org/licenses/by/4.0" in text, "GeoNames credit in $where")
    }

    @Test
    fun discoverMapInfoCreditsGeoNames() {
        val key = searchMapInfo().map { it.key }.single { it == "map_info_geonames" }
        for (folder in listOf("values", "values-ar")) {
            assertCredit(catalogue("../../ui/map/src/commonMain/composeResources/$folder/strings.xml")[key], "Discover $folder")
        }
    }

    @Test
    fun pickerMapInfoCreditsGeoNames() {
        // pickerMapInfo always lists map_info_geonames, checked by MapStylesTest in :ui:map.
        for (folder in listOf("values", "values-ar")) {
            assertCredit(catalogue("../../ui/map/src/commonMain/composeResources/$folder/strings.xml")["map_info_geonames"], "picker $folder")
        }
    }

    @Test
    fun theCreditsSayModifiedAsIsAndNaturalEarth() {
        val en = catalogue("../../ui/map/src/commonMain/composeResources/values/strings.xml")
        val geonames = en["map_info_geonames"].orEmpty()
        assertTrue("modified" in geonames && "as is" in geonames && "without warranty" in geonames, geonames)
        assertEquals("Made with Natural Earth. Free vector and raster map data @ naturalearthdata.com.", en["map_info_naturalearth"])
        assertTrue("naturalearthdata.com" in catalogue("../../ui/map/src/commonMain/composeResources/values-ar/strings.xml")["map_info_naturalearth"].orEmpty())
    }
}
