package space.opensensor.devices

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import space.opensensor.data.history.LatestReading
import space.opensensor.data.protocol.Advertisement
import space.opensensor.data.protocol.DeviceConfig
import space.opensensor.data.sync.ThingSetupWatch
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class DevicesControllerTest {
    init {
        AirFamily.install()
    }

    private class FakeStore(initial: List<KnownSensor>) : KnownDeviceStore {
        override val devices = MutableStateFlow(initial)
    }

    private class FakeRadio : DeviceRadio {
        override val nearby = MutableStateFlow<List<NearbySensor>>(emptyList())
        override val scanning = MutableStateFlow(false)
        override val scanProblem = MutableStateFlow<ScanProblem?>(null)
        override val wifi = MutableStateFlow<List<WifiSensor>>(emptyList())
        override val active = MutableStateFlow<List<ActiveLink>>(emptyList())
        var starts = 0
        var stops = 0
        override fun startScan() {
            starts++
            scanning.value = true
        }
        override fun stopScan() {
            stops++
            scanning.value = false
        }
    }

    private class FakeCollect : CollectAllPort {
        override val running = MutableStateFlow(false)
        var calls = 0
        override fun collectAll() {
            calls++
            running.value = true
        }
    }

    private val a = KnownSensor("A", "Kitchen", "st-a", 1, false)
    private val b = KnownSensor("B", "Balcony", "st-b", 2, false)

    /** A card shows before its number, and one thing that cannot be read takes nothing from another. */
    @Test
    fun theNewestReadingJoinsEachCardWhenItsArchiveAnswers() = runTest(UnconfinedTestDispatcher()) {
        val reading = LatestReading(900, 12f, AirMetrics.PM25)
        val kitchen = MutableSharedFlow<LatestReading?>()
        val archive = MutableStateFlow(mapOf("st-a" to ArchiveGlance(3, 10, 20), "st-b" to ArchiveGlance(1, 10, 20)))
        val controller = DevicesController(backgroundScope, FakeStore(listOf(a, b)), FakeRadio(), archive, FakeCollect()) { if (it == "st-a") kitchen else flow { error("no such tier") } }
        fun card(id: String) = controller.state.value.list.known.single { it.id == id }.archive
        assertEquals(ArchiveGlance(3, 10, 20), card("A"), "nobody is told that there is no reading before the archive was asked")
        kitchen.emit(null)
        assertEquals(ArchiveGlance(3, 10, 20, newestRead = true), card("A"))
        kitchen.emit(reading)
        assertEquals(reading, card("A")?.newest)
        assertEquals(ArchiveGlance(1, 10, 20, newestRead = true), card("B"), "an archive that cannot be read has answered too")
    }

    /** The first file of a new sensor starts the reads again, and the cards already there keep their numbers meanwhile. */
    @Test
    fun aNewSensorTakesNoNumberFromTheOthers() = runTest(UnconfinedTestDispatcher()) {
        val reading = LatestReading(900, 12f, AirMetrics.PM25)
        val answers = mapOf("st-a" to MutableSharedFlow<LatestReading?>(), "st-b" to MutableSharedFlow())
        val archive = MutableStateFlow(mapOf("st-a" to ArchiveGlance(3, 10, 20)))
        val controller = DevicesController(backgroundScope, FakeStore(listOf(a, b)), FakeRadio(), archive, FakeCollect()) { answers.getValue(it) }
        fun card(id: String) = controller.state.value.list.known.single { it.id == id }.archive
        answers.getValue("st-a").emit(reading)
        archive.value += "st-b" to ArchiveGlance(1, 10, 20)
        assertEquals(reading to true, card("A")?.let { it.newest to it.newestRead })
        assertEquals(false, card("B")?.newestRead)
        val later = reading.copy(endEpochS = 1800)
        answers.getValue("st-a").emit(later)
        assertEquals(later, card("A")?.newest)
    }

    @Test
    fun stateFollowsThePorts() = runTest(UnconfinedTestDispatcher()) {
        val store = FakeStore(listOf(a))
        val radio = FakeRadio()
        val archive = MutableStateFlow(mapOf("st-a" to ArchiveGlance(3, 10, 20)))
        val controller = DevicesController(backgroundScope, store, radio, archive, FakeCollect())

        assertEquals(listOf("A"), controller.state.value.list.known.map { it.id })
        assertEquals(3, controller.state.value.list.known.single().archive?.files)
        assertFalse(controller.state.value.showCollectAll)

        radio.nearby.value = listOf(NearbySensor("A", null, -40))
        assertEquals(listOf("A"), controller.state.value.list.nearby.map { it.id })
        assertTrue(controller.state.value.list.known.isEmpty())

        radio.scanProblem.value = ScanProblem.BLUETOOTH_OFF
        assertEquals(ScanProblem.BLUETOOTH_OFF, controller.state.value.scanProblem)

        store.devices.value = listOf(a, b)
        assertTrue(controller.state.value.showCollectAll)
    }

    @Test
    fun scanActionsReachTheRadio() = runTest(UnconfinedTestDispatcher()) {
        val radio = FakeRadio()
        val controller = DevicesController(backgroundScope, FakeStore(emptyList()), radio, MutableStateFlow(emptyMap()), FakeCollect())
        controller.onAction(DevicesAction.StartScan)
        assertTrue(controller.state.value.scanning)
        controller.onAction(DevicesAction.StopScan)
        assertFalse(controller.state.value.scanning)
        assertEquals(1, radio.starts)
        assertEquals(1, radio.stops)
    }

    @Test
    fun collectAllRunsOnceWhileRunning() = runTest(UnconfinedTestDispatcher()) {
        val collect = FakeCollect()
        val controller = DevicesController(backgroundScope, FakeStore(listOf(a, b)), FakeRadio(), MutableStateFlow(emptyMap()), collect)
        controller.onAction(DevicesAction.CollectAll)
        assertTrue(controller.state.value.collecting)
        controller.onAction(DevicesAction.CollectAll)
        assertEquals(1, collect.calls)
    }

    private val setupFlag = Advertisement.FLAG_SETUP

    @Test
    fun aSensorThatAsksForSetupIsMarkedAndNothingElseHappens() = runTest(UnconfinedTestDispatcher()) {
        val radio = FakeRadio()
        val watch = ThingSetupWatch()
        val controller = DevicesController(backgroundScope, FakeStore(listOf(a)), radio, MutableStateFlow(emptyMap()), FakeCollect(), watch)
        radio.nearby.value = listOf(NearbySensor("X", "Fresh", -50, advertFlags = setupFlag, seenMs = 5), NearbySensor("A", null, -60, advertFlags = setupFlag, seenMs = 5))
        assertTrue(controller.state.value.list.nearby.all { it.needsSetup })

        watch.endSession(5)
        assertTrue(controller.state.value.list.nearby.none { it.needsSetup }, "an advert from before the session end marks nothing")
    }

    @Test
    fun pageOneIsTheFallbackWhenTheAdvertHasNoFlag() = runTest(UnconfinedTestDispatcher()) {
        val radio = FakeRadio()
        val watch = ThingSetupWatch()
        val controller = DevicesController(backgroundScope, FakeStore(listOf(a, b)), radio, MutableStateFlow(emptyMap()), FakeCollect(), watch)
        radio.nearby.value = listOf(NearbySensor("A", null, -50, advertFlags = 0, seenMs = 5))

        // Device settings read page 1 of B, out of range now, and it has no cell.
        watch.pageRead("B", DeviceConfig.parse("""{"location":{"cell":"","resolution":8},"thing":{"mobility":"fixed"}}"""), 6)
        assertTrue(controller.state.value.list.known.single { it.id == "B" }.needsSetup)
        assertFalse(controller.state.value.list.nearby.single().needsSetup)
    }

    @Test
    fun withoutAWatchNothingAsksForSetup() = runTest(UnconfinedTestDispatcher()) {
        val radio = FakeRadio()
        val controller = DevicesController(backgroundScope, FakeStore(emptyList()), radio, MutableStateFlow(emptyMap()), FakeCollect())
        radio.nearby.value = listOf(NearbySensor("X", null, -50, advertFlags = setupFlag, seenMs = 5))
        assertFalse(controller.state.value.list.nearby.single().needsSetup)
    }
}
