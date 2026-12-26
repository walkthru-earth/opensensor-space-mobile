package space.opensensor.archive

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import space.opensensor.archive.IosFiles.Kind
import space.opensensor.data.history.parquet.ByteReader
import space.opensensor.data.protocol.ParquetVerify
import space.opensensor.storage.AtomicFiles
import space.opensensor.storage.IosAtomicFiles
import space.opensensor.storage.StorageClass

/**
 * The one time move of the older iOS index into the shared Room tables (#100). Earlier builds kept one
 * `<hive name>.verified.json` receipt beside each verified file ([ArchiveLayout.LEGACY_RECEIPT_SUFFIX])
 * and the files removed in Settings in `<finalRoot>-pruned/pruned.v1`.
 *
 * It takes two launches, so no old file goes in the launch that copied it.
 * - Without the [marker], [run] copies and deletes nothing. A receipt becomes a record only when its
 *   file passes the full check again (size, CRC-32 and `PAR1` against the receipt), so nothing counts as
 *   synced without a verify. A receipt that is half written, unreadable, fails the check or throws is
 *   skipped, and sync verifies or downloads that file again. Records go in with
 *   [ArchiveIndex.putIfAbsent], so an engine record is never replaced, and a record already in the index
 *   is not verified again. Then `durable` makes the rows survive a power loss, and only then is the
 *   marker written. A run cut short before the marker runs again and changes nothing it already moved.
 * - With the marker, the rows are durable, so [run] deletes every receipt and `pruned.v1` and touches
 *   neither port. A row or mark removed since the first pass stays removed. Once every old file is gone
 *   it writes [settled]. A run cut short, a delete that failed or an archive that could not be listed
 *   leaves [settled] unwritten, so the next launch deletes the rest and never imports again.
 * - A first pass that cannot list the archive copies nothing and writes no marker, so the next launch
 *   tries the first pass again.
 * - With [settled], [run] does nothing, no walk and no checkpoint.
 */
