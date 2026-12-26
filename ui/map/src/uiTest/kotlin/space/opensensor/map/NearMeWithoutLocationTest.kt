package space.opensensor.map

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.v2.runComposeUiTest
import org.maplibre.compose.map.rememberMapState
import space.opensensor.permissions.AccessKind
import space.opensensor.permissions.RuntimeAccess
import space.opensensor.uitest.awaitContent
import kotlin.test.Test

/** A device without a location service has no location after a granted tap, and the button says so. */
@OptIn(ExperimentalTestApi::class)
class NearMeWithoutLocationTest {
    private fun announced(recenter: Int, expected: SemanticsMatcher) = runComposeUiTest {
        setContent {
            MaterialTheme {
                NearMeButton(NearMe(null, recenter, RuntimeAccess(AccessKind.APPROX_LOCATION)) {}, rememberMapState(), { _, _ -> null })
            }
        }
        awaitContent()
        onNodeWithContentDescription("Near me").assert(expected)
    }

    @Test
    fun aTapWithoutALocationServiceIsAnnouncedAsAMiss() =
        announced(recenter = 1, SemanticsMatcher.keyIsDefined(SemanticsProperties.StateDescription))

    @Test
    fun nothingIsAnnouncedBeforeTheFirstTap() =
        announced(recenter = 0, SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
}
