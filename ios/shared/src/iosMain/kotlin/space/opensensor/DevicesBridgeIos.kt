package space.opensensor

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import platform.Foundation.NSData
import platform.Foundation.NSDate
import platform.Foundation.timeIntervalSince1970
import space.opensensor.data.history.LatestDays
import space.opensensor.data.history.MetricCatalog
import space.opensensor.data.local.database.KnownDevice
import space.opensensor.data.local.database.KnownDeviceDao
import space.opensensor.data.local.database.ThingEpoch
import space.opensensor.data.local.database.ThingEpochDao
import space.opensensor.data.protocol.Advertisement
import space.opensensor.data.sync.DismissedSetups
import space.opensensor.settings.iosDismissedSetupStore

/**
 * The known records in the Room `known_device` table Android uses (#303). Names, things and ids
 * only. The LAN token stays in the Keychain, so its column stays empty on iOS. Earlier things are
 * the table's thing epochs. A save only adds or refreshes rows. Only [forget] removes a row and its
 * epochs, as on Android, so a failed or partial read never leads to a delete (#394). A save never
 * replaces a hardware id the bridge has not read, so a failed read cannot let a changed id through
 * (#407). Reads, saves and forgets leave the main thread in the order they were made, one at a time.
 */
internal class RoomKnownRecords(
    private val devices: KnownDeviceDao,
    private val epochs: ThingEpochDao,
    /** Returns once the database is open. Every operation waits for it, so none is lost or answered wrong. */
    private val awaitOpen: suspend () -> Unit = {},
) : KnownRecordStorage {
    private sealed interface Op {
        class Save(val list: List<KnownRecord>) : Op

        class Forget(val address: String, val done: CompletableDeferred<Unit>) : Op

        class Load(val done: CompletableDeferred<Result<List<KnownRecord>>>) : Op

        class Things(val address: String, val done: CompletableDeferred<List<String>>) : Op
    }

    /**
     * Addresses whose saved hardware id the bridge has seen, through a read or a save of its own.
     * Only the queue's one consumer touches it.
     */
    private val vouched = HashSet<String>()

    private val ops = Channel<Op>(Channel.UNLIMITED)

    init {
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            for (op in ops) {
                awaitOpen()
                when (op) {
                    is Op.Save -> try {
                        write(op.list)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        println("known sensors not saved: ${e::class.simpleName}")
                    }
                    is Op.Forget -> answer(op.done) {
                        devices.forget(op.address)
                        vouched -= op.address
                    }
                    is Op.Load -> op.done.complete(
                        try {
                            Result.success(read())
                        } catch (e: CancellationException) {
                            op.done.cancel(e)
                            throw e
                        } catch (e: Exception) {
                            println("known sensors not read: ${e::class.simpleName}")
                            Result.failure(e)
                        },
                    )
                    is Op.Things -> answer(op.done) { savedThings(op.address) }
                }
            }
        }
    }

    private suspend fun <T> answer(done: CompletableDeferred<T>, block: suspend () -> T) {
        try {
            done.complete(block())
        } catch (e: CancellationException) {
            done.completeExceptionally(e)
            throw e
        } catch (e: Exception) {
            done.completeExceptionally(e)
        }
    }

    // Off the main thread. A row with an invalid thing or hardware id is left out and left alone.
    override suspend fun load(): Result<List<KnownRecord>> {
        val done = CompletableDeferred<Result<List<KnownRecord>>>()
        ops.send(Op.Load(done))
        return done.await()
    }

    /** Vouches for the rows only once the whole read worked, so a read that fails partway vouches for none. */
    private suspend fun read(): List<KnownRecord> {
        val list = devices.allByLastConnected().mapNotNull { row ->
            val thing = row.thing?.takeIf(SyncWire::isThingId) ?: return@mapNotNull null
            val device = row.deviceId?.takeIf { HARDWARE_ID.matches(it) } ?: return@mapNotNull null
            val older = epochs.forDevice(row.address).sortedByDescending { it.firstSeenEpochMs }.map { it.thing }.filter { it != thing }.distinct()
            KnownRecord(row.address, row.name, thing, device.lowercase(), row.lastConnectedEpochMs, older, row.firmware)
        }
        list.forEach { vouched += it.peripheral }
        return list
    }

    override suspend fun things(peripheral: String): List<String> {
        val done = CompletableDeferred<List<String>>()
        ops.send(Op.Things(peripheral.uppercase(), done))
        return done.await()
    }

    /** The row's Thing and every epoch's at [address], newest first, whatever the read listed. */
    private suspend fun savedThings(address: String): List<String> =
        (listOfNotNull(devices.get(address)?.thing) + epochs.forDevice(address).sortedByDescending { it.firstSeenEpochMs }.map { it.thing }).distinct()

    override fun save(records: List<KnownRecord>) {
        ops.trySend(Op.Save(records))
    }

    override suspend fun forget(peripheral: String) {
        val done = CompletableDeferred<Unit>()
        ops.send(Op.Forget(peripheral.uppercase(), done))
        done.await()
    }

    /**
     * Adds or refreshes each of [list] and its epochs. Never removes a row. A valid hardware id saved
     * at an address the bridge has not read stays, so the continuity check sees it at the next start.
     */
    internal suspend fun write(list: List<KnownRecord>) {
        for (r in list) {
            val address = r.peripheral.uppercase()
            val seen = r.lastSeenMs ?: 0L
            val old = devices.get(address)
            val unseen = old?.deviceId?.takeIf { address !in vouched && HARDWARE_ID.matches(it) && !it.equals(r.device, ignoreCase = true) }
            if (unseen != null) println("known sensor kept its saved hardware id")
            val device = unseen ?: r.device
            devices.upsert(
                KnownDevice(
                    address = address,
                    name = r.name,
                    thing = r.thing,
                    deviceId = device,
                    firmware = r.firmware ?: old?.firmware,
                    lastSeenEpochMs = seen,
                    lastConnectedEpochMs = r.lastSeenMs,
                ),
            )
            // Older things first seen before the current one, newest of them last before it.
            r.olderThings.asReversed().forEachIndexed { i, older ->
                epochs.recordIfAbsent(ThingEpoch(address, older, device, seen - r.olderThings.size + i, observedFromAuthenticatedBle = true))
            }
            epochs.recordIfAbsent(ThingEpoch(address, r.thing, device, seen, observedFromAuthenticatedBle = true))
            if (unseen == null) vouched += address
        }
    }

    private companion object {
        val HARDWARE_ID = Regex("[0-9a-fA-F]{12}")
    }
}

