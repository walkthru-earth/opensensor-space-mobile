package space.opensensor.files

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import space.opensensor.uitest.awaitContent
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class TrackDialogTest {
    private val answers = mutableListOf<Boolean>()

    @Test
    fun aKnownTrackIsSaidPlainly() = runComposeUiTest {
        setContent { MaterialTheme { TrackDialog(TrackQuestion.HOLDS, answers::add) } }
        awaitContent()
        onNodeWithText("These files hold a track").assertExists()
        onNodeWithText("Cancel").performClick()
        assertEquals(listOf(false), answers)
    }

    @Test
    fun anUnknownOneIsSaidAsAPossibility() = runComposeUiTest {
        setContent { MaterialTheme { TrackDialog(TrackQuestion.MAY_HOLD, answers::add) } }
        awaitContent()
        onNodeWithText("These files may hold a track").assertExists()
        onNodeWithText("They may show where a person was and when.", substring = true).assertExists()
        onNodeWithText("Continue").performClick()
        assertEquals(listOf(true), answers)
    }
}
