package space.opensensor.files

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import space.opensensor.archive.ArchiveRecord
import space.opensensor.archive.StagedFile
import space.opensensor.settings.DetailLevel
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.awaitUntil
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** One button for the files at every level. Loose files and daily files are for Detailed. */
@OptIn(ExperimentalTestApi::class)
class SaveOrShareTest {
    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
    private val left = mutableListOf<String>()

    private val presenter = object : ExportPresenter {
        override suspend fun share(files: List<StagedFile>, kind: ShareKind): Boolean = true.also { left += "share" }
        override suspend fun save(file: StagedFile): Boolean = true.also { left += "save" }
    }

    @AfterTest
    fun tearDown() = scope.cancel()

    private fun page(level: DetailLevel, records: List<ArchiveRecord> = listOf(keptFile), test: suspend ComposeUiTest.(FilesController) -> Unit) = runComposeUiTest {
        val controller = archiveOf(scope, records)
        setContent { MaterialTheme { FilesScreen(controller, level, onOpenFileMetrics = { _, _ -> }, presenter = presenter) } }
        awaitContent()
        test(controller)
    }

    @Test
    fun simpleHasTheOneButtonAndNoMenu() = page(DetailLevel.SIMPLE) {
        onNodeWithText("Save or share").assertHasClickAction()
        onNodeWithContentDescription("More").assertDoesNotExist()
        onNodeWithContentDescription("Share ", substring = true).assertDoesNotExist()
    }

    @Test
    fun detailedKeepsTheLooseFiles() = page(DetailLevel.DETAILED) {
        onNodeWithText("Save or share").assertExists()
        onNodeWithContentDescription("Share ", substring = true).assertExists()
        onNodeWithContentDescription("More").performClick()
        awaitContent()
        onNodeWithText("Share 1 Parquet file").assertExists()
    }

    @Test
    fun aPageWithoutFilesHasNoButton() = page(DetailLevel.SIMPLE, emptyList()) { onNodeWithText("Save or share").assertDoesNotExist() }

    /** The file of this page cannot be read, so the app asks about a track before a zip is made. */
    private fun asksFirst(way: String) = page(DetailLevel.SIMPLE) { controller ->
        onNodeWithText("Save or share").performClick()
        awaitContent()
        onNodeWithText("1 file, 1.5 KB, in one zip.").assertExists()
        onNodeWithText(way).performClick()
        awaitUntil { controller.state.value.trackQuestion != null }
        awaitContent()
        onNodeWithText("These files may hold a track").assertExists()
        onNodeWithText("Cancel").performClick()
        awaitUntil { !controller.state.value.exporting }
        awaitContent()
        assertEquals(emptyList(), left)
        onNodeWithText("Save or share").assertExists()
    }

    @Test fun savingAsksAboutATrackFirst() = asksFirst("Save")

    @Test fun sharingAsksAboutATrackFirst() = asksFirst("Share")

    @Test
    fun cancelLeavesEverythingAsItIs() = page(DetailLevel.SIMPLE) { controller ->
        onNodeWithText("Save or share").performClick()
        awaitContent()
        onNodeWithText("Cancel").performClick()
        awaitContent()
        onNodeWithText("Cancel").assertDoesNotExist()
        assertEquals(false, controller.state.value.exporting)
    }
}
