package space.opensensor.demo

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import space.opensensor.data.ble.DeviceErrorException
import space.opensensor.data.ble.DeviceSession
import space.opensensor.data.ble.InvalidConfigException
import space.opensensor.data.ble.TransportKind
import space.opensensor.data.protocol.ConfigPatch
import space.opensensor.data.protocol.Frame
import space.opensensor.data.protocol.LiveReading
import space.opensensor.data.protocol.LiveSample
import space.opensensor.data.protocol.Opcode
import space.opensensor.data.protocol.ParquetVerify
import space.opensensor.data.protocol.ProtocolError
import space.opensensor.data.protocol.Request
import space.opensensor.data.protocol.ThingMobility
import space.opensensor.model.BundledCatalog
import space.opensensor.model.SiteField
import space.opensensor.model.ThingSite
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The demo board through the same link driver and typed session both phones use. */
class DemoSensorTest {

    private fun TestScope.sensor(simulateLan: Boolean = false): DemoSensor = DemoSensor(
        address = if (simulateLan) DemoSensor.LAN_ADDRESS else DemoSensor.ADDRESS,
        simulateLan = simulateLan,
        dispatcher = StandardTestDispatcher(testScheduler),
    )

    private suspend fun open(sensor: DemoSensor, scope: CoroutineScope): DeviceSession =
        DeviceSession.over(sensor, scope).also { it.link.open() }

    @Test
    fun infoNamesTheBundledTemplate() = runTest {
        val demo = sensor()
        val session = open(demo, backgroundScope)
        val info = session.readInfo()
        val template = assertNotNull(BundledCatalog.template(assertNotNull(info.dict)))
        assertEquals(template.schema, info.schema)
        assertEquals(3, info.proto)
        assertEquals(demo.thing, info.thing)
        assertEquals(TransportKind.FAKE, demo.kind)
    }

    @Test
    fun listsAndDownloadsAFileWithItsCrc() = runTest {
        val demo = sensor()
        val session = open(demo, backgroundScope)
        val (files, end) = session.list()
        assertEquals(demo.files.size, files.size)
        assertEquals(files.size.toLong(), end.count)

        val wanted = demo.files.minBy { it.bytes.size }
        val opened = session.open(wanted.name)
        assertEquals(wanted.crc32, opened.crc32)
        val received = ArrayList<Byte>()
        var offset = 0L
        while (offset < opened.size) {
            val readEnd = session.read(opened.handle, offset, demo.maxRead.toLong()) { chunk -> received += chunk.payload.toList() }
            offset = readEnd.nextOffset
        }
        session.close(opened.handle)
        val bytes = received.toByteArray()
        assertContentEquals(wanted.bytes, bytes)
        assertEquals(opened.crc32, ParquetVerify.crc32(bytes))
        assertTrue(ParquetVerify.hasMagic(bytes))
    }

    @Test
    fun aJoinIsAnsweredWithTheStateFromBeforeIt() = runTest {
        val session = open(sensor(), backgroundScope)
        val before = assertNotNull(session.getConfig().config.wifi)
        val answer = session.setConfig(
            ConfigPatch.build {
                wifiSsid("nowhere")
                wifiPsk("wrong-password")
                wifiOn(true)
            },
        )
        assertEquals("nowhere", answer.config.wifi?.ssid)
        assertEquals(before.state, answer.config.wifi?.state)
        delay(200)
        assertEquals("connecting", session.getConfig().config.wifi?.state)
        delay(3_000)
        assertEquals("failed", session.getConfig().config.wifi?.state)
    }

