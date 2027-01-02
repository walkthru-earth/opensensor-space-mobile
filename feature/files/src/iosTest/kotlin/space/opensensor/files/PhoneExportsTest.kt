package space.opensensor.files

import androidx.compose.ui.test.ComposeUiTest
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

/** Files on a phone offers its exports, each from its level, and says that a file was synced. The web app does neither (`FilesWebTest`). */
@OptIn(ExperimentalTestApi::class)
class PhoneExportsTest {
    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)

    @AfterTest
    fun tearDown() = scope.cancel()

    private fun page(level: DetailLevel, test: suspend ComposeUiTest.() -> Unit) = runComposeUiTest {
        val controller = archiveOf(scope, listOf(keptFile))
        setContent { OpenSensorTheme { FilesScreen(controller, level, onOpenFileMetrics = { _, _ -> }) } }
        awaitContent()
        test()
    }

    @Test
    fun aKeptFileLeavesThroughTheOneButton() = page(DetailLevel.SIMPLE) {
        onNodeWithText("synced and checked", substring = true).assertExists()
        onNodeWithText("Save or share").performClick()
        awaitContent()
        for (way in listOf("Save", "Share")) onNodeWithText(way).assertExists()
    }

    @Test
    fun detailedSharesOneFileAndAllLooseFiles() = page(DetailLevel.DETAILED) {
        onNodeWithContentDescription("Share ", substring = true).assertExists()
        onNodeWithContentDescription("More").performClick()
        awaitContent()
        onNodeWithText("Share 1 Parquet file").assertExists()
    }
}
