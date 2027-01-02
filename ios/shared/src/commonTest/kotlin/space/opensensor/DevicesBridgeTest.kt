package space.opensensor

import androidx.compose.runtime.snapshots.Snapshot
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import space.opensensor.archive.ArchiveRecord
import space.opensensor.data.DeviceContinuityPolicy
import space.opensensor.data.DeviceMessage
import space.opensensor.data.ble.TransportKind
import space.opensensor.data.history.LatestDay
import space.opensensor.data.protocol.Advertisement
import space.opensensor.data.sync.DismissedSetups
import space.opensensor.data.sync.ThingSetupWatch
import space.opensensor.devices.ActiveLink
import space.opensensor.devices.ArchiveGlance
import space.opensensor.devices.DeviceListMerge
import space.opensensor.devices.DevicesAction
import space.opensensor.devices.KnownSensor
import space.opensensor.devices.LinkPhase
import space.opensensor.devices.NearbySensor
import space.opensensor.devices.SetupRequest
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics
import space.opensensor.settings.DismissedSetupStore
import space.opensensor.strings.UiText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DevicesBridgeTest {
    init {
        AirFamily.install()
    }

    private val a = "11111111-1111-1111-1111-111111111111"
    private val b = "22222222-2222-2222-2222-222222222222"

    /** Saves add or refresh, as Room does. Only [forget] removes a record. */
    private class MemoryStorage(var records: List<KnownRecord> = emptyList()) : KnownRecordStorage {
        override suspend fun load(): Result<List<KnownRecord>> = Result.success(records)
        override fun save(records: List<KnownRecord>) {
            val saved = records.mapTo(HashSet()) { it.peripheral.uppercase() }
            this.records = records + this.records.filterNot { it.peripheral.uppercase() in saved }
        }
        override suspend fun forget(peripheral: String) {
            records = records.filterNot { it.peripheral.equals(peripheral, ignoreCase = true) }
        }
        override suspend fun things(peripheral: String): List<String> =
            records.filter { it.peripheral.equals(peripheral, ignoreCase = true) }.flatMap { listOf(it.thing) + it.olderThings }
    }

    private class Calls {
        val forgotten = mutableListOf<Pair<String, String?>>()
        val collected = mutableListOf<Pair<String, String?>>()
        val placesForgotten = mutableListOf<List<String>>()
        val settingsForgotten = mutableListOf<String>()
    }

    private fun bridge(state: CompanionState = CompanionState(), storage: KnownRecordStorage = MemoryStorage(), calls: Calls = Calls(), now: Long = 5) =
        DevicesBridge(
            state = state,
            archive = emptyFlow(),
            storage = storage,
            now = { now },
            startScan = {},
            tapScan = {},
            findScan = {},
            stopScan = {},
            forget = { p, d -> calls.forgotten += p to d },
            collect = { id, wifi -> calls.collected += id to wifi },
            forgetPlaces = { calls.placesForgotten += it },
            forgetSettings = { calls.settingsForgotten += it },
        )

    @Test fun setupFindScansOverBluetoothOnlyAndNeverBrowsesTheLocalNetwork() {
        val scans = mutableListOf<String>()
        val bridge = DevicesBridge(
            state = CompanionState(),
            archive = emptyFlow(),
            storage = MemoryStorage(),
            now = { 5 },
            startScan = { scans += "screen" },
            tapScan = { scans += "tap" },
            findScan = { scans += "bluetooth" },
            stopScan = { scans += "stop" },
            forget = { _, _ -> },
            collect = { _, _ -> },
        )
        bridge.startFind()
        bridge.stopFind()
        assertEquals(listOf("bluetooth", "stop"), scans, "setup Find never runs the browse that may ask for local network")
        bridge.scanTapped()
        assertEquals("tap", scans.last(), "only a Scan tap on My devices browses")
    }

    @Test fun aSensorAskingForSetupOpensTheWizardOncePerForegroundSession() = runTest {
        var heard = 5L
        val state = CompanionState().apply {
            clock = { heard }
            deviceFound(b, "OS-b", -50, advertFlags = Advertisement.FLAG_SETUP)
        }
        // The list waits for the archive index, so this one emits an empty index.
        val bridge = DevicesBridge(state, flowOf(emptyList()), MemoryStorage(), { 6 }, {}, {}, {}, {}, { _, _ -> }, { _, _ -> })
        val controller = bridge.controller(backgroundScope)
        val opens = mutableListOf<SetupRequest>()
        backgroundScope.launch { controller.setupOpens.collect { opens += it } }
        val asking = controller.state.first { s -> s.list.nearby.any { it.needsSetup } }
        assertEquals(1, asking.setupCount)
        runCurrent()
        assertEquals(listOf(SetupRequest(b, "OS-b", known = false, auto = true)), opens)
        bridge.endSetupSession()
        // An advert from the last session claims nothing, so the row loses its flag and nothing opens.
        val cleared = controller.state.first { s -> s.list.nearby.none { it.needsSetup } }
        assertEquals(0, cleared.setupCount)
        heard = 7
        state.deviceFound(b, "OS-b", -50, advertFlags = Advertisement.FLAG_SETUP)
        Snapshot.sendApplyNotifications()
        controller.state.first { s -> s.list.nearby.any { it.needsSetup } }
        runCurrent()
        assertEquals(2, opens.size, "the next session opens once it hears the sensor again")
    }

    @Test fun aDismissedSensorStaysClosedAfterARestartUntilItIsAdded() = runTest {
        val store = object : DataStore<Preferences> {
            override val data = MutableStateFlow(emptyPreferences())
            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences) = transform(data.value).also { data.value = it }
        }

        /** The app from its start. Returns the sensors whose wizard opened by itself and the setup watch. */
        suspend fun start(vararg near: String): Pair<List<String>, ThingSetupWatch> {
            val saved = DismissedSetupStore(store)
            val state = CompanionState().apply {
                clock = { 5 }
                near.forEach { deviceFound(it, "OS", -50, advertFlags = Advertisement.FLAG_SETUP) }
            }
            val bridge = DevicesBridge(
                state, flowOf(emptyList()), MemoryStorage(), { 6 }, {}, {}, {}, {}, { _, _ -> }, { _, _ -> },
                dismissedSetups = DismissedSetups(saved.ids, backgroundScope, saved::set),
            )
            val controller = bridge.controller(backgroundScope)
            val opens = mutableListOf<String>()
            backgroundScope.launch { controller.setupOpens.collect { opens += it.id } }
            controller.state.first { s -> s.list.nearby.count { it.needsSetup } == near.size }
            runCurrent()
            return opens to bridge.setup
        }

        val (first, watch) = start(b)
        assertEquals(listOf(b), first)
        watch.offerClosed(b)
        runCurrent()
        assertEquals(emptyList(), start(b).first, "a restart leaves it closed")
        val (withAnother, later) = start(b, a)
        assertEquals(listOf(a), withAnother, "another new sensor still opens")
        later.added(b)
        runCurrent()
        assertEquals(listOf(b), start(b).first, "an added sensor left the list")
    }

    @Test fun theSavedNameOfASensorFollowsEachConnection() = runTest {
        val bridge = DevicesBridge(CompanionState(), flowOf(emptyList()), MemoryStorage(), { 5 }, {}, {}, {}, {}, { _, _ -> }, { _, _ -> })
        val names = mutableListOf<String?>()
        backgroundScope.launch { bridge.savedNames(a.lowercase()).collect { names += it } }
        runCurrent()
        for ((peripheral, name) in listOf(a to "Kitchen", b to "Garage", a to "Office")) {
            val hex = if (peripheral == a) "aabbccddeeff" else "112233445566"
            assertTrue(bridge.sensorOpened(peripheral, name, "st-$hex", hex).accepted)
            runCurrent()
        }
        assertEquals(listOf(null, "Kitchen", "Office"), names)
    }

    @Test fun mergeListsRecordsAndCredentialsOncePerPeripheral() {
        val records = listOf(KnownRecord(a, "Kitchen", "st-a", "aabbccddeeff", 10))
        val credentials = listOf(
            KnownRecord(a.lowercase(), null, "st-a", "AABBCCDDEEFF", null),
            KnownRecord(b, null, "st-b", "112233445566", null),
        )
        val merged = IosKnown.merge(records, credentials)
        assertEquals(listOf(a, b), merged.map { it.id })
        assertEquals("Kitchen", merged[0].name, "the record names the sensor")
        assertEquals(10L, merged[0].lastSeenMs)
        assertTrue(merged[0].hasWifiAccess, "the credential is matched by hardware id, any case")
        assertTrue(merged[1].hasWifiAccess)
        assertNull(merged[1].name)
        assertFalse(IosKnown.merge(records, emptyList()).single().hasWifiAccess)
        assertFalse(
            IosKnown.merge(records, listOf(KnownRecord(a, null, "older-thing", "aabbccddeeff", null))).single().hasWifiAccess,
            "a token for an earlier thing cannot grant current Wi-Fi access",
        )
    }

    @Test fun savedRecordsLoadBeforeAnySensorOpens() {
        val saved = KnownRecord(a, "Kitchen", "st-a", "aabbccddeeff", 10, olderThings = listOf("st-old"))
        val bridge = bridge(storage = MemoryStorage(listOf(saved)))
        assertEquals(listOf("st-a", "st-old"), bridge.thingsFor(a))
        val rejected = bridge.sensorOpened(a, "Other", "st-other", "112233445566")
        assertFalse(rejected.accepted, "the saved hardware id guards the first open")
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aSensorOpenedBeforeTheSavedRecordsAnswerIsRefusedAndTheStartNeverWaits() = runTest {
        val saved = KnownRecord(a, "Kitchen", "st-a", "aabbccddeeff", 10)
        val answer = CompletableDeferred<Unit>()
        val slow = object : KnownRecordStorage {
            override suspend fun load(): Result<List<KnownRecord>> {
                answer.await()
                return Result.success(listOf(saved))
            }
            override fun save(records: List<KnownRecord>) = Unit
            override suspend fun forget(peripheral: String) = Unit
            override suspend fun things(peripheral: String): List<String> = emptyList()
        }
        val bridge = DevicesBridge(CompanionState(), emptyFlow(), slow, { 5 }, {}, {}, {}, {}, { _, _ -> }, { _, _ -> }, forgetScope = backgroundScope)
        assertTrue(bridge.knownNow().isEmpty(), "the bridge is built before the read answers")

        val early = bridge.sensorOpened(a, "Other", "st-other", "112233445566")
        assertFalse(early.accepted, "no sensor opens before the continuity check can see the saved ones")
        assertEquals(CompanionNotice.VERIFICATION_FAILED, early.notice)

        answer.complete(Unit)
        runCurrent()
        assertEquals(listOf(a), bridge.knownNow().map { it.id })
        assertEquals(CompanionNotice.HARDWARE_CHANGED, bridge.sensorOpened(a, "Other", "st-other", "112233445566").notice)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun theOpenWaitsForTheSavedRecordsThenChecksAgainstThem() = runTest {
        val saved = KnownRecord(a, "Kitchen", "st-a", "aabbccddeeff", 10)
        val answer = CompletableDeferred<Unit>()
        val slow = object : KnownRecordStorage {
            override suspend fun load(): Result<List<KnownRecord>> {
                answer.await()
                return Result.success(listOf(saved))
            }
            override fun save(records: List<KnownRecord>) = Unit
            override suspend fun forget(peripheral: String) = Unit
            override suspend fun things(peripheral: String): List<String> = emptyList()
        }
        val bridge = DevicesBridge(CompanionState(), emptyFlow(), slow, { 5 }, {}, {}, {}, {}, { _, _ -> }, { _, _ -> }, forgetScope = backgroundScope)
        val opened = mutableListOf<SensorOpenResult>()
        bridge.afterRecordsRead { opened += bridge.sensorOpened(a, "Other", "st-other", "112233445566") }
        runCurrent()
        assertTrue(opened.isEmpty(), "Swift holds INFO while the read is pending")

        answer.complete(Unit)
        runCurrent()
        assertEquals(listOf(CompanionNotice.HARDWARE_CHANGED), opened.map { it.notice }, "the saved hardware id guards the open")

        // Once read, the block runs at once.
        var ranAtOnce = false
        bridge.afterRecordsRead { ranAtOnce = true }
        assertTrue(ranAtOnce)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aReadSlowerThanTheWaitStillRefusesTheOpen() = runTest {
        val slow = object : KnownRecordStorage {
            override suspend fun load(): Result<List<KnownRecord>> = awaitCancellation()
            override fun save(records: List<KnownRecord>) = Unit
            override suspend fun forget(peripheral: String) = Unit
            override suspend fun things(peripheral: String): List<String> = emptyList()
        }
        val bridge = DevicesBridge(CompanionState(), emptyFlow(), slow, { 5 }, {}, {}, {}, {}, { _, _ -> }, { _, _ -> }, forgetScope = backgroundScope)
        val opened = mutableListOf<SensorOpenResult>()
        bridge.afterRecordsRead { opened += bridge.sensorOpened(a, "Kitchen", "st-a", "aabbccddeeff") }
        advanceTimeBy(DevicesBridge.RECORDS_WAIT_MS - 1)
        assertTrue(opened.isEmpty())
        advanceTimeBy(2)
        assertEquals(listOf(CompanionNotice.VERIFICATION_FAILED), opened.map { it.notice }, "after the wait the open fails closed")
    }

    /** The first read fails, and the next one answers once [answer] completes. */
    private class FailsOnce(private val saved: List<KnownRecord>) : KnownRecordStorage {
        val answer = CompletableDeferred<Unit>()
        var loads = 0
        override suspend fun load(): Result<List<KnownRecord>> {
            if (++loads == 1) return Result.failure(IllegalStateException("disk"))
            answer.await()
            return Result.success(saved)
        }
        override fun save(records: List<KnownRecord>) = Unit
        override suspend fun forget(peripheral: String) = Unit
        override suspend fun things(peripheral: String): List<String> = emptyList()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun theSavedSensorsComeBackOnceALaterReadWorks() = runTest {
        val storage = FailsOnce(listOf(KnownRecord(a, "Kitchen", "st-a", "aabbccddeeff", 10)))
        val bridge = DevicesBridge(CompanionState(), emptyFlow(), storage, { 5 }, {}, {}, {}, {}, { _, _ -> }, { _, _ -> }, forgetScope = backgroundScope)
        runCurrent()
        assertTrue(bridge.sensorOpened(b, "Porch", "st-b", "112233445566").accepted)

        advanceTimeBy(DevicesBridge.LONGEST_RETRY_MS + 1)
        // While the read waits for the database no sensor opens, since its saved identity is not known yet.
        assertEquals(CompanionNotice.VERIFICATION_FAILED, bridge.sensorOpened(a, "Other", "st-other", "112233445566").notice)
        storage.answer.complete(Unit)
        runCurrent()

        assertEquals(listOf(b, a), bridge.known.value.map { it.peripheral }, "the sensor opened meanwhile stays")
        assertEquals(CompanionNotice.HARDWARE_CHANGED, bridge.sensorOpened(a, "Other", "st-other", "112233445566").notice)
        advanceTimeBy(DevicesBridge.LONGEST_RETRY_MS * 3)
        assertEquals(2, storage.loads, "a read that worked is the last")
    }

    @Test fun aForgetAfterAFailedReadDropsTheCellsOfEveryStoredThing() = runTest {
        val storage = object : KnownRecordStorage {
            override suspend fun load(): Result<List<KnownRecord>> = Result.failure(IllegalStateException("disk"))
            override fun save(records: List<KnownRecord>) = Unit
            override suspend fun forget(peripheral: String) = Unit
            override suspend fun things(peripheral: String): List<String> = listOf("st-a", "st-a-old")
        }
        val calls = Calls()
        val bridge = bridge(storage = storage, calls = calls)
        assertTrue(bridge.sensorOpened(a, "Kitchen", "st-a", "aabbccddeeff").accepted)

        bridge.forgetNow(a)

        assertEquals(setOf("st-a", "st-a-old"), calls.placesForgotten.single().toSet(), "the older Thing the read missed loses its cell too")
    }

    @Test fun aFailedReadListsNoSavedSensorAndRemovesNone() = runTest {
        val storage = object : KnownRecordStorage {
            val saved = mutableListOf<List<KnownRecord>>()
            val forgotten = mutableListOf<String>()
            override suspend fun load(): Result<List<KnownRecord>> = Result.failure(IllegalStateException("disk"))
            override fun save(records: List<KnownRecord>) {
                saved += records
            }
            override suspend fun forget(peripheral: String) {
                forgotten += peripheral
            }
            override suspend fun things(peripheral: String): List<String> = emptyList()
        }
        val bridge = bridge(storage = storage)
        assertTrue(bridge.knownNow().isEmpty())
        assertTrue(bridge.sensorOpened(b, "Porch", "st-b", "112233445566").accepted, "a sensor still opens after a failed read")
        assertEquals(listOf(b), storage.saved.last().map { it.peripheral }, "the save names only what this run saw")
        assertTrue(storage.forgotten.isEmpty(), "only a Forget removes a record, so the sensors the read missed stay saved")
    }

    @Test fun changedHardwareCannotReplaceSavedIdentityOrItsArchiveThing() {
        val storage = MemoryStorage()
        val bridge = bridge(storage = storage)
        assertTrue(bridge.sensorOpened(a, "Kitchen", "st-a", "aabbccddeeff").accepted)
        val saved = storage.records
        val rejected = bridge.sensorOpened(a, "Other", "st-other", "112233445566")
        assertFalse(rejected.accepted)
        assertEquals(CompanionNotice.HARDWARE_CHANGED, rejected.notice)
        assertNull(rejected.credentialToRemove)
        assertEquals(saved, storage.records)
        assertEquals(listOf("st-a"), bridge.thingsFor(a))
        assertEquals("aabbccddeeff", bridge.deviceFor(a))
    }

    @Test fun sameHardwareNewThingPreservesOldEpochAndInvalidatesToken() {
        val storage = MemoryStorage()
        val bridge = bridge(storage = storage)
        bridge.sensorOpened(a, "Kitchen", "st-a", "aabbccddeeff")
        bridge.credentialsChanged(listOf(a), listOf("st-a"), listOf("aabbccddeeff"))
        val changed = bridge.sensorOpened(a, "Kitchen", "st-b", "AABBCCDDEEFF")
        assertTrue(changed.accepted)
        assertEquals("aabbccddeeff", changed.credentialToRemove)
        assertEquals(listOf("st-b", "st-a"), bridge.thingsFor(a))
        assertEquals(listOf("st-b", "st-a"), bridge(storage = storage).thingsFor(a), "epochs survive app restart")
        bridge.credentialsChanged(emptyList(), emptyList(), emptyList())
        assertFalse(bridge.knownNow().single().hasWifiAccess)
        bridge.sensorOpened(a, "Kitchen", "st-c", "aabbccddeeff")
        assertEquals(listOf("st-c", "st-b", "st-a"), bridge.thingsFor(a))
    }

    /** The receipt of a hosted place belongs to the old UUID. Its files and cells stay until the sensor is removed. */
    @Test fun aNewThingDropsTheReceiptOfTheOldOne() = runTest {
        val gone = mutableListOf<String>()
        val removed = mutableListOf<List<String>>()
        val bridge = DevicesBridge(
            state = CompanionState(),
            archive = emptyFlow(),
            storage = MemoryStorage(),
            now = { 5 },
            startScan = {},
            tapScan = {},
            findScan = {},
            stopScan = {},
            forget = { _, _ -> },
            collect = { _, _ -> },
            forgetPlaces = { removed += it },
            thingGone = { gone += it },
            forgetScope = this,
        )
        repeat(2) { bridge.sensorOpened(a, "Kitchen", "st-a", "aabbccddeeff") }
        runCurrent()
        assertEquals(emptyList(), gone)
        repeat(2) { bridge.sensorOpened(a, "Kitchen", "st-b", "aabbccddeeff") }
        runCurrent()
        assertEquals(listOf("st-a"), gone)
        assertEquals(emptyList(), removed)
    }

    @Test fun aReflashWithANewHardwareIdIsPinnedAgainAndDropsTheOldCredential() {
        val storage = MemoryStorage()
        val bridge = bridge(storage = storage)
        assertTrue(bridge.sensorOpened(a, "Kitchen", "st-a", "aabbccddeeff", "fw-1").accepted)
        bridge.credentialsChanged(listOf(a), listOf("st-a"), listOf("aabbccddeeff"))
        val reflashed = bridge.sensorOpened(a, "Kitchen", "st-a", "112233445566", "fw-2")
        assertTrue(reflashed.accepted)
        assertEquals("aabbccddeeff", reflashed.credentialToRemove, "the credential names the old hardware id")
        assertEquals("112233445566", bridge.deviceFor(a))
        assertEquals("fw-2", storage.records.single().firmware)
        assertEquals(listOf("st-a"), bridge.thingsFor(a), "the same Thing, no new epoch")
    }

    @Test fun aNewHardwareIdUnderTheSameFirmwareIsRefused() {
        val bridge = bridge()
        bridge.sensorOpened(a, "Kitchen", "st-a", "aabbccddeeff", "fw-1")
        val refused = bridge.sensorOpened(a, "Kitchen", "st-a", "112233445566", "fw-1")
        assertFalse(refused.accepted)
        assertEquals(CompanionNotice.HARDWARE_CHANGED, refused.notice)
        assertEquals("aabbccddeeff", bridge.deviceFor(a))
    }

    @Test fun aKeychainOnlyRecordCannotRepinTheHardwareId() {
        val bridge = bridge()
        bridge.credentialsChanged(listOf(a), listOf("st-a"), listOf("aabbccddeeff"))
        assertFalse(bridge.sensorOpened(a, "Kitchen", "st-a", "112233445566", "fw-2").accepted, "no firmware of a last session")
    }

    @Test fun wifiServicesMatchEveryKnownThingByItsHash() {
        val thing = "0f1e2d3c-4b5a-4978-8695-a4b3c2d1e0f0"
        val state = CompanionState()
        val bridge = bridge(state = state)
        assertNull(state.lanThing("7f346482"), "nothing known yet")
        bridge.sensorOpened(a, "Kitchen", thing, "aabbccddeeff", "fw-1")
        assertEquals(thing, state.lanThing("7f346482"))
        bridge.credentialsChanged(listOf(b), listOf("fixture"), listOf("112233445566"))
        assertEquals("fixture", state.lanThing("bb8d19f2"), "a Keychain-only Thing matches too")
        assertNull(state.lanThing("00000000"))
        assertNull(state.lanThing("7F346482"))
        assertNull(state.lanThing(null))
        assertFalse(state.isThingHash("7f34648"))
        assertTrue(state.isThingHash("7f346482"))
        state.lanScanStarted()
        state.lanSensorsFound(listOf("aq-kitchen", "aq-unknown"), listOf(thing, ""))
        assertEquals(listOf(thing, null), bridge.wifiNow().map { it.thing }, "an unmatched service has no thing")
        assertNull(bridge.peripheralForLan("aq-unknown"))
    }

    @Test fun keychainOnlyEnrollmentAlsoPinsHardwareAndThing() {
        val bridge = bridge()
        bridge.credentialsChanged(listOf(a), listOf("st-a"), listOf("aabbccddeeff"))
        assertFalse(bridge.sensorOpened(a, "Other", "st-b", "112233445566").accepted)
        val accepted = bridge.sensorOpened(a, "Kitchen", "st-b", "aabbccddeeff")
        assertTrue(accepted.accepted)
        assertEquals("aabbccddeeff", accepted.credentialToRemove)
        assertEquals(listOf("st-b", "st-a"), bridge.thingsFor(a))
    }

    @Test fun glanceCountsFilesPerThing() {
        fun record(thing: String, synced: Long, last: Long?) = ArchiveRecord(thing, "f$synced", 1, 1, "sha", synced, "d", lastUtcNs = last)
        val glance = IosKnown.glance(listOf(record("s", 1, 100), record("s", 3, null), record("t", 2, 7)))
        assertEquals(2, glance.getValue("s").files)
        assertEquals(3L, glance.getValue("s").lastSyncedMs)
        assertEquals(100L, glance.getValue("s").lastDataUtcNs)
        assertNull(glance.getValue("s").lastDay, "the index alone has no day")
        assertEquals(1, glance.getValue("t").files)
    }

    @Test fun glancesJoinEachThingsLatestDay() = runTest {
        val day = LatestDay(86_400, 12f, 0.5f, AirMetrics.PM25)
        val glances = MutableStateFlow(mapOf("s" to ArchiveGlance(2, 3, 100), "t" to ArchiveGlance(1, 2, 7)))
        val days = mapOf("s" to MutableStateFlow<LatestDay?>(null), "t" to MutableStateFlow<LatestDay?>(null))
        val out = IosKnown.withDays(glances) { days.getValue(it) }
        assertNull(out.first().getValue("s").lastDay, "files show before the tiers answer")
        days.getValue("s").value = day
        assertEquals(day, out.first { it.getValue("s").lastDay != null }.getValue("s").lastDay)
        assertNull(out.first().getValue("t").lastDay)
        assertEquals(emptyMap(), IosKnown.withDays(flowOf(emptyMap())) { error("no thing") }.first { it.isEmpty() })
    }

    @Test fun aSlowOrFailingDayNeverHoldsBackAnotherThing() = runTest {
        val day = LatestDay(86_400, 12f, 0.5f, AirMetrics.PM25)
        val glances = MutableStateFlow(mapOf("s" to ArchiveGlance(2, 3, 100), "t" to ArchiveGlance(1, 2, 7), "u" to ArchiveGlance(1, 1, 1)))
        val out = IosKnown.withDays(glances) {
            when (it) {
                "s" -> flowOf(day)
                "t" -> flow { error("tier failed") }
                else -> flow { awaitCancellation() }
            }
        }
        val shown = out.first { it.getValue("s").lastDay != null }
        assertEquals(day, shown.getValue("s").lastDay, "a thing that never answers and one that fails leave the day of s")
        assertNull(shown.getValue("t").lastDay)
        assertNull(shown.getValue("u").lastDay)
    }

    @Test fun activeLinksCoverBluetoothAndWifi() {
        val sessions = mapOf(
            "aq-b" to LanSessionState(connected = true, busy = true, message = UiText.None, filesDone = 1, filesTotal = 4, bytesDone = 0),
            "aq-c" to LanSessionState(connected = false, busy = true, message = UiText.None, filesDone = 0, filesTotal = 0, bytesDone = 0),
            "aq-d" to LanSessionState(connected = false, busy = false, message = UiText.None, filesDone = 0, filesTotal = 0, bytesDone = 0),
        )
        val links = IosKnown.active(a, connected = false, syncBusy = false, syncDone = 0, syncTotal = 0, name = "Kitchen", lanSessions = sessions)
        assertEquals(listOf(a, "wifi:aq-b", "wifi:aq-c"), links.map { it.id })
        assertEquals(LinkPhase.CONNECTING, links[0].phase)
        assertTrue(links[1].collecting)
        assertEquals(4, links[1].filesTotal)
        assertEquals(LinkPhase.CONNECTING, links[2].phase)
        assertTrue(IosKnown.active(null, false, false, 0, 0, null, emptyMap()).isEmpty())
    }

    @Test fun activeLinksShowReconnectingFailedAndBackgroundPhases() {
        val reconnecting = IosKnown.active(null, false, true, 2, 5, "Kitchen", emptyMap(), reconnectingId = a, bluetoothBackground = true).single()
        assertEquals(LinkPhase.RECONNECTING, reconnecting.phase)
        assertTrue(reconnecting.collecting, "the run goes on while the link is dialled again")
        assertTrue(reconnecting.background)
        assertEquals(2, reconnecting.filesDone)
        val back = IosKnown.active(a, true, true, 3, 5, "Kitchen", emptyMap()).single()
        assertEquals(LinkPhase.CONNECTED, back.phase)
        assertFalse(back.background)
        val failed = IosKnown.active(null, false, false, 0, 0, "Kitchen", emptyMap(), failedId = a).single()
        assertEquals(LinkPhase.FAILED, failed.phase)
        assertFalse(failed.collecting)
        assertEquals(LinkPhase.CONNECTING, IosKnown.active(a, false, false, 0, 0, null, emptyMap(), failedId = a).single().phase)
        val sessions = mapOf(
            "aq-p" to LanSessionState(connected = false, busy = true, message = UiText.None, filesDone = 1, filesTotal = 3, bytesDone = 0),
            "aq-q" to LanSessionState(connected = true, busy = true, message = UiText.None, filesDone = 0, filesTotal = 2, bytesDone = 0),
        )
        val wifi = IosKnown.active(null, false, false, 0, 0, null, sessions, lanPaused = setOf("aq-p"), lanBackground = setOf("aq-q"))
        assertEquals(LinkPhase.RECONNECTING, wifi[0].phase)
        assertTrue(wifi[0].collecting)
        assertFalse(wifi[0].background)
        assertEquals(LinkPhase.CONNECTED, wifi[1].phase)
        assertTrue(wifi[1].background)
    }

    /** A lost bond keeps its phase for the row, and the shared list puts it under the sensors in range. */
    @Test fun aSensorWithALostBondIsListedInRangeAndNotAsConnected() {
        val links = IosKnown.active(null, false, false, 0, 0, "Kitchen", emptyMap(), failedId = a)
        val list = DeviceListMerge.merge(listOf(NearbySensor(a, "Kitchen", -60)), emptyList(), emptyList(), links, emptyMap())
        assertTrue(list.active.isEmpty())
        assertEquals(listOf(a to true), list.nearby.map { it.id to it.failed })
    }

    /** Bluetooth refused another board at this address, so the row says that instead of a failed connection. */
    @Test fun aSensorRefusedOverBluetoothSaysWhyOnItsRow() {
        val state = CompanionState()
        val bridge = bridge(state = state)
        state.connectionStarted(a)
        state.connectionClosedNoticed(CompanionNotice.HARDWARE_CHANGED)
        val link = bridge.activeNow().single()
        assertEquals(LinkPhase.FAILED, link.phase)
        assertEquals(DeviceMessage.IdentityRejected(DeviceContinuityPolicy.Reason.HARDWARE_CHANGED), link.failure)
        state.connectionStarted(a)
        assertNull(bridge.activeNow().single().failure)
    }

    /** Bluetooth decides over Wi-Fi, also after the next connection to any sensor cleared its refusal. */
    @Test fun aBluetoothRefusalEndsTheOlderWifiCause() {
        val state = CompanionState()
        val bridge = bridge(state = state)
        assertTrue(bridge.sensorOpened(a, "Kitchen", "st-a", "aabbccddeeff").accepted)
        state.lanScanStarted()
        state.lanSensorsFound(listOf("os-kitchen"), listOf("st-a"))
        state.lanIdentityRefused("os-kitchen")
        state.connectionStarted(a)
        state.connectionClosedNoticed(CompanionNotice.HARDWARE_CHANGED)
        assertEquals(DeviceMessage.IdentityRejected(DeviceContinuityPolicy.Reason.HARDWARE_CHANGED), state.identityRefusal(a, "st-a"))

        state.connectionStarted(b)
        assertNull(state.identityRefusal(a, "st-a"))
    }

    @Test fun onlyPeripheralIdsOpenOverBluetooth() {
        assertTrue(IosKnown.isPeripheral(a))
        assertFalse(IosKnown.isPeripheral("wifi:aq-b"))
        assertFalse(IosKnown.isPeripheral("AA:BB:CC:DD:EE:FF"))
    }

    @Test fun activeWifiServiceOpensItsEnrolledSensor() {
        val state = CompanionState()
        val bridge = bridge(state = state)
        bridge.sensorOpened(a, "Kitchen", "st-a", "aabbccddeeff")
        state.lanScanStarted()
        state.lanSensorsFound(listOf("aq-kitchen", "aq-unknown"), listOf("st-a", "st-other"))
        assertEquals(a, bridge.peripheralForLan("aq-kitchen"))
        assertNull(bridge.peripheralForLan("aq-unknown"))
        bridge.credentialsChanged(listOf(b), listOf("st-b"), listOf("112233445566"))
        state.lanSensorsFound(listOf("aq-kitchen", "aq-unknown", "aq-b"), listOf("st-a", "st-other", "st-b"))
        assertEquals(b, bridge.peripheralForLan("aq-b"), "a Keychain-only enrollment opens the shared Today screen")
        assertEquals("st-b", bridge.thingFor(b))
        assertEquals("112233445566", bridge.deviceFor(b))
    }

    @Test fun openingASensorKeepsItAndForgettingRemovesItEverywhere() = runTest {
        val storage = MemoryStorage()
        val calls = Calls()
        val bridge = bridge(storage = storage, calls = calls, now = 42)
        bridge.sensorOpened(a, "Kitchen", "st-a", "AABBCCDDEEFF")
        bridge.credentialsChanged(listOf(a, b), listOf("st-a", "st-b"), listOf("aabbccddeeff", "112233445566"))
        assertEquals(listOf(a, b), bridge.knownNow().map { it.id })
        assertEquals(42L, bridge.knownNow().first().lastSeenMs)
        assertEquals("Kitchen", storage.records.single().name, "the record is saved")

        bridge.forgetNow(a)
        assertEquals(listOf<Pair<String, String?>>(a to "aabbccddeeff"), calls.forgotten, "Swift removes the credential of this hardware id")
        assertEquals(listOf(listOf("st-a")), calls.placesForgotten, "the Discover cell of its Thing goes too")
        assertEquals(listOf(a), calls.settingsForgotten, "its nickname goes too")
        assertEquals(listOf(b), bridge.knownNow().map { it.id })
        assertTrue(storage.records.isEmpty())
        assertTrue(bridge(storage = storage).knownNow().isEmpty(), "forgotten stays forgotten after a restart")
    }

    @Test fun forgettingASensorRemovesTheCellsOfItsOlderThingsToo() = runTest {
        val calls = Calls()
        val bridge = bridge(calls = calls)
        bridge.sensorOpened(a, "Kitchen", "st-a", "aabbccddeeff")
        assertTrue(bridge.sensorOpened(a, "Kitchen", "st-a2", "aabbccddeeff").accepted, "a new Thing on the same hardware")
        bridge.credentialsChanged(listOf(a), listOf("st-c"), listOf("aabbccddeeff"))

        bridge.forgetNow(a)
        assertEquals(setOf("st-a2", "st-a", "st-c"), calls.placesForgotten.single().toSet(), "the current, older and credential Things all lose their cell")
    }

    /** What the phone keeps of a hosted place goes with the sensor, as the privacy policy says. So one that stays keeps the sensor in the list. */
    @Test fun aForgetThatLeavesSomethingBehindCanRunAgain() = runTest {
        val storage = MemoryStorage()
        var fails = true
        val bridge = DevicesBridge(CompanionState(), emptyFlow(), storage, { 5 }, {}, {}, {}, {}, { _, _ -> }, { _, _ -> }, forgetPlaces = { check(!fails) }, forgetScope = backgroundScope)
        bridge.sensorOpened(a, "Kitchen", "st-a", "aabbccddeeff")
        assertTrue(runCatching { bridge.forgetNow(a) }.isFailure)
        assertEquals(listOf(a), bridge.knownNow().map { it.id })
        assertEquals("st-a", storage.records.single().thing)
        fails = false
        bridge.forgetNow(a)
        assertTrue(bridge.knownNow().isEmpty() && storage.records.isEmpty())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun theRecordStaysUntilItsCellsAreGone() = runTest {
        val storage = MemoryStorage()
        val removed = CompletableDeferred<Unit>()
        val bridge = DevicesBridge(
            state = CompanionState(),
            archive = emptyFlow(),
            storage = storage,
            now = { 5 },
            startScan = {},
            tapScan = {},
            findScan = {},
            stopScan = {},
            forget = { _, _ -> },
            collect = { _, _ -> },
            forgetPlaces = { removed.await() },
        )
        bridge.sensorOpened(a, "Kitchen", "st-a", "aabbccddeeff")

        val forgetting = launch { bridge.forgetNow(a) }
        runCurrent()
        assertEquals(listOf(a), bridge.knownNow().map { it.id }, "a Forget stopped before its cells are gone runs again")
        assertEquals("st-a", storage.records.single().thing)

        removed.complete(Unit)
        forgetting.join()
        assertTrue(bridge.knownNow().isEmpty())
        assertTrue(storage.records.isEmpty())
    }

    @Test fun aFailedRemovalKeepsTheRecordAndEndsQuietly() = runTest {
        val storage = MemoryStorage()
        val calls = Calls()
        // The Forget runs in the test scope, so an error that escapes it fails the test.
        val bridge = DevicesBridge(
            state = CompanionState(),
            archive = emptyFlow(),
            storage = storage,
            now = { 5 },
            startScan = {},
            tapScan = {},
            findScan = {},
            stopScan = {},
            forget = { p, d -> calls.forgotten += p to d },
            collect = { _, _ -> },
            forgetPlaces = { error("disk full") },
            forgetScope = this,
        )
        bridge.sensorOpened(a, "Kitchen", "st-a", "aabbccddeeff")

        bridge.forgetLater(a).join()
        assertEquals(listOf(a), bridge.knownNow().map { it.id }, "Forget can run again")
        assertEquals("st-a", storage.records.single().thing)
        assertTrue(calls.forgotten.isEmpty(), "the Wi-Fi access stays with the record")
    }

    @Test fun collectAllRunsOneSensorAtATime() {
        val state = CompanionState()
        val calls = Calls()
        val bridge = bridge(state = state, calls = calls)
        bridge.sensorOpened(a, "A", "st-a", "aabbccddeeff")
        bridge.sensorOpened(b, "B", "st-b", "112233445566")
        bridge.credentialsChanged(listOf(b), listOf("st-b"), listOf("112233445566"))
        state.lanScanStarted()
        state.lanSensorsFound(listOf("aq-b"), listOf("st-b"))

        bridge.startCollectAll()
        assertEquals(listOf<Pair<String, String?>>(b to "aq-b"), calls.collected, "Wi-Fi first when the token is held and the sensor is on the Wi-Fi")
        bridge.startCollectAll()
        assertEquals(1, calls.collected.size, "a second tap while running does nothing")

        bridge.collectFinished(b, ok = true)
        assertEquals(listOf<Pair<String, String?>>(b to "aq-b", a to null), calls.collected)
        bridge.collectFinished(a, ok = false)

        bridge.startCollectAll()
        assertEquals(3, calls.collected.size, "a finished pass can run again")
        bridge.cancelCollectAll()
        bridge.collectFinished(b, ok = false)
        assertEquals(3, calls.collected.size, "cancel drops the rest")
    }

    @Test fun aUserActionOnASensorOfThePassStopsItBeforeItRuns() {
        val state = CompanionState()
        val calls = Calls()
        val bridge = bridge(state = state, calls = calls)
        bridge.sensorOpened(a, "A", "st-a", "aabbccddeeff")
        bridge.sensorOpened(b, "B", "st-b", "112233445566")
        val seen = mutableListOf<String>()
        val sync = bridge.userFirst({ id: String -> seen += id })
        val oneFile = bridge.userFirst { id: String, _: String -> seen += id }

        bridge.startCollectAll()
        assertEquals(1, calls.collected.size)
        sync(b)
        assertEquals(listOf(b), seen, "the user action still runs")
        bridge.collectFinished(calls.collected.single().first, ok = true)
        assertEquals(1, calls.collected.size, "the pass starts no further step")
        assertTrue(!bridge.collectAllRunning, "the pass ended")

        bridge.startCollectAll()
        oneFile(a, "f.parquet")
        bridge.collectFinished(calls.collected.last().first, ok = false)
        assertEquals(2, calls.collected.size, "a single file sync stops the pass too")
        assertEquals(listOf(b, a), seen)
    }

    @Test fun forgettingASensorOfThePassSkipsOnlyItsStep() = runTest {
        val state = CompanionState()
        val calls = Calls()
        val c = "33333333-3333-3333-3333-333333333333"
        val bridge = DevicesBridge(
            state = state,
            archive = emptyFlow(),
            storage = MemoryStorage(),
            now = { 5 },
            startScan = {},
            tapScan = {},
            findScan = {},
            stopScan = {},
            forget = { p, d -> calls.forgotten += p to d },
            collect = { id, wifi -> calls.collected += id to wifi },
            forgetScope = this,
        )
        bridge.sensorOpened(a, "A", "st-a", "aabbccddeeff")
        bridge.sensorOpened(b, "B", "st-b", "112233445566")
        bridge.sensorOpened(c, "C", "st-c", "665544332211")

        bridge.startCollectAll()
        val first = calls.collected.single().first
        val (planned, other) = listOf(a, b, c).filter { it != first }
        bridge.forgetLater(planned.lowercase()).join()
        bridge.forgetLater(first).join()
        assertFalse(bridge.collectRetries(first), "a forgotten running step takes no Bluetooth fallback")
        bridge.collectFinished(first, ok = false)
        assertEquals(listOf(first, other), calls.collected.map { it.first }, "the pass goes on without the forgotten sensor")
        assertTrue(bridge.collectRetries(other), "another sensor of the pass still takes its fallback")
        bridge.collectFinished(other, ok = true)
        assertFalse(bridge.collectAllRunning)
    }

    @Test fun aUserActionOnAnotherSensorLeavesThePassGoing() {
        val state = CompanionState()
        val calls = Calls()
        val bridge = bridge(state = state, calls = calls)
        bridge.sensorOpened(a, "A", "st-a", "aabbccddeeff")
        bridge.sensorOpened(b, "B", "st-b", "112233445566")
        val other = "33333333-3333-3333-3333-333333333333"
        val seen = mutableListOf<String>()
        val sync = bridge.userFirst({ id: String -> seen += id })
        val open = bridge.userFirst({ id: String -> seen += id }, takesBluetooth = true)

        bridge.startCollectAll()
        sync(other)
        assertEquals(listOf(other), seen)
        assertTrue(bridge.collectAllRunning, "a sensor outside the pass leaves it going")
        open(other)
        bridge.collectFinished(calls.collected.single().first, ok = false)
        assertEquals(1, calls.collected.size, "an open stops a pass on Bluetooth, no further step")
        assertTrue(!bridge.collectAllRunning)
    }

    @Test fun aReflashGivesTheNameOfTheNewHardwareIdWhileThePhoneHoldsTheOldOne() {
        val storage = MemoryStorage()
        val bridge = bridge(storage = storage)
        bridge.sensorOpened(a, "OS-eeff", "st-a", "aabbccddeeff", "fw-1")
        assertTrue(bridge.sensorOpened(a, "OS-eeff", "st-a", "112233445566", "fw-2").accepted)
        assertEquals("OS-5566", storage.records.single().name)
        assertTrue(bridge.sensorOpened(a, "OS-eeff", "st-a", "112233445566", "fw-2").accepted)
        assertEquals("OS-5566", storage.records.single().name, "the old name CoreBluetooth holds does not come back")
        bridge.sensorOpened(a, "Porch", "st-a", "112233445566", "fw-2")
        assertEquals("Porch", storage.records.single().name, "a name of another form is the one of the board")
    }

    @Test fun aWrongSavedNameIsRepairedByTheRightOne() {
        val storage = MemoryStorage()
        val bridge = bridge(storage = storage)
        bridge.sensorOpened(a, "OS-eeff", "st-a", "112233445566", "fw-2")
        assertEquals("OS-eeff", storage.records.single().name)
        bridge.sensorOpened(a, "OS-5566", "st-a", "112233445566", "fw-2")
        assertEquals("OS-5566", storage.records.single().name)
    }

    @Test fun aPageShowsTheSavedNameBeforeTheOneOfTheScan() {
        val state = CompanionState()
        val bridge = bridge(state = state)
        state.deviceFound(a, null, -50, heldName = "OS-eeff")
        assertEquals("OS-eeff", bridge.nameFor(a), "nothing is saved yet")
        bridge.sensorOpened(a, "OS-5566", "st-a", "112233445566", "fw-2")
        assertEquals("OS-5566", bridge.nameFor(a))
        state.connectionStarted(a)
        assertEquals("OS-5566", bridge.activeNow().single().name)
    }

    @Test fun theListShowsAHeardNameThenTheSavedOneThenTheHeldOne() = runTest {
        val state = CompanionState()
        // The list waits for the archive index, so this one emits an empty index.
        val bridge = DevicesBridge(state, flowOf(emptyList()), MemoryStorage(), { 6 }, {}, {}, {}, {}, { _, _ -> }, { _, _ -> })
        bridge.sensorOpened(a, "OS-5566", "st-a", "112233445566", "fw-2")
        state.deviceFound(a, null, -40, heldName = "OS-eeff")
        state.deviceFound(b, null, -50, heldName = "OS-held")
        val controller = bridge.controller(backgroundScope)
        Snapshot.sendApplyNotifications()
        assertEquals(listOf("OS-5566", "OS-held"), controller.state.first { it.list.nearby.size == 2 }.list.nearby.map { it.name })
        state.deviceFound(a, "OS-new", -40, heldName = "OS-eeff")
        Snapshot.sendApplyNotifications()
        assertEquals("OS-new", controller.state.first { s -> s.list.nearby.any { it.name == "OS-new" } }.list.nearby.first().name)
    }

    @Test fun collectAllSkipsTheOpenLink() {
        val state = CompanionState()
        val calls = Calls()
        val bridge = bridge(state = state, calls = calls)
        bridge.sensorOpened(a, "A", "st-a", "aabbccddeeff")
        bridge.sensorOpened(b, "B", "st-b", "112233445566")
        state.connectionStarted(a)
        bridge.startCollectAll()
        assertEquals(listOf<Pair<String, String?>>(b to null), calls.collected)
        assertEquals("A", bridge.nameFor(a))
        assertEquals("aq-b", bridge.nameFor("wifi:aq-b"))
    }

    @Test fun busyIdsMapAWifiSessionToItsKnownSensorThroughTheThing() {
        val known = listOf(
            KnownSensor(a, "A", "st-a", null, hasWifiAccess = false),
            KnownSensor(b, "B", "st-b", null, hasWifiAccess = true),
        )
        val active = listOf(
            ActiveLink(a.lowercase(), "A", LinkPhase.CONNECTED),
            ActiveLink("wifi:aq-b", "aq-b", LinkPhase.CONNECTED),
            ActiveLink("wifi:aq-gone", "aq-gone", LinkPhase.CONNECTING),
        )
        val busy = IosKnown.busyIds(active, mapOf("aq-b" to "st-b"), known)
        assertTrue(a in busy, "a Bluetooth link matches its known id without case")
        assertTrue(b in busy, "a Wi-Fi session matches the known sensor of its thing")
        assertTrue("wifi:aq-gone" in busy, "a session without a thing still names itself")
        assertTrue(IosKnown.busyIds(emptyList(), mapOf("aq-b" to "st-b"), known).isEmpty())
    }

    @Test fun collectAllSkipsASensorTheUserHoldsOnWifi() {
        val state = CompanionState()
        val calls = Calls()
        val bridge = bridge(state = state, calls = calls)
        bridge.sensorOpened(a, "A", "st-a", "aabbccddeeff")
        bridge.sensorOpened(b, "B", "st-b", "112233445566")
        bridge.credentialsChanged(listOf(b), listOf("st-b"), listOf("112233445566"))
        state.lanScanStarted()
        state.lanSensorsFound(listOf("aq-b"), listOf("st-b"))
        state.lanSessionNoticed("aq-b", true, false, CompanionNotice.LAN_CONNECTED, 0, 0, 0, 0.0)

        bridge.startCollectAll()
        assertEquals(listOf<Pair<String, String?>>(a to null), calls.collected, "the open Wi-Fi session is not taken over")
    }

    private val dict = "a8605aafb6f76b794e9e7fb32927be6d203afeeb14527206c0e49c1eb0436809"

    private fun info(thing: String) = "{\"proto\":3,\"thing\":\"$thing\",\"dev\":\"112233445566\",\"dict\":\"$dict\"}"

    @Test fun theThingChipNamesBluetoothOnlyForTheSensorOnTheReadyLink() {
        val state = CompanionState()
        val bridge = bridge(state = state)
        bridge.sensorOpened(a, "A", "st-a", "aabbccddeeff")
        bridge.sensorOpened(b, "B", "st-b", "112233445566")
        assertNull(bridge.transportFor(a), "no link is up")
        state.connectionStarted(a)
        assertNull(bridge.transportFor(a), "a link still opening shows no chip")
        assertTrue(state.receiveInfo(info("st-a")))
        assertEquals(TransportKind.BLE, bridge.transportFor(a))
        assertEquals(TransportKind.BLE, bridge.transportFor(a.uppercase()), "peripheral ids match without case")
        assertNull(bridge.transportFor(b), "another sensor's page shows no chip")
    }

    @Test fun theThingChipNamesWifiForASensorOnALanSessionAndPrefersItOverBluetooth() {
        val state = CompanionState()
        val bridge = bridge(state = state)
        bridge.sensorOpened(a, "A", "st-a", "aabbccddeeff")
        bridge.sensorOpened(b, "B", "st-b", "112233445566")
        state.lanSessionNoticed("aq-b", true, false, CompanionNotice.LAN_CONNECTED, 0, 0, 0, 0.0)
        state.lanInfoReceived("aq-b", info("st-b"))
        assertEquals(TransportKind.LAN, bridge.transportFor(b))
        assertNull(bridge.transportFor(a), "a session of another thing shows no chip")

        state.connectionStarted(b)
        assertTrue(state.receiveInfo(info("st-b")))
        assertEquals(TransportKind.LAN, bridge.transportFor(b), "Wi-Fi wins while both links are up")
        state.lanSessionNoticed("aq-b", false, false, CompanionNotice.LAN_DISCONNECTED, 0, 0, 0, 0.0)
        assertEquals(TransportKind.BLE, bridge.transportFor(b), "the chip falls back to Bluetooth when Wi-Fi drops")
    }
}
