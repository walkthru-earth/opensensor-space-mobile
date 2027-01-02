package space.opensensor.files

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import space.opensensor.data.ManifestState
import space.opensensor.data.SyncProgress
import space.opensensor.data.protocol.Frame
import space.opensensor.data.sync.FileOutcome
import space.opensensor.settings.DetailLevel
import space.opensensor.uitest.awaitContent
import kotlin.test.Test
import kotlin.test.assertEquals

/** With no list read, Files asks for a connection only while there is none. */
@OptIn(ExperimentalTestApi::class)
class FilesHintTest {
    private val connect = "Connect first"
    private val refresh = "Tap Refresh to read the file list."
    private val away = DeviceFiles(ready = false, manifest = ManifestState.Idle, plan = null, sync = SyncProgress())

    private fun ComposeUiTest.show(level: DetailLevel, device: () -> DeviceFiles, onAction: (DeviceFilesAction) -> Unit = {}) {
        var controller: FilesController? = null
        setContent {
            val scope = rememberCoroutineScope()
            val c = controller ?: archiveOf(scope, emptyList()).also { controller = it }
            MaterialTheme { FilesScreen(c, level, onOpenFileMetrics = { _, _ -> }, device = device(), idleHint = connect, onDeviceAction = onAction) }
        }
    }

    @Test
    fun aConnectedSensorIsNotAskedToConnect() = runComposeUiTest {
        var device by mutableStateOf(away)
        show(DetailLevel.DETAILED, { device })
        awaitContent()
        onAllNodesWithText(connect).assertCountEquals(1)
        onAllNodesWithText(refresh).assertCountEquals(0)

        device = device.copy(ready = true)
        awaitContent()
        onAllNodesWithText(connect).assertCountEquals(0)
        onAllNodesWithText(refresh).assertCountEquals(1)
        onNodeWithContentDescription("Refresh list").assertIsEnabled()
    }

    /** One word at Simple. Sync reads the list and copies what is missing. */
    @Test
    fun simpleHasSyncInPlaceOfRefresh() = runComposeUiTest {
        var device by mutableStateOf(away)
        val actions = mutableListOf<DeviceFilesAction>()
        show(DetailLevel.SIMPLE, { device }, actions::add)
        awaitContent()
        onAllNodesWithText("Sync").assertCountEquals(0)

        device = device.copy(ready = true)
        awaitContent()
        onAllNodesWithText(refresh).assertCountEquals(0)
        onAllNodesWithContentDescription("Refresh list").assertCountEquals(0)
        onNodeWithText("Sync").performClick()
        assertEquals(listOf<DeviceFilesAction>(DeviceFilesAction.SyncAll), actions)
    }

    /** A list that was read once must not be the last word, as the sensor goes on writing files. */
    @Test
    fun simpleKeepsSyncAfterAListWasRead() = runComposeUiTest {
        val read = ManifestState.Loaded(emptyList(), Frame.ListEnd(0, 0, 0, 0), 1_000)
        var device by mutableStateOf(away.copy(ready = true, manifest = read))
        show(DetailLevel.SIMPLE, { device })
        awaitContent()
        onAllNodesWithText("Sync").assertCountEquals(1)

        device = device.copy(manifest = ManifestState.Error("LIST_FAILED", read))
        awaitContent()
        onAllNodesWithText("Sync").assertCountEquals(1)

        device = device.copy(sync = SyncProgress(running = true))
        awaitContent()
        onAllNodesWithText("Sync").assertCountEquals(0)
    }

    /** A sync that went well leaves no second card with the same news. */
    @Test
    fun aFinishedSyncLeavesNoCard() = runComposeUiTest {
        val sync = SyncProgress(filesDone = 2, filesTotal = 2, outcomes = listOf(FileOutcome.Synced("a", 100, "sha")), finishedAtEpochMs = 1_000)
        show(DetailLevel.DETAILED, { away.copy(ready = true, sync = sync) })
        awaitContent()
        onAllNodesWithText("last sync", ignoreCase = true).assertCountEquals(0)
        onAllNodesWithText("of 2 files", substring = true, useUnmergedTree = true).assertCountEquals(0)
    }
}
