package space.opensensor

import space.opensensor.collection.SyncEndReason
import space.opensensor.data.sync.FileOutcome
import space.opensensor.data.SyncProgress as RunProgress

/**
 * The sync that Today and Files show for the sensor at [address], which records [thing]. Bluetooth and Wi-Fi can both be
 * open to it, so the running sync comes first. With none running it is the last one over Wi-Fi while Wi-Fi is open or
 * Bluetooth is not, else the last one over Bluetooth. Read it inside `snapshotFlow`.
 */
internal fun CompanionState.runFor(address: String, thing: String?): RunProgress {
    val wifi = connectedLanForThing(thing)
    val wifiRun = wifi?.let(lanRuns::get)
        ?: thing?.let { wanted -> lanRuns.values.filter { it.thing == wanted }.maxByOrNull { it.startedAtEpochMs ?: Long.MIN_VALUE } }
    val selected = selectedId.equals(address, ignoreCase = true)
    // A run whose Bluetooth link dropped is dialling it again, so it still counts.
    val bluetooth = selected || reconnectingId.equals(address, ignoreCase = true)
    return when {
        wifiRun?.running == true -> wifiProgress(wifi, wifiRun)
        bluetooth && syncBusy -> bluetoothProgress()
        wifi != null || (!selected && wifiRun != null) -> wifiProgress(wifi, wifiRun)
        bluetooth -> bluetoothProgress()
        else -> RunProgress()
    }
}

private fun CompanionState.wifiProgress(name: String?, run: LanRunState?): RunProgress {
    val session = name?.let(lanSessions::get)
    return RunProgress(
        running = run?.running == true,
        filesDone = session?.filesDone ?: 0,
        filesTotal = session?.filesTotal ?: 0,
        bytesDone = session?.bytesDone ?: 0,
        bytesTotal = session?.bytesTotal ?: 0,
        bytesPerSecond = session?.bytesPerSecond ?: 0.0,
        outcomes = notSaved(run?.result),
        startedAtEpochMs = run?.startedAtEpochMs,
        finishedAtEpochMs = run?.finishedAtEpochMs,
        endReason = when {
            run == null || run.running -> null
            run.result != null -> run.result.endReason
            // The session closed under the run before it reported a result.
            run.interrupted -> SyncEndReason.LINK_LOST
            else -> null
        },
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
    )
}

/** The files a run did not save. One that iOS only counted has no name. */
private fun notSaved(result: SyncResult?): List<FileOutcome> {
    val known = result?.failures.orEmpty().map { FileOutcome.Failed(it.name, it.problem.name, storage = it.problem.name == "STORAGE") }
    return known + List(((result?.notSaved ?: 0) - known.size).coerceAtLeast(0)) { FileOutcome.Failed(name = "", message = "") }
}
