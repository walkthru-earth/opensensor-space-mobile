package space.opensensor.files

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlinx.coroutines.flow.MutableStateFlow
import space.opensensor.data.ManifestState
import space.opensensor.data.SyncProgress
import space.opensensor.settings.DetailLevel
import space.opensensor.uitest.awaitContent
import kotlin.test.Test

/** The sync card of Files says that the list is read, once, and shows no count before it is known. */
@OptIn(ExperimentalTestApi::class)
class SyncListingCardTest {
    private val listing = "Reading the file list…"

    private fun ComposeUiTest.movingBars(n: Int) =
        onAllNodes(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate), useUnmergedTree = true).assertCountEquals(n)

    /** The clock stands still for the moving bar, so words that arrive late need a further step to show. */
    private suspend fun ComposeUiTest.settle() = repeat(3) {
        awaitContent()
        mainClock.advanceTimeBy(500)
    }

    @Test
    fun theCountWaitsForTheFileList() = runComposeUiTest {
        mainClock.autoAdvance = false
        val progress = MutableStateFlow(SyncProgress(running = true))
        // The device input carries no counts on Android, only the progress flow does.
        val device = DeviceFiles(ready = true, manifest = ManifestState.Loading(null), plan = null, sync = SyncProgress(running = true))
        var controller: FilesController? = null
        setContent {
            val scope = rememberCoroutineScope()
            val c = controller ?: archiveOf(scope, emptyList()).also { controller = it }
            MaterialTheme { FilesScreen(c, DetailLevel.DETAILED, onOpenFileMetrics = { _, _ -> }, device = device, progress = progress) }
        }
        settle()
        onAllNodesWithText(listing, useUnmergedTree = true).assertCountEquals(1)
        onAllNodesWithText("of 0 files", substring = true, useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("0 B of 0 B", useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("/s", substring = true, useUnmergedTree = true).assertCountEquals(0)
        movingBars(1)
        onNodeWithText("Stop").assertIsEnabled()

        progress.value = SyncProgress(running = true, filesTotal = 53, bytesTotal = 1_000)
        settle()
        onAllNodesWithText(listing, useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("of 53 files", substring = true, useUnmergedTree = true).assertCountEquals(1)
        movingBars(0)
        onNodeWithText("Stop").assertIsEnabled()
    }
}
