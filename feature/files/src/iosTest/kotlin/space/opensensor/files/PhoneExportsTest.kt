package space.opensensor.files

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.settings.DetailLevel
import space.opensensor.uitest.awaitContent
import kotlin.test.AfterTest
import kotlin.test.Test

/** Files on a phone offers every export and says that a file was synced. The web app does neither (`FilesWebTest`). */
@OptIn(ExperimentalTestApi::class)
class PhoneExportsTest {
    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)

    @AfterTest
    fun tearDown() = scope.cancel()

    @Test
    fun theMenuAndTheRowShareAKeptFile() = runComposeUiTest {
        val controller = archiveOf(scope, listOf(keptFile))
        setContent { OpenSensorTheme { FilesScreen(controller, DetailLevel.SIMPLE, onOpenFileMetrics = { _, _ -> }) } }
        awaitContent()
        onNodeWithText("synced and checked", substring = true).assertExists()
        onNodeWithContentDescription("Share ", substring = true).assertExists()
        onNodeWithContentDescription("More").performClick()
        awaitContent()
        for (item in listOf("Share archive as zip", "Save zip to…", "Share 1 Parquet file")) onNodeWithText(item).assertExists()
    }
}