    @Test
    fun liveCarriesEveryTemplateKeyInsideItsRange() = runTest {
        val demo = sensor()
        val session = open(demo, backgroundScope)
        val sample = session.live.first()
        val template = demo.template
        for ((column, key) in template.liveKeys) {
            if (key in LiveSample.HEADER || column == LiveReading.EVENT_TIME_UTC_US) continue
            assertTrue(sample.has(key), "LIVE has no $key")
            val value = assertNotNull(sample[key], "LIVE $key is null")
            val stream = assertNotNull(template.datastream(column))
            stream.plausibleRange?.let { assertTrue(value in it, "$key $value outside ${it.min}..${it.max}") }
            if (stream.classes.isNotEmpty()) assertTrue(stream.classes.any { it.value.toDouble() == value && !it.nodata }, "$key $value is no class")
        }
        assertNotNull(sample.seq)
    }

    @Test
    fun liveCarriesUtcInMicrosecondsOnlyOnceTheClockIsSet() = runTest {
        val demo = sensor()
        val session = open(demo, backgroundScope)
        val utcKey = assertNotNull(demo.template.liveKeys[LiveReading.EVENT_TIME_UTC_US])
        assertFalse(session.live.first().has(utcKey), "LIVE has $utcKey before SET_TIME")
        val epoch = 1_793_300_000L
        session.setTime(epoch)
        val utc = assertNotNull(session.live.first { it.has(utcKey) }[utcKey])
        assertTrue(utc >= epoch * 1_000_000.0 && utc < (epoch + 3_600) * 1_000_000.0, "$utcKey $utc is not microseconds after $epoch")
    }

    @Test
    fun setTimeRefusesATimeBeforeTheFloorAndAfter2100() = runTest {
        val floor = 1_793_232_000L // 2026-10-29T00:00Z
        val end = 4_102_444_800L // 2100-01-01T00:00Z
        val session = open(sensor(), backgroundScope)
        for (epoch in listOf(floor - 1, end + 1)) {
            val refused = assertFailsWith<DeviceErrorException>("$epoch") { session.setTime(epoch) }
            assertEquals(ProtocolError.INVALID_EPOCH, refused.protocolError)
        }
        session.setTime(floor)
    }

    @Test
    fun liveValuesPassTheirTemplateGates() = runTest {
        val demo = sensor()
        val session = open(demo, backgroundScope)
        val sample = session.live.first()
        val template = demo.template
        for ((column, key) in template.liveKeys) {
            val gate = template.datastream(column)?.validWhen ?: continue
            val gateKey = template.liveKeys[gate.column] ?: continue
            assertTrue(gate.accepts(sample[gateKey]), "$key is gated off by ${gate.column}")
        }
    }

    @Test
    fun setConfigAcceptsKnownKeysAndRefusesUnknownOnes() = runTest {
        val demo = sensor()
        val session = open(demo, backgroundScope)
        session.setConfig(ConfigPatch.build { thingMobility(ThingMobility.MOVING) })
        assertEquals("moving", demo.mobility)

        // One key it does not know refuses the whole patch, like the firmware, so nothing applies.
        val refused = assertFailsWith<DeviceErrorException> {
            session.setConfig(ConfigPatch.build { thingMobility(ThingMobility.FIXED).sensorIdentity("acme", "x1", "42") })
        }
        assertEquals(ProtocolError.INVALID_CONFIG, refused.protocolError)
        assertEquals("moving", demo.mobility)
    }

    /** The app confirms a saved area only when the cell and the country both read back. */
    @Test
    fun aSavedAreaReadsBackWithItsCountry() = runTest {
        val session = open(sensor(), backgroundScope)
        session.setConfig(ConfigPatch.build { location("887576942dfffff", "GH") })
        val saved = session.getLocationPage()?.location
        assertEquals("887576942dfffff" to "GH", saved?.cell to saved?.country)
    }

    @Test
    fun theLanVariantRefusesTheToken() = runTest {
        val demo = sensor(simulateLan = true)
        val session = open(demo, backgroundScope)
        assertEquals(TransportKind.LAN, demo.kind)
        val refused = assertFailsWith<DeviceErrorException> { session.getToken() }
        assertEquals(ProtocolError.NOT_ALLOWED_ON_LINK, refused.protocolError)
    }

