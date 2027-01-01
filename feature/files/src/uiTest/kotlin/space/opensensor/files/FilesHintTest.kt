package space.opensensor.files

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.v2.runComposeUiTest
import space.opensensor.data.ManifestState
import space.opensensor.data.SyncProgress
import space.opensensor.settings.DetailLevel
import space.opensensor.uitest.awaitContent
import kotlin.test.Test

/** With no list read, Files asks for a connection only while there is none. */
@OptIn(ExperimentalTestApi::class)
class FilesHintTest {
    @Test
    fun aConnectedSensorIsNotAskedToConnect() = runComposeUiTest {
        val connect = "Connect first"
        val refresh = "Tap Refresh to read the file list."
        var device by mutableStateOf(DeviceFiles(ready = false, manifest = ManifestState.Idle, plan = null, sync = SyncProgress()))
        var controller: FilesController? = null
        setContent {
            val scope = rememberCoroutineScope()
            val c = controller ?: archiveOf(scope, emptyList()).also { controller = it }
            MaterialTheme { FilesScreen(c, DetailLevel.SIMPLE, onOpenFileMetrics = { _, _ -> }, device = device, idleHint = connect) }
        }
        awaitContent()
        onAllNodesWithText(connect).assertCountEquals(1)
        onAllNodesWithText(refresh).assertCountEquals(0)

        device = device.copy(ready = true)
        awaitContent()
        onAllNodesWithText(connect).assertCountEquals(0)
        onAllNodesWithText(refresh).assertCountEquals(1)
        onNodeWithContentDescription("Refresh list").assertIsEnabled()
    }
}
