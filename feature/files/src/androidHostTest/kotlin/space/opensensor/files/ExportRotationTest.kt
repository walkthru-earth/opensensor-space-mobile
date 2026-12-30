package space.opensensor.files

import android.content.Intent
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import space.opensensor.archive.ArchiveIndex
import space.opensensor.archive.ArchiveKey
import space.opensensor.archive.ArchiveRecord
import space.opensensor.archive.ArchiveStore
import space.opensensor.archive.ExportRun
import space.opensensor.archive.ExportSpace
import space.opensensor.archive.PartialMeta
import space.opensensor.archive.PartialWriter
import space.opensensor.data.history.parquet.ByteArrayReader
import space.opensensor.data.history.parquet.ByteReader
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The controller outlives the activity, so a question can stay open through a rotation. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExportRotationTest {
    private val scope = CoroutineScope(Dispatchers.Main.immediate + Job())

    private val bytes = recorded("moving")
    private val record = ArchiveRecord("s", "thing=s/year=2026/month=09/day=17/data_0900.parquet", bytes.size.toLong(), 1, "x", syncedAtEpochMs = 1, sourceDevice = "s")

    private val store = object : ArchiveStore {
        override suspend fun partialLengths(thing: String): Map<String, Long> = emptyMap()
        override suspend fun openPartial(key: ArchiveKey, meta: PartialMeta): PartialWriter = error("read only")
        override suspend fun discardPartial(key: ArchiveKey) = error("read only")
        override suspend fun exists(key: ArchiveKey): Boolean = true
        override suspend fun reader(key: ArchiveKey, partial: Boolean): ByteReader = ByteArrayReader(bytes)
        override suspend fun commit(key: ArchiveKey) = error("read only")
        override suspend fun listFinal(thing: String?): List<ArchiveKey> = listOf(record.key)
    }

    private val index = object : ArchiveIndex {
        override fun observeAll(): Flow<List<ArchiveRecord>> = flowOf(listOf(record))
        override fun observeThing(thing: String): Flow<List<ArchiveRecord>> = observeAll()
        override suspend fun get(key: ArchiveKey): ArchiveRecord = record
        override suspend fun put(record: ArchiveRecord) = error("read only")
        override suspend fun remove(key: ArchiveKey) = error("read only")
        override suspend fun unindexed(limit: Int): List<ArchiveRecord> = emptyList()
        override suspend fun timeline(thing: String, fromNs: Long, toNs: Long): List<ArchiveRecord> = emptyList()
        override suspend fun indexedForThing(thing: String): List<ArchiveRecord> = emptyList()
        override suspend fun things(): List<String> = listOf("s")
    }

    private val space = object : ExportSpace {
        override fun newRun(): ExportRun = error("a streamed save stages nothing")
    }

    private val controller = FilesController(scope, store, index, space, flowOf("s"), io = Dispatchers.Main.immediate)
    private val messages = mutableListOf<FilesMessage>().also { out -> scope.launch { controller.messages.collect { out += it } } }
    private lateinit var presenter: ExportPresenter

    private fun ComponentActivity.showScreen() {
        setContent { presenter = checkNotNull(rememberScreenPresenter(controller)) }
        settle()
    }

    private fun settle() {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
    }

    @After
    fun stop() = scope.cancel()

    @Test
    fun aSaveAskedBeforeARotationOpensThePickerOfTheNewActivity() {
        val first = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        first.get().showScreen()
        controller.saveZip(presenter)
        settle()
        assertNotNull(controller.state.value.trackQuestion)

        first.pause().stop().destroy()
        settle()
        val second = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        second.showScreen()
        assertNotNull(controller.state.value.trackQuestion, "the question is still open")
        controller.answerTrack(true)
        settle()

        assertEquals(emptyList(), messages)
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, shadowOf(second).nextStartedActivityForResult?.intent?.action)
    }

    @Test
    fun aNoAfterARotationOpensNothing() {
        val first = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        first.get().showScreen()
        controller.saveZip(presenter)
        settle()
        first.pause().stop().destroy()
        settle()
        val second = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        second.showScreen()
        controller.answerTrack(false)
        settle()
        assertNull(shadowOf(second).nextStartedActivityForResult)
        assertNull(controller.state.value.trackQuestion)
        assertEquals(false, controller.state.value.exporting)
        assertEquals(emptyList(), messages)
    }
}
