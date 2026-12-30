package space.opensensor.map

import androidx.compose.ui.graphics.Color
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import space.opensensor.designsystem.BrandDarkScheme
import space.opensensor.designsystem.BrandLightScheme
import space.opensensor.designsystem.FloatingControl
import space.opensensor.designsystem.contrastRatio
import space.opensensor.designsystem.relativeLuminance
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The cell picker's focus outline reaches 3:1 (WCAG 2.2 SC 1.4.11, non-text contrast) on the land,
 * the water and the background of the bundled basemap of its theme, and on the offline paper.
 */
class FocusContrastTest {
    /**
     * The `fill-color` or `background-color` of the layer [id] in the bundled style [flavour], read
     * from that layer's own paint, so a layer without a plain colour fails instead of borrowing the
     * next layer's.
     */
    private fun layerColour(flavour: String, id: String): Color {
        val style = Json.parseToJsonElement(File("src/commonMain/composeResources/files/basemap/$flavour.json").readText()).jsonObject
        val layers = style.getValue("layers").jsonArray.map { it.jsonObject }.filter { it["id"]?.jsonPrimitive?.content == id }
        assertEquals(1, layers.size, "layers named $id in $flavour")
        val paint = assertNotNull(layers.single()["paint"]?.jsonObject, "no paint for $id in $flavour")
        val colour = assertNotNull((paint["fill-color"] ?: paint["background-color"]) as? JsonPrimitive, "no plain colour for $id in $flavour").content
        val hex = assertNotNull(Regex("#([0-9a-fA-F]{6})").matchEntire(colour), "$id in $flavour is $colour, not #rrggbb").groupValues[1]
        return Color(0xFF000000 or hex.toLong(16))
    }

    @Test
    fun aMapIsCoveredInTheBackgroundOfItsBasemap() {
        for (flavour in listOf("light", "dark")) {
            val style = File("src/commonMain/composeResources/files/basemap/$flavour.json").readText()
            assertEquals(layerColour(flavour, "background"), MapStyles.ground(style), flavour)
        }
    }

    private fun grounds(flavour: String) = listOf("background", "earth", "water").associateWith { layerColour(flavour, it) }

    @Test
    fun theFocusReachesThreeToOneOnLandWaterAndPaperOfItsTheme() {
        for ((dark, flavour, paper) in listOf(Triple(false, "light", BrandLightScheme.surfaceContainerLow), Triple(true, "dark", BrandDarkScheme.surfaceContainerLow))) {
            val focus = FloatingControl.focused(dark)
            for ((name, ground) in grounds(flavour) + ("paper" to paper)) {
                val ratio = contrastRatio(focus, ground)
                assertTrue(ratio >= 3.0, "focus $focus on $flavour $name $ground is $ratio")
            }
        }
    }

    /** Why the token has two values, one colour cannot reach 3:1 on both waters. */
    @Test
    fun noSingleColourReachesThreeToOneOnBothWaters() {
        val lightWater = relativeLuminance(layerColour("light", "water"))
        val darkWater = relativeLuminance(layerColour("dark", "water"))
        val darkest = 3 * (darkWater + 0.05) - 0.05
        val lightest = (lightWater + 0.05) / 3 - 0.05
        assertTrue(darkest > lightest, "a luminance from $darkest up and $lightest down")
    }
}
