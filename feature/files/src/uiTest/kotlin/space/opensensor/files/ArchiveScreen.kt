package space.opensensor.files

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import space.opensensor.archive.ArchiveIndex
import space.opensensor.archive.ArchiveKey
import space.opensensor.archive.ArchiveRecord
import space.opensensor.archive.ArchiveStore
import space.opensensor.archive.ExportRun
import space.opensensor.archive.ExportSpace
import space.opensensor.archive.PartialMeta
import space.opensensor.archive.PartialWriter
import space.opensensor.data.history.parquet.ByteReader

/** A controller over an archive that holds [records] and gives no bytes. */
internal fun archiveOf(scope: CoroutineScope, records: List<ArchiveRecord>): FilesController =
    FilesController(scope, NoBytes, Records(records), NoExports, owner = flowOf(null))

internal val keptFile: ArchiveRecord =
    ArchiveRecord(thing = "t1", name = "thing=t1/year=2026/month=09/day=08/data_1945.parquet", bytes = 1_536, crc32 = 1, sha256 = "", syncedAtEpochMs = 1, sourceDevice = "test")

/** Everything a person sees or a screen reader says, one line per node. */
@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.words(): String = listOf(SemanticsProperties.Text, SemanticsProperties.ContentDescription).flatMap { key ->
    onAllNodes(SemanticsMatcher.keyIsDefined(key), useUnmergedTree = true).fetchSemanticsNodes().map { it.config[key].joinToString() }
}.joinToString("\n")

internal object NoBytes : ArchiveStore {
    override suspend fun partialLengths(thing: String): Map<String, Long> = emptyMap()
    override suspend fun openPartial(key: ArchiveKey, meta: PartialMeta): PartialWriter = error("read only")
    override suspend fun discardPartial(key: ArchiveKey) = error("read only")
    override suspend fun exists(key: ArchiveKey): Boolean = false
    override suspend fun reader(key: ArchiveKey, partial: Boolean): ByteReader = error("no file is read in this test")
    override suspend fun commit(key: ArchiveKey) = error("read only")
    override suspend fun listFinal(thing: String?): List<ArchiveKey> = emptyList()
}

private class Records(private val records: List<ArchiveRecord>) : ArchiveIndex {
    override fun observeAll(): Flow<List<ArchiveRecord>> = flowOf(records)
    override fun observeThing(thing: String): Flow<List<ArchiveRecord>> = flowOf(records.filter { it.thing == thing })
    override suspend fun get(key: ArchiveKey): ArchiveRecord? = records.firstOrNull { it.key == key }
    override suspend fun put(record: ArchiveRecord) = error("read only")
    override suspend fun remove(key: ArchiveKey) = error("read only")
    override suspend fun unindexed(limit: Int): List<ArchiveRecord> = emptyList()
    override suspend fun timeline(thing: String, fromNs: Long, toNs: Long): List<ArchiveRecord> = emptyList()
    override suspend fun indexedForThing(thing: String): List<ArchiveRecord> = emptyList()
    override suspend fun things(): List<String> = records.map { it.thing }.distinct()
}

private object NoExports : ExportSpace {
    override fun freeBytes(): Long? = null
    override fun newRun(): ExportRun = error("no export in this test")
}
