package space.opensensor.designsystem

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import space.opensensor.family.air.QcFlags
import space.opensensor.uitest.awaitContent
import kotlin.test.Test

/** A suspect reading and a humidity note have lines of their own, and a reading with neither has none. */
@OptIn(ExperimentalTestApi::class)
class QcFlagLineTest {
    private val note = "Humidity above the recommended range"

    private suspend fun ComposeUiTest.show(flags: Int) {
        setContent { OpenSensorTheme { QcFlagLine(flags) } }
        awaitContent()
    }

    @Test
    fun aNoteTellsWhatTheMakerRecommendsAndNeverSaysSuspect() = runComposeUiTest {
        show(QcFlags.HUMIDITY_ABOVE_RECOMMENDED)
        onNodeWithText("Flagged as suspect").assertDoesNotExist()
        onNodeWithText(note).assertExists()
        onNodeWithContentDescription("More about $note").performClick()
        awaitContent()
        onNodeWithText("The maker recommends 20 to 80 percent humidity for this sensor. Readings above that are kept and count in every average.").assertExists()
    }

    @Test
    fun aFanWarningIsSuspectAndListsItsReason() = runComposeUiTest {
        show(QcFlags.FAN_SPEED)
        onNodeWithText(note).assertDoesNotExist()
        onNodeWithContentDescription("More about Flagged as suspect").performClick()
        awaitContent()
        onNodeWithText("The sensor reports that its fan runs too fast or too slow", substring = true).assertExists()
    }

    @Test
    fun bothShowTogether() = runComposeUiTest {
        show(QcFlags.PM25_ABOVE_PM10 or QcFlags.HUMIDITY_ABOVE_RECOMMENDED)
        onNodeWithText("Flagged as suspect").assertExists()
        onNodeWithText(note).assertExists()
    }

    @Test
    fun noFlagShowsNoLineAndNeverAPass() = runComposeUiTest {
        show(QcFlags.NONE)
        onNodeWithText("Flagged as suspect").assertDoesNotExist()
        onNodeWithText(note).assertDoesNotExist()
    }
}
