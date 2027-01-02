package space.opensensor.devices

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import space.opensensor.settings.DetailLevel
import kotlin.test.Test

/** The row of an open link shows no count of a running sync before its file list is read. */
@OptIn(ExperimentalTestApi::class)
class ActiveRowListingTest {
    private fun row(link: ActiveLink) =
        DeviceRow(link.id, link.name, thing = null, rssi = null, bonded = true, known = true, wifi = null, lastSeenMs = null, archive = null)

    @Test
    fun theCountWaitsForTheFileList() = runComposeUiTest {
        var link by mutableStateOf(ActiveLink(id = "a", name = "Balcony", phase = LinkPhase.CONNECTED, collecting = true))
        setContent { MaterialTheme { OwnSensorCard(row(link), DetailLevel.SIMPLE, onClick = {}, link = link) } }
        onNodeWithText("Reading the file list…", useUnmergedTree = true).assertExists()
        onNodeWithText("Syncing 0 of 0 files…", useUnmergedTree = true).assertDoesNotExist()

        link = link.copy(filesTotal = 53)
        waitForIdle()
        onNodeWithText("Reading the file list…", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithText("Syncing 0 of 53 files…", useUnmergedTree = true).assertExists()
    }

    @Test
    fun aLinkThatIsNotReadyReadsNoFileList() = runComposeUiTest {
        var link by mutableStateOf(ActiveLink(id = "a", name = "Balcony", phase = LinkPhase.CONNECTING, collecting = true))
        setContent { MaterialTheme { OwnSensorCard(row(link), DetailLevel.SIMPLE, onClick = {}, link = link) } }
        for (phase in LinkPhase.entries - LinkPhase.CONNECTED) {
            link = link.copy(phase = phase)
            waitForIdle()
            onNodeWithText("Reading the file list…", useUnmergedTree = true).assertDoesNotExist()
            onNodeWithText("Syncing 0 of 0 files…", useUnmergedTree = true).assertDoesNotExist()
        }

        link = link.copy(phase = LinkPhase.RECONNECTING, filesDone = 12, filesTotal = 53)
        waitForIdle()
        onNodeWithText("Reconnecting, 12 of 53…", useUnmergedTree = true).assertExists()
    }
}
