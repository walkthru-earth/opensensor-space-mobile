package space.opensensor.files

import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import space.opensensor.archive.ArchiveIndex
import space.opensensor.archive.ArchiveKey
import space.opensensor.archive.ArchiveRecord
import space.opensensor.archive.ArchiveStore
import space.opensensor.archive.ExportRun
import space.opensensor.archive.ExportSpace
import space.opensensor.archive.PartialMeta
import space.opensensor.archive.PartialWriter
import space.opensensor.data.ManifestState
import space.opensensor.data.SyncProgress
import space.opensensor.data.history.parquet.ByteReader
import space.opensensor.data.protocol.Frame
import space.opensensor.data.sync.SyncPlanner
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.settings.DetailLevel
import space.opensensor.uitest.Phone
import space.opensensor.uitest.PhonePage
import space.opensensor.uitest.SidePhones
import space.opensensor.uitest.SmallPhones
import kotlin.test.assertTrue

/** An archive, its index and its export space with nothing in them. */
internal object EmptyArchive : ArchiveStore, ArchiveIndex, ExportSpace {
    override suspend fun partialLengths(thing: String): Map<String, Long> = emptyMap()
    override suspend fun openPartial(key: ArchiveKey, meta: PartialMeta): PartialWriter = error("read only")
    override suspend fun discardPartial(key: ArchiveKey) = error("read only")
    override suspend fun exists(key: ArchiveKey): Boolean = false
    override suspend fun reader(key: ArchiveKey, partial: Boolean): ByteReader = error("no file is read")
    override suspend fun commit(key: ArchiveKey) = error("read only")
    override suspend fun listFinal(thing: String?): List<ArchiveKey> = emptyList()
    override fun observeAll(): Flow<List<ArchiveRecord>> = flowOf(emptyList())
    override fun observeThing(thing: String): Flow<List<ArchiveRecord>> = flowOf(emptyList())
    override suspend fun get(key: ArchiveKey): ArchiveRecord? = null
    override suspend fun put(record: ArchiveRecord) = error("read only")
    override suspend fun remove(key: ArchiveKey) = error("read only")
    override suspend fun unindexed(limit: Int): List<ArchiveRecord> = emptyList()
    override suspend fun timeline(thing: String, fromNs: Long, toNs: Long): List<ArchiveRecord> = emptyList()
    override suspend fun indexedForThing(thing: String): List<ArchiveRecord> = emptyList()
    override suspend fun things(): List<String> = emptyList()
    override fun freeBytes(): Long? = null
    override fun newRun(): ExportRun = error("no export")
}

/** Sync all floats over the files, stays inside the page with its long label, and the last file scrolls clear of it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SyncAllButtonTest {
    private val thing = "53315f5f-cb85-4d8d-b623-d56266084189"

    /** More than a thousand files, so the label of the button is about as long as it gets. */
    private val listed = (1..28).flatMap { day ->
        (0 until 48).map { half ->
            val slot = "${(half / 2).toString().padStart(2, '0')}${if (half % 2 == 0) "00" else "30"}"
            Frame.File(913_000, "thing=$thing/year=2026/month=11/day=${day.toString().padStart(2, '0')}/data_$slot.parquet")
        }
    }

    private fun page(phone: Phone, level: DetailLevel = DetailLevel.SIMPLE) = PhonePage(phone) {
        val controller = remember { FilesController(CoroutineScope(Dispatchers.Unconfined), EmptyArchive, EmptyArchive, EmptyArchive, owner = flowOf(thing)) }
        val device = remember {
            DeviceFiles(
                ready = true,
                manifest = ManifestState.Loaded(listed, Frame.ListEnd(count = listed.size.toLong(), partials = 0, sdKib = 30_000_000, sdUsedKib = 3_000), atEpochMs = 1),
                plan = SyncPlanner.plan(thing, listed, archived = emptyList()),
                sync = SyncProgress(),
            )
        }
        OpenSensorTheme { FilesScreen(controller, level, onOpenFileMetrics = { _, _ -> }, device = device) }
    }

    /** The button, the only one with the number of every file in it. */
    private fun PhonePage.button(): Rect = nodes(merged = true).single { node ->
        node.config.contains(SemanticsActions.OnClick) && node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { listed.size.toString() in it.text.replace(",", "") }
    }.boundsInRoot

    @Test
    fun theButtonKeepsInsideThePage() {
        for (phone in SmallPhones + SidePhones) {
            page(phone).use { page ->
                val node = page.nodes(merged = true).single { it.boundsInRoot == page.button() && it.config.contains(SemanticsActions.OnClick) }
                val left = node.positionInRoot.x
                val right = left + node.size.width
                assertTrue(left >= 32f && right <= page.width - 32f, "$phone, the button runs from $left to $right px of ${page.width}")
                assertTrue(page.cutTexts().isEmpty(), "$phone\n${page.cutTexts().joinToString("\n")}")
            }
        }
    }

    @Test
    fun theLastFileScrollsClearOfTheButton() {
        for (phone in SmallPhones) {
            page(phone).use { page ->
                page.nodes().first { it.config.contains(SemanticsActions.ScrollToIndex) }.let { list ->
                    list.config[SemanticsActions.ScrollToIndex].action?.invoke(list.config[SemanticsProperties.CollectionInfo].rowCount.coerceAtLeast(1) - 1)
                }
                page.settle()
                page.scrollToEnd()
                val button = page.button()
                // Every text but the label of the button, which has the number of all files in it.
                val last = page.nodes().filter { node ->
                    val text = node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString { it.text }
                    text.isNotBlank() && node.boundsInRoot.height > 0 && listed.size.toString() !in text.replace(",", "")
                }.maxBy { it.boundsInRoot.bottom }
                assertTrue(last.boundsInRoot.bottom <= button.top, "$phone, the last file ${last.boundsInRoot} is under the button $button")
            }
        }
    }
}
