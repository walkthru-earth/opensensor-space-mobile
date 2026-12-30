@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, ExperimentalCoroutinesApi::class)

package space.opensensor

import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeoutOrNull
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import space.opensensor.archive.IosArchiveStore
import space.opensensor.data.archive.IosArchiveDatabase
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Which sync the Files page of one sensor shows while its Bluetooth link and its Wi-Fi session are both open. */
class DeviceFilesSyncTest {
    private val base = NSTemporaryDirectory().trimEnd('/') + "/files-sync-" + NSUUID().UUIDString()
    private val database = IosArchiveDatabase(IosArchiveStore("$base/SensorArchive", "$base/archive-partial", Dispatchers.Default), "$base/database")
    private val id = "11111111-1111-1111-1111-111111111111"
    private val wifi = "OS-5566"
    private val info = "{\"proto\":3,\"dev\":\"112233445566\",\"thing\":\"st-files-sync\"}"

    /** The file list asks for the link on Main. `runBlocking` holds the real one, so a wrong run would hang the test. */
    @BeforeTest
    fun freeMain() = Dispatchers.setMain(Dispatchers.Default)

    @AfterTest
    fun cleanUp() {
        Dispatchers.resetMain()
        database.close()
        NSFileManager.defaultManager.removeItemAtPath(base, null)
    }

    private class NoRecords : KnownRecordStorage {
        override suspend fun load() = Result.success(emptyList<KnownRecord>())
        override fun save(records: List<KnownRecord>) = Unit
        override suspend fun forget(peripheral: String) = Unit
        override suspend fun things(peripheral: String) = emptyList<String>()
    }

    private data class Shown(val running: Boolean, val done: Int, val total: Int, val notSaved: Int = 0)

    /** Both links open to one sensor, then [change], and what Files shows once it settled on [expected]. */
    private fun shows(expected: Shown, change: CompanionState.() -> Unit) = runBlocking {
        val state = CompanionState()
        val devices = DevicesBridge(state, emptyFlow(), NoRecords(), { 5 }, {}, {}, {}, {}, { _, _ -> }, { _, _ -> })
        devices.sensorOpened(id, wifi, "st-files-sync", "112233445566")
        state.connectionStarted(id)
        state.receiveInfo(info)
        state.lanSessionNoticed(wifi, true, false, CompanionNotice.LAN_CONNECTED, 0, 0, 0, 0.0)
        state.lanInfoReceived(wifi, info)
        state.change()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val files = IosDeviceFiles(id, devices, DeviceFilesActions({ null }, {}, { _, _ -> }, {}), scope, database.index, database.pruned)
            Snapshot.sendApplyNotifications()
            fun shown() = files.state.value.sync.let { Shown(it.running, it.filesDone, it.filesTotal, it.failures.size) }
            withTimeoutOrNull(5_000) { while (!files.state.value.ready || shown() != expected) delay(20) }
            assertEquals(expected, shown())
        } finally {
            // A reader still in SQLite when the database closes would crash the process.
            scope.coroutineContext.job.cancelAndJoin()
        }
    }

    private fun CompanionState.bluetoothSync(done: Int, total: Int) {
        bluetoothSyncStarted()
        bluetoothSyncProgressed(SyncProgress(done, total, 0, 0, 0.0))
    }

    private fun CompanionState.wifiSync(done: Int, total: Int) {
        lanSyncStarted(wifi)
        lanSessionNoticed(wifi, true, true, CompanionNotice.LAN_SYNCING, done, total, 0, 0.0)
    }

    @Test fun anEndedBluetoothCountNeverCoversAWifiSync() = shows(Shown(running = true, done = 2, total = 7)) {
        bluetoothSync(53, 53)
        bluetoothSyncFinished(SyncResult(SyncEnd.COMPLETE, 53, 53, 0))
        wifiSync(2, 7)
    }

    @Test fun aRunningBluetoothSyncShowsWhileWifiIsOpen() = shows(Shown(running = true, done = 12, total = 53)) {
        bluetoothSync(12, 53)
    }

    @Test fun anEndedBluetoothSyncShowsWhatItDidNotSaveWhileWifiIsOpen() = shows(Shown(running = false, done = 51, total = 53, notSaved = 2)) {
        bluetoothSync(51, 53)
        bluetoothSyncFinished(SyncResult(SyncEnd.FILES_NOT_SAVED, 53, 51, 2))
    }

    @Test fun aBluetoothSyncThatLostItsLinkCoversTheWifiSyncBeforeIt() = shows(Shown(running = false, done = 12, total = 53)) {
        clock = { 1_000 }
        wifiSync(2, 2)
        lanSyncFinished(wifi, true, SyncResult(SyncEnd.COMPLETE, 2, 2, 0))
        clock = { 2_000 }
        bluetoothSync(12, 53)
        bluetoothSyncClosed(SyncResult(SyncEnd.LINK_LOST, 53, 12, 0))
    }

    @Test fun aWifiSyncThatWaitsForItsLinkKeepsItsCount() = shows(Shown(running = true, done = 2, total = 7)) {
        wifiSync(2, 7)
        lanSessionNoticed(wifi, false, true, CompanionNotice.LAN_PAUSED, 2, 7, 0, 0.0)
    }
}