class LegacyReceiptImport(
    private val store: IosArchiveStore,
    /** A file beside the database, written once the first pass's rows are durable. */
    private val marker: String,
    /** A file beside the database, written once every old file is gone. */
    private val settled: String,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val atomic: AtomicFiles = IosAtomicFiles(IosArchiveStore.tempDirBeside(marker)),
    private val reader: suspend (ArchiveKey) -> ByteReader = { store.reader(it) },
) {
    private val finalRoot = store.finalRoot
    private val prunedRoot = "$finalRoot-pruned"
    private val prunedFile = "$prunedRoot/$PRUNED_FILE"

    /** What [run] put into the ports. */
    data class Result(val records: Int, val pruned: Int)

    /**
     * One pass, as above. [durable] makes every row put so far survive a power loss, for Room a full WAL
     * checkpoint. Only the first pass calls it, before it writes the marker.
     */
    suspend fun run(index: ArchiveIndex, pruned: PrunedFiles, durable: suspend () -> Unit = {}): Result = withContext(io) {
        when {
            IosFiles.kind(settled) == Kind.FILE -> Result(0, 0)
            IosFiles.kind(marker) == Kind.FILE -> {
                deleteOldFiles()
                Result(0, 0)
            }
            else -> firstPass(index, pruned, durable)
        }
    }

    private suspend fun firstPass(index: ArchiveIndex, pruned: PrunedFiles, durable: suspend () -> Unit): Result {
        val receipts = receipts() ?: return Result(0, 0)
        var records = 0
        for ((key, path) in receipts) {
            if (index.get(key) != null) continue
            val record = verified(key, path) ?: continue
            if (index.putIfAbsent(record)) records++
        }
        val marks = prunedMarks()
        for (mark in marks) pruned.put(mark)
        durable()
        atomic.writeAtomically(marker, byteArrayOf(), StorageClass.Durable)
        return Result(records, marks.size)
    }

    /** Deletes every receipt and `pruned.v1`, then writes [settled] when none is left and the archive listed. */
    private fun deleteOldFiles() {
        val receipts = receipts()
        var left = if (receipts == null) 1 else 0
        for ((_, path) in receipts.orEmpty()) if (!removeQuietly(path)) left++
        if (IosFiles.kind(prunedRoot) == Kind.DIRECTORY) {
            if (!removeQuietly(prunedFile)) left++
            if (IosFiles.walk(prunedRoot).isEmpty()) removeQuietly(prunedRoot)
        }
        if (left == 0) atomic.writeAtomically(settled, byteArrayOf(), StorageClass.Durable)
    }

    /** Every receipt below the archive, or null when the archive exists but cannot be listed. */
    private fun receipts(): List<Pair<ArchiveKey, String>>? = IosFiles.walkOrNull(finalRoot)?.mapNotNull { relative ->
        if (!relative.endsWith(ArchiveLayout.LEGACY_RECEIPT_SUFFIX)) return@mapNotNull null
        val thing = relative.substringBefore('/', missingDelimiterValue = "")
        val name = relative.substringAfter('/').removeSuffix(ArchiveLayout.LEGACY_RECEIPT_SUFFIX)
        if (!ArchiveLayout.isSafeThing(thing) || !ArchiveLayout.isArchiveName(name)) return@mapNotNull null
        ArchiveKey(thing, name) to "$finalRoot/$relative"
    }

    /** The receipt's record when its file passes the check, otherwise null, a throw included, except to cancel. */
    private suspend fun verified(key: ArchiveKey, path: String): ArchiveRecord? = try {
        if (IosFiles.kind(path) != Kind.FILE) {
            null
        } else {
            IosFiles.readSmall(path, RECEIPT_MAX_BYTES)?.decodeToString()
                ?.let { decode(key.thing, key.name, it) }
                ?.takeIf { verifies(it) }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private suspend fun verifies(record: ArchiveRecord): Boolean {
        val final = "$finalRoot/${record.thing}/${record.name}"
        IosFiles.checkNoLinks(final, finalRoot)
        if (IosFiles.kind(final) != Kind.FILE) return false
        return reader(record.key).use { ArchiveVerifier.verify(it, record.bytes, record.crc32) } == ParquetVerify.Result.Ok
    }

    /** The marks of an unreadable file are dropped, as the older build read them as none. */
    private fun prunedMarks(): List<PrunedFile> = try {
        if (IosFiles.kind(prunedRoot) == Kind.LINK) {
            emptyList()
        } else {
            IosFiles.readSmall(prunedFile, PrunedFilesCodec.MAX_BYTES)?.let(PrunedFilesCodec::decode).orEmpty()
        }
    } catch (e: Exception) {
        emptyList()
    }

    /** True once [path] is gone. A file left behind goes on a later launch. */
    private fun removeQuietly(path: String): Boolean = try {
        IosFiles.remove(path)
        IosFiles.kind(path) == Kind.ABSENT
    } catch (e: Exception) {
        false
    }

    internal companion object {
        const val PRUNED_FILE = "pruned.v1"
        private const val RECEIPT_MAX_BYTES = 16_384L

        /**
         * The record of one receipt, or null for anything without a valid `size` and `crc`. No receipt
         * kept the footer digests, so every record reads as never indexed and repair indexes it again.
         */
        fun decode(thing: String, name: String, text: String): ArchiveRecord? {
            val o = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return null
            fun long(key: String): Long? = o[key]?.let { runCatching { it.jsonPrimitive.longOrNull }.getOrNull() }
            fun int(key: String): Int? = o[key]?.let { runCatching { it.jsonPrimitive.intOrNull }.getOrNull() }
            fun text(key: String): String? = o[key]?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }
            val size = long("size")?.takeIf { it >= 0 } ?: return null
            val crc = long("crc")?.takeIf { it in 0..0xFFFF_FFFFL } ?: return null
            return ArchiveRecord(
                thing = thing,
                name = name,
                bytes = size,
                crc32 = crc,
                sha256 = text("sha256").orEmpty(),
                syncedAtEpochMs = long("syncedAtEpochMs") ?: 0L,
                sourceDevice = text("sourceDevice").orEmpty(),
                indexedAtEpochMs = null,
                indexError = text("indexError"),
                rows = long("rows"),
                rowGroups = int("rowGroups"),
                bootId = text("bootId"),
                purpose = text("purpose"),
                utcRows = long("utcRows"),
                firstUtcNs = long("firstUtcNs"),
                lastUtcNs = long("lastUtcNs"),
                firstMonoUs = long("firstMonoUs"),
                lastMonoUs = long("lastMonoUs"),
                firstSeq = long("firstSeq"),
                lastSeq = long("lastSeq"),
                estFirstUtcNs = long("estFirstUtcNs"),
                estLastUtcNs = long("estLastUtcNs"),
                estAnchorFile = text("estAnchorFile"),
            )
        }
    }
}
