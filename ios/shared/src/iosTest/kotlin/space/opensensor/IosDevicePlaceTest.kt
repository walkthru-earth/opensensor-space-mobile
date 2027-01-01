@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package space.opensensor

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import platform.Foundation.NSData
import space.opensensor.data.protocol.ConfigPatch
import space.opensensor.data.protocol.Frame
import space.opensensor.data.protocol.FrameCodec
import space.opensensor.data.protocol.Opcode
import space.opensensor.data.sync.GpsSights
import space.opensensor.data.sync.GpsState
import space.opensensor.data.sync.SetupNeed
import space.opensensor.data.sync.SetupSighting
import space.opensensor.data.sync.ThingPlace
import space.opensensor.data.sync.ThingPlaces
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Device settings keeps the sensor's Discover pin in step with the location page it reads, on a read
 * and on a save (#226). The Thing is the one the known record names for this peripheral.
 */
class IosDevicePlaceTest {
    private val address = "synthetic-peripheral"
    private val thing = "synthetic-thing-1"
    private val cell = "8828308281fffff"

    private class RecordingPort : IosLinkPort {
        val sent = mutableListOf<Int>()
        override val mtu = 517
        override fun send(frame: NSData, done: (Boolean) -> Unit) {
            sent += frame.toByteArray()[0].toInt() and 0xFF
            done(true)
        }
        override fun setReadPaused(paused: Boolean) = Unit
    }

    private class NoRecords : KnownRecordStorage {
        override suspend fun load(): Result<List<KnownRecord>> = Result.success(emptyList())
        override fun save(records: List<KnownRecord>) = Unit
        override suspend fun forget(peripheral: String) = Unit
        override suspend fun things(peripheral: String): List<String> = emptyList()
    }

    /** [ThingPlaces] in memory. */
    private class MemoryThingPlaces : ThingPlaces {
        private val state = MutableStateFlow<List<ThingPlace>>(emptyList())
        val all: List<ThingPlace> get() = state.value
        override fun observeAll(): Flow<List<ThingPlace>> = state
        override suspend fun put(place: ThingPlace) = state.update { list -> list.filter { it.thing != place.thing } + place }
        override suspend fun remove(thing: String) = state.update { list -> list.filter { it.thing != thing } }
    }

    /** The bridge behind the last [settings], so a test can read its setup watch. */
    private lateinit var devices: DevicesBridge

    private fun IosLink.reply(frame: Frame) = offer(FrameCodec.encode(frame).toNSData())

    private fun page(cell: String, mobility: String) =
        """{"location":{"cell":"$cell","resolution":8,"cell_resolution":8,"lat":null,"lon":null,"country":""},"thing":{"mobility":"$mobility"}}"""

    /** Device settings for a known sensor open over Bluetooth through [link]. */
    private fun TestScope.settings(link: IosLink, places: ThingPlaces): IosDeviceConfigSource {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val state = CompanionState().apply {
            connectionStarted(address)
            check(receiveInfo("""{"proto":3,"dev":"aabbccddeeff"}"""))
        }
        devices = DevicesBridge(state, emptyFlow(), NoRecords(), { 0L }, {}, {}, {}, {}, { _, _ -> }, { _, _ -> })
        check(devices.sensorOpened(address, "Kitchen", thing, "aabbccddeeff").accepted)
        val links = DeviceConfigLinks(
            openConfigLink = { link },
            openBluetoothLink = { link },
            saveWifiAccess = {},
            forgetWifiAccess = {},
            connect = {},
            connectBluetooth = {},
            reopen = {},
            disconnect = {},
            scanLan = {},
            scanSticker = null,
        )
        return IosDeviceConfigSource(address, state, devices, links, CoroutineScope(backgroundScope.coroutineContext + dispatcher), places)
    }

    @AfterTest
    fun resetMainDispatcher() = Dispatchers.resetMain()

    @Test
    fun aReadAndASaveKeepThePinAndAMovingPageDropsItsCell() = runTest {
        val port = RecordingPort()
        val link = IosLink(port, false, "synthetic-place-test", StandardTestDispatcher(testScheduler), StandardTestDispatcher(testScheduler))
        val places = MemoryThingPlaces()
        val source = settings(link, places)
        try {
            val reading = async { source.readLocation() }
            runCurrent()
            assertEquals(listOf(Opcode.GET_CONFIG), port.sent)
            link.reply(Frame.Config(0, page(cell, "fixed")))
            runCurrent()
            assertEquals(cell, reading.await()?.location?.cell)
            assertEquals(listOf(thing to cell), places.all.map { it.thing to it.cell }, "a read records the pin")

            val moving = async { source.writeLocation(ConfigPatch.build { location(cell, "") }) }
            runCurrent()
            link.reply(Frame.Config(0, "{}"))
            runCurrent()
            link.reply(Frame.Config(0, page(cell, "moving")))
            runCurrent()
            assertEquals("moving", moving.await()?.thing?.mobility)
            assertEquals(listOf("" to true), places.all.map { it.cell to it.moving }, "a moving page drops the configured cell")

            val fixed = async { source.writeLocation(ConfigPatch.build { location(cell, "") }) }
            runCurrent()
            link.reply(Frame.Config(0, "{}"))
            runCurrent()
            link.reply(Frame.Config(0, page(cell, "fixed")))
            runCurrent()
            assertEquals(cell, fixed.await()?.location?.cell)
            assertEquals(listOf(thing to cell), places.all.map { it.thing to it.cell }, "a save records the pin")
            assertEquals(listOf(Opcode.GET_CONFIG, Opcode.SET_CONFIG, Opcode.GET_CONFIG, Opcode.SET_CONFIG, Opcode.GET_CONFIG), port.sent)
        } finally {
            link.close()
            runCurrent()
        }
    }

    @Test
    fun everyPage1ReadFeedsTheSetupWatch() = runTest {
        val port = RecordingPort()
        val link = IosLink(port, false, "synthetic-setup-test", StandardTestDispatcher(testScheduler), StandardTestDispatcher(testScheduler))
        val source = settings(link, MemoryThingPlaces())
        val nothingSeen = flowOf(emptyList<SetupSighting>())
        try {
            assertEquals(emptyList(), devices.setup.needs(nothingSeen).first(), "nothing is claimed before a read")
            val unset = async { source.readLocation() }
            runCurrent()
            link.reply(Frame.Config(0, page("", "fixed")))
            runCurrent()
            unset.await()
            assertEquals(listOf(SetupNeed(address, opened = false)), devices.setup.needs(nothingSeen).first(), "a fixed page without a cell needs setup")

            val done = async { source.readLocation() }
            runCurrent()
            link.reply(Frame.Config(0, page(cell, "fixed")))
            runCurrent()
            done.await()
            assertEquals(emptyList(), devices.setup.needs(nothingSeen).first(), "a page with a cell clears it")
            assertEquals(listOf(Opcode.GET_CONFIG, Opcode.GET_CONFIG), port.sent, "the watch adds no request of its own")
        } finally {
            link.close()
            runCurrent()
        }
    }

    @Test
    fun aQuietReadKeepsTheGpsLineAndThePinAndTellsTheSetupWatchNothing() = runTest {
        val port = RecordingPort()
        val link = IosLink(port, false, "synthetic-gps-test", StandardTestDispatcher(testScheduler), StandardTestDispatcher(testScheduler))
        val places = MemoryThingPlaces()
        val source = settings(link, places)
        fun gps(cell: String, mobility: String) = """{"location":{"cell":"","gnss_cell":"$cell"},"thing":{"mobility":"$mobility"}}"""
        try {
            for ((cell, state) in listOf("" to GpsState.SEARCHING, cell to GpsState.FOUND)) {
                val read = async { source.peekLocation() }
                runCurrent()
                link.reply(Frame.Config(0, gps(cell, "moving")))
                runCurrent()
                read.await()
                assertEquals(state, GpsSights.shared.all.value[thing]?.state)
            }
            assertEquals(listOf(cell), places.all.map { it.cell })
            val fixed = async { source.peekLocation() }
            runCurrent()
            link.reply(Frame.Config(0, gps("", "fixed")))
            runCurrent()
            fixed.await()
            assertEquals(emptyList(), devices.setup.needs(flowOf(emptyList<SetupSighting>())).first(), "an open page asks for no setup")
            assertEquals(List(3) { Opcode.GET_CONFIG }, port.sent)
        } finally {
            link.close()
            runCurrent()
        }
    }
}
