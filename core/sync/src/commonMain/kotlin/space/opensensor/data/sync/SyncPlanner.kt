package space.opensensor.data.sync

import space.opensensor.archive.HivePartition
import space.opensensor.archive.PrunedFile
import space.opensensor.data.protocol.Frame
import space.opensensor.data.protocol.SafeName
import space.opensensor.model.DataFileName

/** Identity of a file already held in the local archive. */
data class ArchivedIdentity(val thing: String, val name: String, val bytes: Long, val crc32: Long?)

/**
 * Per-manifest-entry state as shown in the Files screen. [REMOVED] is a file the user removed from
 * this phone in Settings. It counts as done and is not downloaded until the user asks for it again.
 */
enum class FileSyncState { NOT_SYNCED, PARTIAL, SYNCING, SYNCED, MISMATCH, INVALID_NAME, REMOVED }

data class ManifestEntry(
    val name: String,
    val bytes: Long,
    val partition: HivePartition,
    val state: FileSyncState,
    /** Bytes already on disk for a resumable partial, else 0. */
    val partialBytes: Long = 0,
    val detail: String? = null,
)

data class SyncPlan(
    val entries: List<ManifestEntry>,
    val toDownload: List<ManifestEntry>,
    /** Removed records of this thing whose name the listing no longer has. See [SyncPlanner]. */
    val unlistedRemoved: List<PrunedFile> = emptyList(),
    /** Listed names whose Hive path names another Thing. Not in [entries], see [SyncPlanner]. */
    val otherThing: List<String> = emptyList(),
    /** Listed files of this thing without a slot name ([DataFileName.isIgnored]). Not in [entries]. They stay on the device. */
    val ignored: List<String> = emptyList(),
    /** Listed STAC items beside the data files ([DataFileName.isSidecar]). Not in [entries] and not in [ignored]. */
    val sidecars: List<String> = emptyList(),
) {
    /** Listed names of this thing that no list or count shows, [ignored] and [sidecars]. */
    val unread: List<String> get() = ignored + sidecars
    val missingBytes: Long get() = toDownload.sumOf { it.bytes - it.partialBytes }
    val missingCount: Int get() = toDownload.size
    val syncedCount: Int get() = entries.count { it.state == FileSyncState.SYNCED }
}

/**
 * Pure decision logic for "which files still need to come over".
 *
 * Archive identity is `(thing, relative name)`. The file is immutable, so a differing `bytes`
 * for an already-archived name is a mismatch to surface, never a version to merge. A [PrunedFile]
 * with the same thing, name and size marks the entry [FileSyncState.REMOVED]. A held copy wins
 * over it, and a different size is a new file that downloads as usual. A record whose name the
 * listing no longer has goes to [SyncPlan.unlistedRemoved]. The device dropped that file, so a later
 * file under the same name is new even at the same size, and a caller with a whole listing forgets
 * the record.
 *
 * After a factory reset the card still holds the earlier Thing's files under `thing=<old>/`, and
 * LIST names them next to the new ones. Files belong to the Thing their path names, never to the
 * Thing of this session, so an entry whose Hive path ([HivePartition.Dated] or
 * [HivePartition.Unsynced]) names a Thing other than [plan]'s `thing` is left out of the plan. It is
 * neither downloaded nor shown, and it is not an error. Its name goes to [SyncPlan.otherThing].
 * Files the phone already holds keep their place and are never relabelled.
 */
object SyncPlanner {
    /** True when [name] is a Hive path of a Thing other than [thing]. */
    fun namesOtherThing(thing: String, name: String): Boolean = when (val partition = HivePartition.of(name)) {
        is HivePartition.Dated -> partition.thing != thing
        is HivePartition.Unsynced -> partition.thing != thing
        else -> false
    }

    fun plan(
        thing: String,
        listed: List<Frame.File>,
        archived: Collection<ArchivedIdentity>,
        partials: Map<String, Long> = emptyMap(),
        pruned: Collection<PrunedFile> = emptyList(),
    ): SyncPlan {
        val (otherThing, manifest) = listed.partition { namesOtherThing(thing, it.name) }
        val (unread, read) = manifest.partition { DataFileName.isIgnored(it.name) }
        val (sidecars, ignored) = unread.partition { DataFileName.isSidecar(it.name) }
        val byName = archived.filter { it.thing == thing }.associateBy { it.name }
        val prunedByName = pruned.filter { it.thing == thing }.associateBy { it.name }
        val entries = read.map { file ->
            val partition = HivePartition.of(file.name)
            val local = byName[file.name]
            val partial = partials[file.name] ?: 0L
            when {
                !SafeName.isValid(file.name) -> ManifestEntry(
                    file.name,
                    file.bytes,
                    partition,
                    FileSyncState.INVALID_NAME,
                    detail = "name violates the safe_name() whitelist, not stored"
                )
                local == null && prunedByName[file.name]?.bytes == file.bytes ->
                    ManifestEntry(file.name, file.bytes, partition, FileSyncState.REMOVED)
                local == null && partial in 1 until file.bytes -> ManifestEntry(
                    file.name,
                    file.bytes,
                    partition,
                    FileSyncState.PARTIAL,
                    partialBytes = partial
                )
                local == null -> ManifestEntry(file.name, file.bytes, partition, FileSyncState.NOT_SYNCED)
                local.bytes != file.bytes -> ManifestEntry(
                    file.name,
                    file.bytes,
                    partition,
                    FileSyncState.MISMATCH,
                    detail = "archived copy is ${local.bytes} bytes, device reports ${file.bytes}"
                )
                // FILE carries no CRC, so equal size counts as synced. That holds only because
                // listed archive files are immutable (ble-sync-protocol.md). Firmware that rewrites
                // a file in place at the same size would need a content check here.
                else -> ManifestEntry(file.name, file.bytes, partition, FileSyncState.SYNCED)
            }
        }
        val toDownload = entries.filter { it.state == FileSyncState.NOT_SYNCED || it.state == FileSyncState.PARTIAL }
            .sortedWith(compareBy<ManifestEntry> { it.partition !is HivePartition.Dated }.thenBy { it.name })
        val names = manifest.mapTo(HashSet()) { it.name }
        val unlisted = prunedByName.values.filter { it.name !in names }.sortedBy { it.name }
        return SyncPlan(entries, toDownload, unlisted, otherThing.map { it.name }, ignored.map { it.name }, sidecars.map { it.name })
    }
}