    /** Pins the wire answer itself, since a null upload target also follows a page 8 CONFIG without `up`. */
    @Test
    fun pageEightAndALongBodyAnswerErrorOnePage() = runTest {
        val session = open(sensor(), backgroundScope)
        for (request in listOf(byteArrayOf(Opcode.GET_CONFIG.toByte(), 8), byteArrayOf(Opcode.GET_CONFIG.toByte(), 0, 0))) {
            val error = session.rawCommand(request).last().second as Frame.Error
            assertEquals(ProtocolError.MALFORMED_REQUEST.code, error.code)
            assertEquals("page", error.detail)
        }
    }

    @Test
    fun theUploadPagesAnswerErrorOneLikeABoardWithoutTheUploadLayer() = runTest {
        val session = open(sensor(), backgroundScope)
        // Page 8 answering ERROR 1 means the board offers no upload, so pages 9 to 12 are not asked.
        assertNull(session.getUploadTarget())
        val refused = assertFailsWith<DeviceErrorException> { session.getUploadStatus() }
        assertEquals(ProtocolError.MALFORMED_REQUEST, refused.protocolError)
        assertEquals("page", refused.frame.detail)
        // Pages up to 7 still answer.
        assertNotNull(session.getConfig())
    }

    @Test
    fun theSiteIsWrittenAndEmptiedOnItsPages() = runTest {
        val session = open(sensor(), backgroundScope)
        session.setConfig(ConfigPatch.build { site(SiteField.TITLE, "A \"small\" kitchen").site(SiteField.DESCRIPTION, "By the window") })
        assertEquals(listOf("A \"small\" kitchen", "By the window"), session.getSite()?.let { listOf(it.title, it.description) })
        session.setConfig(ConfigPatch.build { SiteField.entries.forEach { site(it, "") } })
        assertEquals(ThingSite("", "", "", "", ""), session.getSite())
    }

    @Test
    fun theWifiNameIsEmptyOnlyWhileWifiIsOff() = runTest {
        val session = open(sensor(), backgroundScope)
        session.setConfig(ConfigPatch.build { wifiSsid("home").wifiPsk("not a real one").wifiOn(true) })
        assertEquals("", session.setConfig(ConfigPatch.build { forgetWifi() }).config.wifi?.ssid)
        assertEquals(0, session.getConfig().config.wifi?.pskSet)
        assertFailsWith<InvalidConfigException> { session.setConfig(ConfigPatch.build { wifiOn(true) }) }
    }

    /** A link that ends with an answer on its way, and the next one, which must not get that answer. */
    @Test
    fun theNextLinkGetsNoAnswerOfTheLinkBefore() = runTest {
        val demo = sensor()
        val first = open(demo, backgroundScope)
        demo.writeControl(Request.GetConfig.encode())
        first.link.close("out of range")
        advanceTimeBy(1_000)
        assertNotNull(open(demo, backgroundScope).getLocationPage()?.location)
    }

    @Test
    fun theBluetoothVariantHandsOutAToken() = runTest {
        val session = open(sensor(), backgroundScope)
        assertEquals(32, session.getToken().token.size)
    }

    @Test
    fun addressesAreKnownAsDemo() {
        assertTrue(DemoSensor.isDemo(DemoSensor.ADDRESS))
        assertTrue(DemoSensor.isDemo(DemoSensor.LAN_ADDRESS))
        assertFalse(DemoSensor.isDemo("AA:BB:CC:DD:EE:FF"))
    }

    @Test
    fun aFlushNamesItsFileByTheSlotAndTheNextOneGetsANumber() = runTest {
        val demo = sensor()
        val session = open(demo, backgroundScope)
        session.setTime(1_793_279_100L) // 2026-10-29T13:05Z
        val before = demo.files.map { it.name }.toSet()
        repeat(2) {
            session.live.first()
            session.flush()
        }
        val day = "thing=${demo.thing}/year=2026/month=10/day=29"
        assertEquals(listOf("$day/data_1300.parquet", "$day/data_1300_02.parquet"), demo.files.map { it.name }.filter { it !in before })
    }
}
