package space.opensensor.data.background

import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.SystemClock
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ForegroundInfo
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import space.opensensor.collection.KeepAlive
import space.opensensor.collection.KeepAliveKind
import space.opensensor.collection.Lease
import space.opensensor.collection.StopSource
import space.opensensor.data.BackgroundSyncResult
import space.opensensor.data.DeviceConnectionManager
import space.opensensor.data.SyncProgress
import space.opensensor.data.collectionProgress
import space.opensensor.data.coroutines.suspendRunCatching
import space.opensensor.data.history.DeriveBackfill
import space.opensensor.data.history.HistoryDeriver
import space.opensensor.data.local.database.KnownDevice
import space.opensensor.model.ThingId
import space.opensensor.storage.DatabaseGate
import java.util.UUID

/**
 * The auto-sync worker. Scheduled by [AutoSyncScheduler] every 15 min (WorkManager's minimum) while
 * any known device has Auto-sync on, and once, expedited, for a trigger or "Collect from all loggers".
 *
 * It asks to run as a **foreground worker** (`dataSync`) with the same progress notification the
 * interactive sync shows, so the transfer survives the app being swiped away and the screen going
 * off — the measured background network restriction (see [SyncForegroundService]) applies to a
 * plain job too. On Android 12+ [setForeground] can be refused while the app is in the background
 * (`ForegroundServiceStartNotAllowedException`); then the work still runs as a plain job, which
 * has network access for its own duration, and only the ongoing notification is missing.
 *
 * Android 16 accounts even foreground workers against JobScheduler runtime quota. Every attempt,
 * including discovery and local derivation, has an eight-minute deadline and accepts earlier
 * WorkManager cancellation. Collection gets all of it but the last [FOLLOW_UP_RESERVE_MS], so a run
 * cut by its deadline still posts its summary and derives the days its saved files touch (#59). The
 * PROCESS lease is supplied by this worker, including the bounded ordinary-job fallback; it never
 * starts [SyncForegroundService].
 *
 * All decisions live in [AutoSyncRunner] and [runAttempt]; this class is WorkManager plumbing:
 * foreground info, progress mirroring, and the retry policy (a broken-off transfer retries with
 * backoff; an absent device waits for the next period).
 */
