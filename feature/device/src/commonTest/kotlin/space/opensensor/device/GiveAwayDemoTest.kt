package space.opensensor.device

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import space.opensensor.data.DeviceMessage
import space.opensensor.data.ble.ConfigSnapshot
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.ble.DeviceSession
import space.opensensor.data.ble.TransportKind
import space.opensensor.data.history.Metrics
import space.opensensor.data.protocol.ConfigPatch
import space.opensensor.data.protocol.DeviceConfig
import space.opensensor.data.protocol.ThingMobility
import space.opensensor.demo.DemoSensor
import space.opensensor.model.SiteField
import space.opensensor.model.ThingSite
import space.opensensor.settings.DetailLevel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The requests of *Give away* in the real frames of the protocol, against the demo sensor that both apps use. */
@OptIn(ExperimentalCoroutinesApi::class)
class GiveAwayDemoTest {
    init {
        Metrics.install(emptyList())
    }

    /** [session] as the port, as Android and iOS adapt it. */
    private class SessionSource(var session: DeviceSession, first: DeviceConfigSnapshot) : DeviceConfigSource {
        override val snapshot = MutableStateFlow(first)
        override val notices = MutableSharedFlow<DeviceConfigNotice>()
        override suspend fun readLocation(): DeviceConfig? = session.getLocationPage()?.takeIf { it.location != null }
        override suspend fun writeLocation(patch: ConfigPatch): DeviceConfig? = session.setConfig(patch).let { readLocation() }
        override suspend fun readSite(): ThingSite? = session.getSite()
        override suspend fun writeSite(patch: ConfigPatch): ThingSite? = session.setConfig(patch).let { readSite() }
        override suspend fun readUploadTarget() = session.getUploadTarget()
        override suspend fun readConfig(): ConfigSnapshot = session.getConfig()
        override suspend fun applySensorConfig(patch: ConfigPatch): ConfigSnapshot = session.setConfig(patch)
        override fun refreshConfig() = Unit
        override fun applyConfig(patch: ConfigPatch, change: DeviceMessage.ConfigChange) = Unit
        override fun reboot() = error("never")
        override fun scanWifi() = Unit
        override fun clearWifiScan() = Unit
        override fun fetchToken() = Unit
        override fun rotateToken() = Unit
        override fun clearBonds() = Unit
        override suspend fun recordSensor(serial: String, vendor: String, model: String, batch: String, source: String) = Unit
        override fun reconnect() = Unit
        override fun reconnectOverBluetooth() = Unit
    }

    private suspend fun TestScope.used(): Pair<DemoSensor, SessionSource> {
        val demo = DemoSensor(dispatcher = StandardTestDispatcher(testScheduler), liveIntervalMs = 3_600_000)
        val session = DeviceSession.over(demo, backgroundScope).also { it.link.open() }
        session.setConfig(
            ConfigPatch.build {
                location("8828308281fffff", "US")
                thingMobility(ThingMobility.MOVING)
                setupAck(99, 7)
                wifiSsid("home")
                wifiPsk("not a real password")
                wifiOn(true)
            },
        )
        session.setConfig(ConfigPatch.build { site(SiteField.TITLE, "A \"small\" kitchen") })
        assertEquals("A \"small\" kitchen", session.getSite()?.title)
        val first = DeviceConfigSnapshot(address = demo.address, connection = ConnectionState.Ready(247), transport = TransportKind.FAKE, info = session.readInfo())
        return demo to SessionSource(session, first)
    }

    private fun TestScope.controller(source: DeviceConfigSource) =
        DeviceConfigController(CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)), source, flowOf(DetailLevel.SIMPLE), time = testTimeSource)

    @Test
    fun theDemoSensorIsEmptyAfterOneYes() = runTest {
        val (demo, source) = used()
        val files = demo.files.map { it.name }
        val thing = source.session.readInfo().thing
        val c = controller(source)
        c.openGiveAway()
        c.state.first { s -> !s.giveAway.working && s.giveAway.found.size == GiveAwayPart.entries.size }
        assertEquals(listOf(GiveAwayPart.NAME, GiveAwayPart.PLACE, GiveAwayPart.WIFI, GiveAwayPart.PHONES), c.state.value.giveAway.left)
        c.askGiveAway()
        c.confirmGiveAway()
        advanceTimeBy(60_000)
        val page = c.state.value.giveAway
        assertTrue(page.done, page.toString())
        // The demo sensor has no upload pages, so the page must not say that its upload is cleared.
        assertEquals(listOf(GiveAwayPart.UPLOAD), page.notShown)
        assertFalse(GiveAwayPart.UPLOAD in page.cleared)
        val now = source.session.getConfig().config
        assertEquals(listOf(0, "", 0, 0), listOf(now.wifi?.on, now.wifi?.ssid, now.wifi?.pskSet, now.ble?.bonds))
        assertEquals(ThingSite("", "", "", "", ""), source.session.getSite())
        assertEquals(listOf("", "", "fixed"), listOf(demo.locationCell, demo.locationCountry, demo.mobility))
        assertEquals(0, demo.setupAck)
        assertEquals(files, demo.files.map { it.name })
        assertEquals(thing, source.session.readInfo().thing)
    }

    @Test
    fun aRealLinkThatDropsGoesOnWithTheNextOne() = runTest {
        val (demo, source) = used()
        val c = controller(source)
        c.openGiveAway()
        c.state.first { s -> !s.giveAway.working && s.giveAway.found.size == GiveAwayPart.entries.size }
        c.askGiveAway()
        c.confirmGiveAway()
        c.state.first { GiveAwayPart.NAME in it.giveAway.cleared }
        val ready = source.snapshot.value
        source.session.link.close("out of range")
        source.snapshot.value = ready.copy(connection = ConnectionState.Disconnected, info = null)
        advanceTimeBy(60_000)
        assertFalse(c.state.value.giveAway.done)
        assertTrue(GiveAwayPart.PHONES in c.state.value.giveAway.left)
        source.session = DeviceSession.over(demo, backgroundScope).also { it.link.open() }
        source.snapshot.value = ready
        advanceTimeBy(60_000)
        assertTrue(c.state.value.giveAway.done, c.state.value.giveAway.toString())
        assertEquals("", demo.locationCell)
    }
}
