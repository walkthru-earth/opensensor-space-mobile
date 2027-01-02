package space.opensensor

import space.opensensor.collection.SyncEndReason
import space.opensensor.data.sync.FileOutcome
import space.opensensor.data.SyncProgress as RunProgress

/**
 * The sync that Today and Files show for the sensor at [address], which records [thing]. Bluetooth and Wi-Fi can both be
 * open to it, so the running sync comes first. With none running it is the one that ended last. Read it inside
 * `snapshotFlow`.
 */
internal fun CompanionState.runFor(address: String, thing: String?): RunProgress {
    val open = connectedLanForThing(thing)
    // A run that waits for its link has no open service, so its count is read under the name the run has.
    val service = open?.takeIf { it in lanRuns }
        ?: thing?.let { wanted -> lanRuns.entries.filter { it.value.thing == wanted }.maxByOrNull { it.value.startedAtEpochMs ?: Long.MIN_VALUE }?.key }
    val wifi = service?.let { wifiProgress(it, lanRuns.getValue(it)) }
    // It also counts while its link is closed, as when it dials the sensor again or ended with the link.
    val bluetooth = bluetoothProgress().takeIf { syncOwnerId.equals(address, ignoreCase = true) && (syncBusy || lastSyncResult != null) }
    return when {
        wifi?.running == true -> wifi
        bluetooth?.running == true -> bluetooth
        else -> listOfNotNull(wifi, bluetooth).maxByOrNull { it.finishedAtEpochMs ?: Long.MIN_VALUE } ?: RunProgress()
    }
}

private fun CompanionState.wifiProgress(name: String, run: LanRunState): RunProgress {
    val session = lanSessions[name]
    return RunProgress(
        running = run.running,
        filesDone = session?.filesDone ?: 0,
        filesTotal = session?.filesTotal ?: 0,
        bytesDone = session?.bytesDone ?: 0,
        bytesTotal = session?.bytesTotal ?: 0,
        bytesPerSecond = session?.bytesPerSecond ?: 0.0,
        outcomes = notSaved(run.result),
        startedAtEpochMs = run.startedAtEpochMs,
        finishedAtEpochMs = run.finishedAtEpochMs,
        endReason = when {
            run.running -> null
            run.result != null -> run.result.endReason
            // The session closed under the run before it reported a result.
            run.interrupted -> SyncEndReason.LINK_LOST
            else -> null
        },
        savedAll = !run.running && run.result?.savedAll == true,
    )
}

private fun CompanionState.bluetoothProgress(): RunProgress {
    val progress = syncProgress
    val result = lastSyncResult
    return RunProgress(
        running = syncBusy,
        filesDone = progress?.filesDone ?: 0,
        filesTotal = progress?.filesTotal ?: 0,
        bytesDone = progress?.receivedBytes ?: 0,
        bytesTotal = progress?.bytesTotal ?: 0,
        bytesPerSecond = progress?.bytesPerSecond ?: 0.0,
        outcomes = notSaved(result),
        startedAtEpochMs = syncStartedAtEpochMs,
        finishedAtEpochMs = syncFinishedAtEpochMs.takeIf { !syncBusy && result != null },
        endReason = result?.endReason?.takeIf { !syncBusy },
        savedAll = !syncBusy && result?.savedAll == true,
    )
}

/** The files a run did not save. One that iOS only counted has no name. */
private fun notSaved(result: SyncResult?): List<FileOutcome> {
    val known = result?.failures.orEmpty().map { FileOutcome.Failed(it.name, it.problem.name, storage = it.problem.name == "STORAGE") }
    return known + List(((result?.notSaved ?: 0) - known.size).coerceAtLeast(0)) { FileOutcome.Failed(name = "", message = "") }
}