@HiltWorker
class SyncWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val gateway: AppAutoSyncGateway,
    private val manager: DeviceConnectionManager,
    private val notifications: SyncNotifications,
    private val historyDeriver: HistoryDeriver,
    private val deriveBackfill: DeriveBackfill,
    private val advertScan: AdvertFlagScan,
    private val database: DatabaseGate,
) : CoroutineWorker(appContext, params) {
    private val owner = id.toString()

    // Stable for this WorkRequest across process restarts and retries, unlike a per-process counter.
    private val notificationId = notificationIdFor(id)

    override suspend fun getForegroundInfo(): ForegroundInfo =
        foregroundInfo("opensensor.space", collectionProgress(manager.snapshots.value.filter { it.backgroundOwner == owner }))

    private fun foregroundInfo(name: String?, progress: SyncProgress): ForegroundInfo {
        val stop = WorkManager.getInstance(applicationContext).createCancelPendingIntent(id)
        val n = notifications.progress(name, progress, stop)
        return ForegroundInfo(notificationId, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    override suspend fun doWork(): Result = dispatch(inputData, database) { run ->
        val ports = AttemptPorts(
            gateways = gateway,
            owner = owner,
            stopSource = { workerStopSource(stopReason) },
            around = ::withForegroundAndProgress,
            postSummary = { notifications.postSummary(it.summaryDeviceName, it.newFiles, it.newBytes, it.failures) },
            rescan = { advertScan.ensureRegisteredNow() },
            deriveAfterSync = { historyDeriver.deriveAfterSync(it) },
            backfill = deriveBackfill,
            nowMs = SystemClock::elapsedRealtime,
            wallMs = System::currentTimeMillis,
            log = { Log.i(TAG, it) },
            warn = { Log.w(TAG, it) },
        )
        when (runAttempt(run, ports)) {
            AttemptEnd.SUCCESS -> Result.success()
            AttemptEnd.RETRY -> retryOrGiveUp()
        }
    }

    /**
     * Runs [block] under this worker's foreground notification when Android allows one, and mirrors
     * the progress of the devices this worker owns into it.
     */
    private suspend fun <T> withForegroundAndProgress(block: suspend () -> T): T {
        var foreground = false
        try {
            setForeground(getForegroundInfo())
            foreground = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // ForegroundServiceStartNotAllowedException (API 31+, app in background) or a missing
            // type/permission: run as a plain job instead; WorkManager gives it network for its run.
            Log.w(TAG, "foreground refused (${e::class.simpleName}); running as a plain job")
        }
        val notificationManager = applicationContext.getSystemService(NotificationManager::class.java)
        try {
            return coroutineScope {
                val mirror = launch {
                    manager.snapshots.map { all ->
                        val owned = all.filter { it.backgroundOwner == owner }
                        (owned.singleOrNull()?.name ?: "${owned.size} devices") to collectionProgress(owned)
                    }
                        .distinctUntilChanged()
                        .filter { (_, p) -> p.running }
                        // Progress arrives per CHUNK. Post at reading speed and only while the screen
                        // is on. The run's outcome is the summary posted after it.
                        .postPaced(NOTIFY_INTERVAL_MS, screenInteractive(applicationContext)) { (name, progress) ->
                            if (foreground || notifications.canPost) {
                                runCatching { notificationManager.notify(notificationId, notifications.progress(name, progress, WorkManager.getInstance(applicationContext).createCancelPendingIntent(id))) }
                            }
                        }
                }
                try {
                    block()
                } finally {
                    mirror.cancel()
                }
            }
        } catch (e: CancellationException) {
            Log.i(TAG, "auto-sync cancelled, stopReason=$stopReason")
            throw e
        } finally {
            if (!foreground) runCatching { notificationManager.cancel(notificationId) }
        }
    }

    /** Backed-off retry for transient trouble, bounded so a flaky link cannot keep the radio busy all period. */
    private fun retryOrGiveUp(): Result =
        if (runAttemptCount < MAX_RETRIES) Result.retry() else Result.success()

    companion object {
        /** Worker notification IDs start here, above the fixed IDs in [SyncNotifications]. */
        internal const val NOTIFICATION_ID_BASE = 10_000

        /** Notification ID derived from the WorkRequest id, in `[NOTIFICATION_ID_BASE, NOTIFICATION_ID_BASE + 2^28)`. */
        internal fun notificationIdFor(workId: UUID): Int =
            NOTIFICATION_ID_BASE + ((workId.mostSignificantBits xor workId.leastSignificantBits).hashCode() and 0x0FFF_FFFF)

        private const val TAG = "SyncWorker"

        /** Below the ordinary WorkManager ten-minute window, leaving time for cooperative cleanup. */
        internal const val MAX_RUN_MS = 8 * 60_000L

        /**
         * The end of [MAX_RUN_MS] kept from collection for the summary and the touched-day derive. A
         * derive this bound cuts queues the charging backfill, which rebuilds every stale day.
         */
        internal const val FOLLOW_UP_RESERVE_MS = 60_000L

        /** Retries (with the request's exponential backoff) within one period before waiting for the next. */
        const val MAX_RETRIES = BackgroundSyncPolicy.MAX_RETRIES

        /** Input data: restrict a run to this board, a [ThingId.key] of its Bluetooth address. Absent for periodic runs. */
        const val KEY_THING = "thing"

        /** Which boards a run with [input] is for. */
        internal fun targetOf(input: Data): RunTarget {
            val key = input.getString(KEY_THING) ?: return RunTarget.Every
            val board = ThingId.parse(key) as? ThingId.BleAddress ?: return RunTarget.Unreadable
            return RunTarget.One(board)
        }

        /**
         * Reads [input] and hands [run] what to collect. A board named in a form this build cannot
         * read ends the run with nothing done, because a one board run must never widen to every board.
         * A run also ends with nothing done, and no retry, while the database cannot open, because
         * nothing could record its files.
         */
        internal suspend fun dispatch(input: Data, database: DatabaseGate, run: suspend (WorkerRun) -> Result): Result {
            val onlyAddress = when (val target = targetOf(input)) {
                RunTarget.Unreadable -> {
                    Log.w(TAG, "auto-sync input names a board it cannot read, run skipped")
                    return Result.success()
                }
                is RunTarget.One -> target.board.address
                RunTarget.Every -> null
            }
            if (!database.tryOpen()) {
                Log.w(TAG, "auto-sync skipped, the database is not open")
                return Result.success()
            }
            val allKnown = input.getBoolean(KEY_ALL_KNOWN, false)
            val trigger = input.getString(KEY_TRIGGER) ?: if (onlyAddress != null || allKnown) SyncTrigger.MANUAL.name else null
            return run(WorkerRun(onlyAddress, allKnown, input.getBoolean(KEY_LAN_ONLY, false), trigger))
        }

        /** Input data: a manual run over every known device ("Collect from all loggers"). */
        const val KEY_ALL_KNOWN = "all_known"

        /** Input data: [SyncTrigger] name, for the log line; absent on periodic runs. */
        const val KEY_TRIGGER = "trigger"

        /** Input data: try the LAN link only (a Wi-Fi join must not start Bluetooth connects). */
        const val KEY_LAN_ONLY = "lan_only"
    }
}

/**
 * PROCESS here is the executing WorkManager job, promoted by setForeground when permitted.
 * Collection cleanup stays a child of this deadline. After completion or cancellation the
 * protection refuses new leases; WIFI remains the facade's Android lock responsibility.
 */
internal suspend fun <T : Any> boundedWorkerRun(timeoutMs: Long, run: suspend (KeepAlive) -> T): T? =
    withTimeoutOrNull(timeoutMs) {
        val job = currentCoroutineContext().job
        val protection = KeepAlive { kind, _ ->
            if (kind == KeepAliveKind.PROCESS && job.isActive) Lease {} else null
        }
        run(protection)
    }

/** What [boundedRunThenFollowUp] did: [collected] is null when the collect deadline came first. */
internal class FollowedUpRun<T : Any>(val collected: T?, val followedUp: Boolean)

/**
 * One worker attempt in two parts under one [totalMs] deadline. [collect] runs through
 * [boundedWorkerRun] with [totalMs] less [reserveMs]. [settle] then always runs, with what collect
 * returned or null when its deadline came first, even when collect's cleanup used the whole reserve.
 * It cannot suspend, so it cannot hold the attempt past [totalMs]. [followUp] runs next with the same
 * value for the rest of [totalMs] by [nowMs]. A follow-up cut by that bound is cancelled and reported
 * as not done, so the attempt never outlasts [totalMs].
 */
internal suspend fun <T : Any> boundedRunThenFollowUp(
    totalMs: Long,
    reserveMs: Long,
    nowMs: () -> Long,
    collect: suspend (KeepAlive) -> T,
    settle: (T?) -> Unit = {},
    followUp: suspend (T?) -> Unit,
): FollowedUpRun<T> {
    require(reserveMs in 1 until totalMs)
    val start = nowMs()
    val collected = boundedWorkerRun(totalMs - reserveMs, collect)
    settle(collected)
    val left = (totalMs - (nowMs() - start)).coerceIn(0L, totalMs)
    val done = withTimeoutOrNull(left) { followUp(collected) } != null
    return FollowedUpRun(collected, done)
}

/** How one [runAttempt] ended for WorkManager. */
internal enum class AttemptEnd { SUCCESS, RETRY }

/**
 * Everything one [runAttempt] needs from the app. [SyncWorker] binds it to WorkManager, the
 * notifications and the history, and host tests bind it to fakes.
 */
internal class AttemptPorts(
    val gateways: WorkerRunGateways,
    val owner: String,
    val stopSource: () -> StopSource,
    /** Wraps the collection, for the worker's foreground notification and progress mirror. */
    val around: suspend (suspend () -> AutoSyncReport) -> AutoSyncReport = { it() },
    val postSummary: (AutoSyncReport) -> Unit,
    /** Re-arms the offloaded flag scan after a periodic run. */
    val rescan: suspend () -> Unit,
    /** The tiers of the days that files synced since the given wall time touch. */
    val deriveAfterSync: suspend (Long) -> Unit,
    val backfill: DeriveBackfill,
    /** Monotonic time for the attempt deadline. */
    val nowMs: () -> Long,
    /** Wall time, the start mark [deriveAfterSync] filters synced files by. */
    val wallMs: () -> Long,
    val log: (String) -> Unit,
    val warn: (String) -> Unit = log,
)

/**
 * One [SyncWorker] attempt without the WorkManager plumbing. Collection gets [SyncWorker.MAX_RUN_MS]
 * less [SyncWorker.FOLLOW_UP_RESERVE_MS]. Then the summary is posted, and in the rest of the attempt
 * the flag scan is re-armed after a periodic run and the touched days are derived.
 *
 * A collection cut by its deadline or a runner failure has no report, so the summary and the derive
 * count from a [RunTally] that hears every device result of the run (#59). A derive that does not
 * finish queues the charging backfill when the run saved files. A WorkManager stop (quota, the user's
 * Stop) still cancels the attempt, but first the summary of what was saved is posted and the backfill
 * queued, both without waiting on the stopped work.
 */
internal suspend fun runAttempt(run: WorkerRun, ports: AttemptPorts): AttemptEnd {
    val startedMs = ports.wallMs()
    val tally = RunTally<KnownDevice>()
    var told: AutoSyncReport? = null
    var followedUp = false
    fun tell(report: AutoSyncReport) {
        told = report
        if (report.shouldNotify) ports.postSummary(report)
    }
    val attempt = try {
        boundedRunThenFollowUp(
            totalMs = SyncWorker.MAX_RUN_MS,
            reserveMs = SyncWorker.FOLLOW_UP_RESERVE_MS,
            nowMs = ports.nowMs,
            collect = { protection -> collectTallied(run, ports, protection, tally) },
            settle = { collected -> tell(collected?.report ?: tally.report()) },
            followUp = { collected ->
                followUp(run, ports, startedMs, collected?.report ?: tally.report())
                followedUp = true
            },
        )
    } catch (e: CancellationException) {
        // Every device's cleanup ran before the stop left the runner, so the tally is complete here.
        val report = told ?: tally.report().also(::tell)
        if (!followedUp && report.newFiles > 0) {
            withContext(NonCancellable) { requestBackfill(ports, "auto-sync stopped; derive left to the charging backfill") }
        }
        throw e
    }
    if (!attempt.followedUp && (told?.newFiles ?: 0) > 0) {
        // The days this run touched stay stale until a full pass. Queue it rather than wait for an unrelated one.
        requestBackfill(ports, "auto-sync follow-up deadline reached; derive left to the charging backfill")
    }
    return when (val collected = attempt.collected) {
        null -> {
            ports.log("auto-sync deadline reached; releasing worker quota")
            AttemptEnd.RETRY
        }
        else -> if (collected.failed || collected.report.transientFailure) AttemptEnd.RETRY else AttemptEnd.SUCCESS
    }
}

/** What the collection part of a run ended with. [failed] when the runner itself threw, then [report] is the tally so far. */
private class Collected(val report: AutoSyncReport, val failed: Boolean)

private suspend fun collectTallied(run: WorkerRun, ports: AttemptPorts, protection: KeepAlive, tally: RunTally<KnownDevice>): Collected = try {
    val report = ports.around {
        ports.log("auto-sync run: trigger=${run.trigger ?: "PERIODIC"}")
        val runGateway = ports.gateways.forRun(ports.owner, protection, ports.stopSource, saved = tally::add)
        AutoSyncRunner(runGateway, log = ports.log).run(onlyAddress = run.onlyAddress, allKnown = run.allKnown, lanOnly = run.lanOnly)
    }
    Collected(report, failed = false)
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    ports.warn("auto-sync run failed: ${e::class.simpleName}")
    Collected(tally.report(), failed = true)
}

/**
 * After collection, inside the run's last [SyncWorker.FOLLOW_UP_RESERVE_MS]: the flag scan re-register
 * of a periodic run, then the tiers for the days that gained files, the one step that can reach the
 * deadline. [report] is the runner's, or the tally of a run cut by its deadline or a failure, so files
 * saved before the cut are still derived.
 */
private suspend fun followUp(run: WorkerRun, ports: AttemptPorts, startedMs: Long, report: AutoSyncReport) {
    if (run.trigger == null) {
        // Periodic run: the cheapest place to re-arm the offloaded flag scan, which a Bluetooth
        // toggle silently drops (stop + start, de-duplicated by the receiver).
        suspendRunCatching { ports.rescan() }.onFailure { ports.warn("flag scan re-register failed: ${it::class.simpleName}") }
    }
    if (report.newFiles > 0) {
        // Still inside the worker's run: the tiers for the days that just gained files. Older
        // stale days wait for the charging backfill.
        suspendRunCatching { ports.deriveAfterSync(startedMs) }.onFailure { ports.warn("derive failed: ${it::class.simpleName}") }
    }
}

private suspend fun requestBackfill(ports: AttemptPorts, why: String) {
    ports.log(why)
    suspendRunCatching { ports.backfill.schedule() }.onFailure { ports.warn("backfill request failed: ${it::class.simpleName}") }
}

/**
 * Every device result one worker run heard, in order, safe to add from any thread. A run cut by its
 * deadline returns no report, and this is what it saved before the cut.
 */
internal class RunTally<D : BackgroundSyncDevice> {
    private val results = mutableListOf<DeviceRunReport<D>>()

    fun add(device: D, result: BackgroundSyncResult) {
        synchronized(results) { results += DeviceRunReport(device, emptyList(), result) }
    }

    fun report(): BackgroundSyncReport<D> = synchronized(results) { BackgroundSyncReport(results.toList()) }
}

/** WorkManager's notification cancel action is an explicit user Stop; quota and OS stops are not. */
internal fun workerStopSource(reason: Int): StopSource =
    when (reason) {
        WorkInfo.STOP_REASON_CANCELLED_BY_APP, WorkInfo.STOP_REASON_USER -> StopSource.USER
        WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT -> StopSource.FGS_TIMEOUT
        else -> StopSource.SYSTEM
    }

/**
 * One [SyncWorker] run as read from its input. [onlyAddress] is the one board it is for, or null for
 * every eligible board. [trigger] is null on a periodic run.
 */
internal data class WorkerRun(val onlyAddress: String?, val allKnown: Boolean, val lanOnly: Boolean, val trigger: String?)

/** Which boards one [SyncWorker] run is for, read from its input. */
internal sealed interface RunTarget {
    /** No board named, so every eligible board. */
    data object Every : RunTarget

    /** Only [board]. */
    data class One(val board: ThingId.BleAddress) : RunTarget

    /** A board is named in a form this build cannot read, so the run does nothing. */
    data object Unreadable : RunTarget
}
