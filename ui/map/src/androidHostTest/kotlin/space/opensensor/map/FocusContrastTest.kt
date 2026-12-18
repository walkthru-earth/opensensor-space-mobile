package space.opensensor.map

import androidx.compose.ui.graphics.Color
import space.opensensor.designsystem.BrandDarkScheme
import space.opensensor.designsystem.BrandLightScheme
import space.opensensor.designsystem.FloatingControl
import space.opensensor.designsystem.contrastRatio
import space.opensensor.designsystem.relativeLuminance
import java.io.File
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The cell picker's focus outline reaches 3:1 (WCAG 2.2 SC 1.4.11, non-text contrast) on the land,
 * the water and the background of the bundled basemap of its theme, and on the offline paper.
 */
class FocusContrastTest {
    /** The `fill-color` or `background-color` of the layer [id] in the bundled style [flavour]. */
    private fun layerColour(flavour: String, id: String): Color {
        val style = File("src/commonMain/composeResources/files/basemap/$flavour.json").readText()
        val start = style.indexOf("\"id\":\"$id\"")
        assertTrue(start >= 0, "no layer $id in $flavour")
        val hex = assertNotNull(Regex(""""(?:fill|background)-color":"#([0-9a-fA-F]{6})"""").find(style, start), "no colour for $id").groupValues[1]
        return Color(0xFF000000 or hex.toLong(16))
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
