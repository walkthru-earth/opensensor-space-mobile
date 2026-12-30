package space.opensensor.devices

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test

/** The row of an open link shows no count of a running sync before its file list is read. */
@OptIn(ExperimentalTestApi::class)
class ActiveRowListingTest {
    @Test
    fun theCountWaitsForTheFileList() = runComposeUiTest {
        var link by mutableStateOf(ActiveLink(id = "a", name = "Balcony", phase = LinkPhase.CONNECTED, collecting = true))
        setContent { MaterialTheme { ActiveRow(link, onClick = {}) } }
        onNodeWithText("Reading the file list…", useUnmergedTree = true).assertExists()
        onNodeWithText("Collecting 0 of 0 files", useUnmergedTree = true).assertDoesNotExist()

        link = link.copy(filesTotal = 53)
        waitForIdle()
        onNodeWithText("Reading the file list…", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithText("Collecting 0 of 53 files", useUnmergedTree = true).assertExists()
    }

    @Test
    fun aLinkThatIsNotReadyReadsNoFileList() = runComposeUiTest {
        var link by mutableStateOf(ActiveLink(id = "a", name = "Balcony", phase = LinkPhase.CONNECTING, collecting = true))
        setContent { MaterialTheme { ActiveRow(link, onClick = {}) } }
        for (phase in LinkPhase.entries - LinkPhase.CONNECTED) {
            link = link.copy(phase = phase)
            waitForIdle()
            onNodeWithText("Reading the file list…", useUnmergedTree = true).assertDoesNotExist()
            onNodeWithText("Collecting 0 of 0 files", useUnmergedTree = true).assertDoesNotExist()
        }

        link = link.copy(phase = LinkPhase.RECONNECTING, filesDone = 12, filesTotal = 53)
        waitForIdle()
        onNodeWithText("Collecting 12 of 53 files", useUnmergedTree = true).assertExists()
    }
}