/**
 * Builds the My devices bridge over the app's [state] and the shared [sync] engine's receipt
 * index. Swift passes its adapter calls. [forget] receives the peripheral id and, when known, the
 * hardware id whose Keychain credential to remove. [collect] receives the sensor id and the Wi-Fi
 * service name when the step goes over Wi-Fi. Each card's day comes from the History tiers. A
 * forgotten sensor's Discover cells are dropped from the archive database.
 */
fun devicesBridge(
    state: CompanionState,
    sync: SensorSync,
    startScan: () -> Unit,
    tapScan: () -> Unit,
    findScan: () -> Unit,
    stopScan: () -> Unit,
    forget: (peripheral: String, device: String?) -> Unit,
    collect: (id: String, wifiName: String?) -> Unit,
): DevicesBridge = DevicesBridge(
    state = state,
    archive = sync.index.observeAll(),
    storage = RoomKnownRecords(IosArchive.knownDevices, IosArchive.thingEpochs, IosArchive.gate::awaitOpen),
    now = { (NSDate().timeIntervalSince1970 * 1000.0).toLong() },
    startScan = startScan,
    tapScan = tapScan,
    findScan = findScan,
    stopScan = stopScan,
    forget = forget,
    collect = collect,
    latestDay = { LatestDays.observe(IosArchive.tiers, it, MetricCatalog.shared.observe(it, IosArchive.index)) },
    forgetPlaces = IosArchive::forgetPlaces,
    thingGone = { HostedPlaceIos.receipts.forget(it) },
    forgetSettings = settingsRepository::forgetSensor,
    nicknames = settingsRepository.nicknames,
    // Built once per process, so its scope and its file live as long as the app.
    dismissedSetups = iosDismissedSetupStore().let { DismissedSetups(it.ids, MainScope(), it::set) },
)

/**
 * A foreground scan result with [name] from the advert, [heldName] from CoreBluetooth and the advert's opensensor service data, nil when it carried none.
 * Only the flags byte is kept, so the setup watch can read the setup bit (#272).
 */
fun CompanionState.deviceFound(id: String, name: String?, heldName: String?, rssi: Int, serviceData: NSData?) =
    deviceFound(id, name, rssi, advertFlags = Advertisement.decode(serviceData?.toByteArray())?.flags, heldName = heldName)
