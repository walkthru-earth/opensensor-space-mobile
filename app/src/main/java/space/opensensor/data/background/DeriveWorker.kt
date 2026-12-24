package space.opensensor.data.background

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import space.opensensor.data.history.HistoryDeriver
import space.opensensor.storage.DatabaseGate

/**
 * The history backfill that a post-sync derive deferred ([HistoryDeriver.deriveAfterSync]). A full
 * [HistoryDeriver.deriveStale] pass, queued by [AutoSyncScheduler.scheduleDeriveBackfill] to run
 * only while the phone charges.
 */
@HiltWorker
class DeriveWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val historyDeriver: HistoryDeriver,
    private val database: DatabaseGate,
) : CoroutineWorker(appContext, params) {
    // The next app start derives every stale day, so a database that cannot open needs no retry here.
    override suspend fun doWork(): Result = try {
        if (database.tryOpen()) historyDeriver.deriveStale()
        Result.success()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "derive backfill failed: ${e::class.simpleName}")
        if (runAttemptCount < MAX_RETRIES) Result.retry() else Result.success()
    }

    private companion object {
        const val TAG = "DeriveWorker"
        const val MAX_RETRIES = 3
    }
}
