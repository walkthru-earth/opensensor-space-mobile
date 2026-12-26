package space.opensensor.map

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.awaitUntil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The matches of an open search show at least one whole touch target, or none (#114). */
@OptIn(ExperimentalTestApi::class)
class PlaceMatchesFitTest {
    private val match = SemanticsMatcher("a match") { SemanticsActions.OnClick in it.config && SemanticsActions.SetText !in it.config && SemanticsProperties.Text in it.config }
    private val field = SemanticsMatcher("search field") { SemanticsActions.SetText in it.config }

    @Test
    fun matchesShowAWholeTouchTargetOrNone() = runComposeUiTest {
        var height by mutableStateOf(400)
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                OpenSensorTheme(darkTheme = false, reduceMotion = true) {
                    Box(Modifier.requiredSize(360.dp, height.dp)) { PlaceSearchField(open = true, onOpenChange = {}, onPlace = {}) }
                }
            }
        }
        awaitContent()
        onNode(field).performTextInput("Accra")
        awaitUntil { onAllNodes(match).fetchSemanticsNodes().isNotEmpty() }
        val under = onNode(field).fetchSemanticsNode().size.height
        val shown = (44..60).filter { left ->
            height = under + left
            awaitContent()
            val there = onAllNodes(match).fetchSemanticsNodes().any { it.layoutInfo.isPlaced }
            if (there) {
                val seen = onAllNodes(match).fetchSemanticsNodes().first().boundsInRoot
                assertTrue(seen.height >= 48f, "$left dp under the field show $seen of a match")
            }
            there
        }
        // The gap over the matches and the inset of their list are 4 dp each.
        assertEquals((56..60).toList(), shown)
    }
}
