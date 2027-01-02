package space.opensensor.files

import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import space.opensensor.archive.ArchiveRecord
import space.opensensor.archive.StagedFile
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.uitest.Phone
import space.opensensor.uitest.PhonePage
import space.opensensor.uitest.SidePhones
import space.opensensor.uitest.SmallPhones
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The question where the zip goes can be read and answered on a small phone, on its side, in Arabic and at the largest text. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SaveOrShareLayoutTest {
    private object Nowhere : ExportPresenter {
        override suspend fun share(files: List<StagedFile>, kind: ShareKind): Boolean = true
        override suspend fun save(file: StagedFile): Boolean = true
    }

    private val files = (1..1234).map { ArchiveRecord("t", "data_$it.parquet", 913_000, 1, "", syncedAtEpochMs = 1, sourceDevice = "test") }

    private fun page(phone: Phone) = PhonePage(phone) {
        val controller = remember { FilesController(CoroutineScope(Dispatchers.Unconfined), EmptyArchive, EmptyArchive, EmptyArchive, owner = flowOf(null)) }
        OpenSensorTheme { SaveOrShare(FilesState(records = files), controller, Nowhere) }
    }

    @Test
    fun everyWordAndEveryButtonFits() {
        for (phone in SmallPhones + SidePhones + Phone(width = 1280, height = 800)) {
            page(phone).use { page ->
                assertEquals(emptyList(), page.cutTexts(), "$phone")
                page.tap(page.nodes(merged = true).single { it.config.contains(SemanticsActions.OnClick) }.boundsInRoot.center)
                val sheet = checkNotNull(page.sheet) { "$phone, no question opened" }
                val nodes = page.nodes(window = sheet)
                for (node in nodes) {
                    val layouts = mutableListOf<TextLayoutResult>()
                    node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
                    val layout = layouts.firstOrNull() ?: continue
                    val cut = layout.didOverflowHeight || (0 until layout.lineCount).any { layout.isLineEllipsized(it) }
                    assertTrue(!cut, "$phone, '${layout.layoutInput.text}' is cut")
                    val x = node.positionInRoot + Offset(node.size.width.toFloat(), 0f)
                    assertTrue(node.positionInRoot.x >= 0 && x.x <= sheet.width, "$phone, '${layout.layoutInput.text}' leaves the question")
                }
                // Save and Share can be scrolled to, and Cancel is always there.
                val buttons = page.nodes(merged = true, window = sheet).filter { it.config.contains(SemanticsActions.OnClick) && it.config.getOrNull(SemanticsProperties.Text) != null }
                assertEquals(3, buttons.size, "$phone")
                // A text button is lower than its touch area, and what is scrolled away has no touch area.
                val heights = buttons.map { maxOf(it.size.height.toFloat(), it.touchBoundsInRoot.height) }
                assertTrue(heights.all { it >= 96f }, "$phone, a button is less than 48 dp high, $heights")
                assertTrue(nodes.any { it.config.contains(SemanticsActions.ScrollBy) }, "$phone, the words cannot be scrolled")
            }
        }
    }
}
