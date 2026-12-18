package space.opensensor.storage

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Keeps the `derived/v1` day files under a byte quota (#61). It runs after each derive pass and at
 * janitor time, and evicts day files least recently written first until their bytes are under the
 * quota. Only day files count toward it. Manifests stay, so a derive pass can tell an evicted day from a stale one and does not
 * rebuild it. The day is rebuilt when something reads it.
 *
 * Only paths under a [StorageClass.Rebuildable] root are ever deleted. A path that classifies as
 * anything else is refused and counted. It blocks on disk I/O, so callers run it on their I/O
 * dispatcher. It logs counts only, never paths or thing ids.
 */
class QuotaEnforcer(
    private val roots: StorageRoots,
    private val tree: StorageTree,
    private val log: (String) -> Unit = {},
) {
    data class Report(
        val bytesBefore: Long = 0,
        val bytesAfter: Long = 0,
        val evicted: Int = 0,
        /** Deletes refused because the path was not under a Rebuildable root. */
        val refused: Int = 0,
        val failures: Int = 0,
        /** Files an older build left (iOS `.tiers` files from before #367) that a clear removed. */
        val leftovers: Int = 0,
    ) {
        fun describe(): String =
            "derived quota: $bytesBefore to $bytesAfter bytes, evicted $evicted, leftovers $leftovers, refused $refused, failures $failures"
    }

    /**
     * Evicts day files until they are under [quotaBytes]. With [dropLeftovers], the Settings clear,
     * it also removes the files an older build left under the derived root, the iOS `.tiers` files
     * from before #367 (#395). Nothing reads them, yet the History cache size in Settings counts them.
     */
    fun enforce(quotaBytes: Long, dropLeftovers: Boolean = false): Report {
        val dir = roots[StorageRole.Derived] ?: return Report()
        val listed = tree.list(dir).filter { !it.isDirectory }
        // Only the day files count, the one kind it can evict. A manifest, a temp or a file an older
        // build left (an iOS `.tiers` file) never keeps the total over the quota.
        val files = listed.filter { it.path.endsWith(DAY_SUFFIX) }
        val before = files.sumOf { it.bytes }
        var report = Report(bytesBefore = before, bytesAfter = before)
        if (dropLeftovers) {
            for (entry in listed.filter { e -> LEFTOVER_SUFFIXES.any { e.path.endsWith(it) } }) {
                report = when (delete("$dir/${entry.path}")) {
                    Outcome.DELETED -> report.copy(leftovers = report.leftovers + 1)
                    Outcome.REFUSED -> report.copy(refused = report.refused + 1)
                    Outcome.FAILED -> report.copy(failures = report.failures + 1)
                }
            }
        }
        if (before <= quotaBytes) {
            if (report.leftovers + report.refused + report.failures > 0) log(report.describe())
            return report
        }
        // Least recently written first. The path breaks ties so the order is stable.
        val candidates = files.sortedWith(compareBy({ it.modifiedEpochMs }, { it.path }))
        var current = before
        for (entry in candidates) {
            if (current <= quotaBytes) break
            report = when (delete("$dir/${entry.path}")) {
                Outcome.DELETED -> {
                    current -= entry.bytes
                    report.copy(evicted = report.evicted + 1)
                }
                Outcome.REFUSED -> report.copy(refused = report.refused + 1)
                Outcome.FAILED -> report.copy(failures = report.failures + 1)
            }
        }
        report = report.copy(bytesAfter = current)
        log(report.describe())
        return report
    }

    private enum class Outcome { DELETED, REFUSED, FAILED }

    /** Deletes [path] only when it is under a Rebuildable root. */
    private fun delete(path: String): Outcome {
        if (roots.classOf(path) != StorageClass.Rebuildable) return Outcome.REFUSED
        return try {
            tree.delete(path)
            Outcome.DELETED
        } catch (e: Exception) {
            Outcome.FAILED
        }
    }

    private companion object {
        const val DAY_SUFFIX = ".parquet"

        /** What older builds left under the derived root and no build reads now. */
        val LEFTOVER_SUFFIXES = listOf(".tiers")
    }
}

/**
 * The derived quota as each platform computes it, with its [enforcer]. The derive pass, the janitor
 * and the Settings storage card share one instance. [enforce] blocks on disk I/O like [QuotaEnforcer.enforce].
 * While a reader [holding] the day files runs, nothing is evicted, so an export never loses a file it
 * listed. When the last hold ends the quota is applied at once, whatever the reader's outcome.
 */
class DerivedQuota(
    private val enforcer: QuotaEnforcer,
    /** Where the trim at the end of a hold runs, since a hold may end on the main thread. */
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val quotaBytes: suspend () -> Long = { RetentionPolicy.DEFAULT_DERIVED_QUOTA_BYTES },
) {
    suspend fun bytes(): Long = quotaBytes()

    private val lock = Mutex()
    private var holders = 0

    /** A [clear] that arrived during a hold, applied when the hold ends. */
    private var clearDeferred = false

    suspend fun enforce(): QuotaEnforcer.Report = evict(clearing = false)

    /**
     * Evicts every derived day file, the Settings clear action. Manifests stay, so a read rebuilds.
     * It also removes the files older builds left there, the iOS `.tiers` files (#395).
     */
    suspend fun clear(): QuotaEnforcer.Report = evict(clearing = true)

    /**
     * Runs [block] with eviction paused. It waits for an eviction already running. When the last
     * hold ends, normally, by an exception or by cancellation, the quota is enforced (or a [clear]
     * that came in meanwhile runs), so a pass that rebuilt nothing cannot leave the cache above
     * quota (#61). A failed trim then is not the reader's error, the next one retries it, and a
     * deferred clear stays pending until a trim succeeds.
     */
    suspend fun <T> holding(block: suspend () -> T): T {
        lock.withLock { holders++ }
        try {
            return block()
        } finally {
            withContext(NonCancellable + io) {
                lock.withLock {
                    if (--holders == 0) {
                        val quota = if (clearDeferred) 0 else runCatching { quotaBytes() }.getOrNull()
                        if (quota != null) runCatching { enforcer.enforce(quota, dropLeftovers = clearDeferred) }.onSuccess { clearDeferred = false }
                    }
                }
            }
        }
    }

    private suspend fun evict(clearing: Boolean): QuotaEnforcer.Report = lock.withLock {
        when {
            holders == 0 -> {
                val clear = clearing || clearDeferred
                enforcer.enforce(if (clear) 0 else quotaBytes(), dropLeftovers = clear).also { clearDeferred = false }
            }
            clearing -> QuotaEnforcer.Report().also { clearDeferred = true }
            else -> QuotaEnforcer.Report()
        }
    }
}
