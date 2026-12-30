package space.opensensor.data.history

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import space.opensensor.archive.ArchiveKey
import space.opensensor.archive.ArchiveLayout
import space.opensensor.archive.ArchiveRecord
import space.opensensor.archive.ArchiveStore
import space.opensensor.archive.ExportEntry
import space.opensensor.data.history.parquet.ParquetFile
import space.opensensor.data.history.parquet.ParquetSink
import space.opensensor.data.history.parquet.RangeSource
import space.opensensor.storage.AtomicFiles
import space.opensensor.storage.StorageClass
import space.opensensor.storage.StorageRole
import space.opensensor.storage.StorageRoots
import kotlin.time.Instant

/**
 * Where the derived layer lives, `<base>/derived/v1/<thing>/day=YYYY-MM-DD.parquet` and its
 * `.manifest.json` ([ArchiveLayout]). [base] is `cacheDir` on Android and `Library/Caches` on iOS,
 * never inside `archive/`. It is a cache the OS or the quota may clear. The derive pass and
 * [HistoryDeriver.ensureDailyFiles] rebuild it from the archive (#61). Temps and commits go through
 * [atomic] as Rebuildable data (#60).
 */
class DerivedStore(
    base: String,
    val atomic: AtomicFiles,
    val files: DerivedFileSystem = derivedFileSystem(base),
) {
    private val base = base.trimEnd('/')

    /** `<base>/derived/v1`, the [StorageRole.Derived] root. */
    val root: String = "${this.base}/${ArchiveLayout.DERIVED}"

    /** Receipt and target replacement share one short lock with opening a read descriptor. */
    internal val commitLock = Mutex()

    fun dayFile(thing: String, epochDay: Long): String = "$base/${ArchiveLayout.derivedDayPath(thing, epochDay)}"

    fun manifestFile(thing: String, epochDay: Long): String = "$base/${ArchiveLayout.derivedManifestPath(thing, epochDay)}"

    /** [path] relative to [root], as `derived_day.dailyFile` records it. */
    fun relative(path: String): String = path.removePrefix("$root/")

    /** The receipt of one day file, null when there is none or it does not parse. */
    fun manifest(thing: String, epochDay: Long): DailyManifest? = try {
        files.readBytes(manifestFile(thing, epochDay), MAX_MANIFEST_BYTES)?.let { DailyManifest.decode(it.decodeToString()) }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    /**
     * [entries] of the daily export without the days an older app built. History may keep such a day while a
     * file waits for its index ([ThingDays.kept]), but it can hold estimated times or old columns, so it is
     * not shared until it is built again. [ExportEntry.path] is relative to the base, as both phones list it.
     * Only a manifest that names another builder drops a day, with its manifest.
     */
    fun shareable(entries: List<ExportEntry>): List<ExportEntry> {
        val outdated = entries.map { it.path }.filter { it.endsWith(MANIFEST_SUFFIX) && builderOf(it).let { b -> b != null && b != DailyParquetBuilder.BUILDER } }
            .mapTo(HashSet()) { it.removeSuffix(MANIFEST_SUFFIX) }
        return entries.filter { it.path.removeSuffix(MANIFEST_SUFFIX).removeSuffix(PARQUET_SUFFIX) !in outdated }
    }

    /** The builder the manifest at [path] names, null when it does not read. */
    private fun builderOf(path: String): String? =
        runCatching { files.readBytes("$base/$path", MAX_MANIFEST_BYTES)?.let { DailyManifest.decode(it.decodeToString()).builder } }.getOrNull()

    companion object {
        private const val MANIFEST_SUFFIX = ".manifest.json"
        private const val PARQUET_SUFFIX = ".parquet"

        /** A manifest larger than this is not one the builder wrote. */
        const val MAX_MANIFEST_BYTES: Long = 1_048_576

        /**
         * The archive files the daily Parquet files in [entries] were built from, as their manifests say. Null
         * when a daily file has no manifest that reads, so its sources are not known.
         */
        suspend fun sourcesOf(entries: List<ExportEntry>): Set<ArchiveKey>? {
            val byPath = entries.associateBy { it.path }
            return try {
                entries.filter { it.path.endsWith(PARQUET_SUFFIX) }.flatMapTo(HashSet()) { day ->
                    val receipt = byPath.getValue(day.path.removeSuffix(PARQUET_SUFFIX) + MANIFEST_SUFFIX).open().use { r ->
                        check(r.size <= MAX_MANIFEST_BYTES) { "not a manifest" }
                        DailyManifest.decode(r.read(0, r.size.toInt()).decodeToString())
                    }
                    receipt.sources.map { ArchiveKey(receipt.thing, it.name) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }

        fun dayLabel(epochDay: Long): String = ArchiveLayout.dayLabel(epochDay)

        /** The store whose [root] is the [StorageRole.Derived] root of [roots]. */
        fun of(roots: StorageRoots, atomic: AtomicFiles): DerivedStore {
            val root = roots.rootOf(StorageRole.Derived)
            check(root.endsWith("/${ArchiveLayout.DERIVED}")) { "derived root must end in ${ArchiveLayout.DERIVED}" }
            return DerivedStore(root.removeSuffix("/${ArchiveLayout.DERIVED}"), atomic)
        }
    }
}

/** The receipt beside each day file. Keys and their order are the same on both phones. */
data class DailyManifest(
    val thing: String,
    val day: String,
    /** Verified device files the day was built from (`archive/<thing>/<name>`), in time order. */
    val sources: List<Source>,
    val rows: Int,
    val columns: List<String>,
    /** Every known file for the day is in, and the UTC day ended more than 30 min ago on the phone clock. */
    val complete: Boolean,
    val builder: String,
    val builtAt: String,
    val sourceSignature: String,
) {
    data class Source(
        val name: String,
        val bytes: Long,
        val crc32: Long,
        val sha256: String,
        val rowsUsed: Int,
    )

    /** Compact JSON, a cache receipt read by code. */
    fun encode(): String = buildJsonObject {
        put("thing", thing)
        put("day", day)
        put(
            "sources",
            buildJsonArray {
                for (s in sources) {
                    add(
                        buildJsonObject {
                            put("name", s.name)
                            put("bytes", s.bytes)
                            put("crc32", s.crc32)
                            put("sha256", s.sha256)
                            put("rows_used", s.rowsUsed)
                        },
                    )
                }
            },
        )
        put("rows", rows)
        put("columns", buildJsonArray { columns.forEach { add(JsonPrimitive(it)) } })
        put("complete", complete)
        put("builder", builder)
        put("built_at", builtAt)
        put("source_signature", sourceSignature)
    }.toString()

    companion object {
        /** Parses [text]. Throws when it is not a manifest. */
        fun decode(text: String): DailyManifest {
            val o = Json.parseToJsonElement(text).jsonObject
            return DailyManifest(
                thing = o.string("thing"),
                day = o.string("day"),
                sources = o.getValue("sources").jsonArray.map { element ->
                    val s = element.jsonObject
                    Source(
                        name = s.string("name"),
                        bytes = s.getValue("bytes").jsonPrimitive.long,
                        crc32 = s.getValue("crc32").jsonPrimitive.long,
                        sha256 = s.string("sha256"),
                        rowsUsed = s.getValue("rows_used").jsonPrimitive.int,
                    )
                },
                rows = o.getValue("rows").jsonPrimitive.int,
                columns = o.getValue("columns").jsonArray.map { it.jsonPrimitive.content },
                complete = o.getValue("complete").jsonPrimitive.content.toBooleanStrict(),
                builder = o.string("builder"),
                builtAt = o.string("built_at"),
                sourceSignature = o.string("source_signature"),
            )
        }

        private fun JsonObject.string(key: String): String {
            val value = getValue(key).jsonPrimitive
            check(value.isString) { "$key is not a string" }
            return value.content
        }
    }
}

/** A committed day file and its receipt, as absolute paths. */
data class DailyBuildResult(val file: String, val manifest: String, val rows: Int, val columns: Int, val rowGroups: Int, val complete: Boolean)

/** What [DailyDerivedBuilder.pass] gives back, the shared pass and, when it was written, the daily file. */
class DailyDerivedPass(val pass: DayPassResult, val daily: DailyBuildResult?)

/**
 * Writes one UTC thing-day's daily file from the archive, on both phones. The temp file is synced,
 * its length checked against what the writer handed it, and then committed with its receipt.
 */
class DailyDerivedBuilder(
    private val store: DerivedStore,
    private val archive: ArchiveStore,
    private val templates: FileTemplates = FileTemplates.SERVED,
) {
    /** The daily file alone, as the export's rebuild of an evicted file needs it. Throws when a source fails. */
    suspend fun build(
        thing: String,
        epochDay: Long,
        sources: List<ArchiveRecord>,
        sourceSignature: String,
        nowEpochS: Long,
    ): DailyBuildResult? {
        val run = pass(thing, epochDay, sources, sourceSignature, nowEpochS, tiers = false)
        run.pass.dailyError?.let { throw it }
        return run.daily
    }

    /** Whether [sources] alone are over the [DayLimits]. A day with a source that fails is not gathered, so its [pass] cannot tell. */
    suspend fun isTooLarge(thing: String, epochDay: Long, sources: List<ArchiveRecord>): Boolean = try {
        DayPass.run(thing, epochDay, sources.map(::open), Nowhere, 0, tiers = false, templates, RowChecks.NONE).dailyError is DayTooLargeException
    } catch (_: DayTooLargeException) {
        true
    }

    private fun open(source: ArchiveRecord) = DailyParquetSource(source) { ParquetFile.open(archive.reader(source.key), source.name) }

    /** Whether every column of [source] decodes. */
    suspend fun reads(source: ArchiveRecord): Boolean = try {
        open(source).open().use { file -> file.leaves.forEach { file.readColumn(it) } }
        true
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    /**
     * One decode of the day's [sources] for the tiers and the daily file (#63). The daily file is
     * committed only when every source read, otherwise [DailyDerivedPass.daily] is null and
     * [DayPassResult.dailyError] says why.
     */
    suspend fun pass(
        thing: String,
        epochDay: Long,
        sources: List<ArchiveRecord>,
        sourceSignature: String,
        nowEpochS: Long,
        tiers: Boolean = true,
    ): DailyDerivedPass {
        // The pass opens and closes one source at a time (#61).
        val daily = sources.map(::open)
        val files = store.files
        val atomic = store.atomic
        val target = store.dayFile(thing, epochDay)
        val manifestFile = store.manifestFile(thing, epochDay)
        var tmp: String? = null
        var decoded: DayPassResult? = null
        try {
            // The old file and its receipt go first, so a rebuild that fails or finds no rows leaves no
            // daily file of an earlier source set for the export to list.
            store.commitLock.withLock {
                check(files.delete(manifestFile)) { "cannot invalidate derived manifest" }
                check(files.delete(target)) { "cannot remove the old derived file" }
            }
            files.makeDirs(target.substringBeforeLast('/'))
            val temporary = atomic.createTemp(".parquet")
            tmp = temporary
            val sink = files.openWrite(temporary)
            val pass = try {
                DayPass.run(thing, epochDay, daily, sink, nowEpochS, tiers, templates = templates).also { decoded = it }
            } catch (e: Throwable) {
                runCatching { sink.close() }
                throw e
            }
            sink.close()
            val result = pass.daily ?: return DailyDerivedPass(pass, null)
            // The writer counted the bytes, the synced length says every byte reached the file. No footer re-parse.
            check(files.size(temporary) == sink.written) { "derived file is short" }
            val manifest = DailyManifest(
                thing = thing,
                day = DerivedStore.dayLabel(epochDay),
                sources = result.sources.map { s -> DailyManifest.Source(s.record.name, s.record.bytes, s.record.crc32, s.record.sha256, s.rowsUsed) },
                rows = result.rows,
                columns = result.columns,
                complete = result.complete,
                builder = DailyParquetBuilder.BUILDER,
                builtAt = Instant.fromEpochSeconds(nowEpochS).toString(),
                sourceSignature = sourceSignature,
            )
            // A crash between the two commits must leave a missing manifest, never a stale cache receipt.
            store.commitLock.withLock {
                check(files.delete(manifestFile)) { "cannot invalidate derived manifest" }
                atomic.commitReplace(temporary, target, StorageClass.Rebuildable)
                atomic.writeAtomically(manifestFile, manifest.encode().encodeToByteArray(), StorageClass.Rebuildable)
            }
            return DailyDerivedPass(pass, DailyBuildResult(target, manifestFile, result.rows, result.columns.size, result.rowGroups, result.complete))
        } catch (e: CancellationException) {
            throw e
        } catch (e: DayTooLargeException) {
            // Without the sink the day would be as large.
            throw e
        } catch (e: Exception) {
            // Decode without a sink only if cache setup failed before the pass. A later write or commit
            // failure keeps the buckets from that same pass, so no source is opened twice.
            val pass = decoded ?: DayPass.run(thing, epochDay, daily, null, nowEpochS, tiers, templates = templates)
            return DailyDerivedPass(DayPassResult(pass.buckets, null, pass.rowsRead, pass.failedSources, e, pass.columns), null)
        } finally {
            tmp?.let { runCatching { files.delete(it) } }
        }
    }
}

/** Takes a day file that nobody keeps. */
private object Nowhere : ParquetSink {
    override fun write(bytes: ByteArray) = Unit
}

/**
 * The Day view's derived files on both phones (#63). A day file is handed out only when [days]
 * records it under the signature of exactly the sources the view would read, and its manifest names
 * the same build. A late file sends the view back to the raw files until the
 * next derive pass. [templates] must be the deriver's, since each signature names the template a file
 * resolves to.
 */
class DerivedDayReader(
    private val store: DerivedStore,
    private val days: DerivedDays,
    private val templates: FileTemplates = FileTemplates.SERVED,
) : DerivedDayFiles {
    override suspend fun open(thing: String, epochDay: Long, sources: List<ArchiveRecord>): RangeSource? {
        val day = days.get(thing, epochDay) ?: return null
        val signature = DeriveSignature.of(sources, templates)
        if (day.dailyFile == null || day.sourceSignature != signature) return null
        return store.commitLock.withLock {
            val receipt = store.manifest(thing, epochDay) ?: return@withLock null
            // A file from an older builder may store UTC in another unit or layout, so it is rebuilt.
            if (receipt.builder != DailyParquetBuilder.BUILDER || receipt.sourceSignature != signature || receipt.thing != thing || receipt.day != DerivedStore.dayLabel(epochDay)) {
                return@withLock null
            }
            try {
                // The descriptor opens under the lock, so a later replace cannot change its bytes.
                store.files.openRange(store.dayFile(thing, epochDay))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
    }
}
