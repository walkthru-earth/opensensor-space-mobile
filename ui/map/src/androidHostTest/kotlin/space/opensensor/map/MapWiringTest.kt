package space.opensensor.map

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/** [BaseMap] needs a real engine to run, so this reads its source. */
class MapWiringTest {
    @Test
    fun everyMapHasTheFirstFrameCover() {
        val source = File("src/commonMain/kotlin/space/opensensor/map/BaseMap.kt").readText()
        val call = source.substringAfter("    MaplibreMap(\n", "").substringBefore("\n    )\n")
        assertTrue("overlay = { FirstFrameCover(state) }," in call, "BaseMap does not cover its MaplibreMap")
    }

    @Test
    fun aMapOnAndroidIsCovered() = assertTrue(mapOpensBlack)
}
