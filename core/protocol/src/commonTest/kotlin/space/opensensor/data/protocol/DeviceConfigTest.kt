package space.opensensor.data.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/** CONFIG JSON and SET_CONFIG line builder (docs/ble-sync-protocol.md, "Device configuration"). */
class DeviceConfigTest {
    private val full = """{"ble":{"pair":"random","pin_set":1,"pin_default":1,"bonds":1,"display":1},""" +
        """"wifi":{"on":1,"ssid":"home","psk_set":1,"state":"connected","ip":"192.168.1.42","rssi":-58,"mac":"e0..6b40"},""" +
        """"lan":{"on":1,"port":47390,"host":"os-6b40","clients":0}}"""

    @Test
    fun `full document parses`() {
        val c = DeviceConfig.parse(full)
        assertEquals(PairMode.RANDOM, c.ble?.pairMode)
        assertEquals(1, c.ble?.pinSet)
        assertTrue(c.ble!!.isPinDefault)
        assertEquals(1, c.ble?.bonds)
        assertEquals(1, c.ble?.display)
        assertTrue(c.wifi!!.isOn)
        assertEquals("home", c.wifi?.ssid)
        assertEquals(1, c.wifi?.pskSet)
        assertEquals(WifiState.CONNECTED, c.wifi?.wifiState)
        assertEquals("192.168.1.42", c.wifi?.ip)
        assertEquals(-58, c.wifi?.rssi)
        assertTrue(c.lan!!.isOn)
        assertEquals(47390, c.lan?.port)
        assertEquals("os-6b40", c.lan?.host)
        assertEquals(0, c.lan?.clients)
    }

    @Test
    fun `absent objects and keys are null and unknown keys are ignored`() {
        val c = DeviceConfig.parse("""{"ble":{"pair":"fixed","pin":42,"future":true},"extra":{"x":1}}""")
        assertEquals(PairMode.FIXED, c.ble?.pairMode)
        assertNull(c.ble?.pinSet) // a legacy echoed pin is ignored, only pin_set counts
        assertFalse("42" in c.ble.toString())
        assertNull(c.ble?.pinDefault)
        assertFalse(c.ble!!.isPinDefault)
        assertNull(c.wifi)
        assertNull(c.lan)
        assertNull(DeviceConfig.parse("{}").ble)
        assertNull(PairMode.fromWire("weird"))
        assertNull(WifiState.fromWire(null))
        assertNull(DeviceConfig.parse("""{"wifi":{"state":"rebooting"}}""").wifi?.wifiState)
    }

    @Test
    fun `patch emits key=value lines in order with trailing newline and dedups keys`() {
        val p = ConfigPatch.build {
            blePair(PairMode.FIXED)
            blePin("000123")
            wifiOn(false)
            wifiOn(true)
            lanOn(false)
            clearBonds()
            rotateToken()
        }
        assertEquals("ble.pair=fixed\nble.pin=000123\nwifi.on=1\nlan.on=0\nble.clear_bonds=1\nlan.rotate_token=1\n", p.encode())
        assertEquals("ble.pair,ble.pin,wifi.on,lan.on,ble.clear_bonds,lan.rotate_token", p.describe())
    }

    @Test
    fun `Wi-Fi is forgotten in one request that turns it off first`() {
        assertEquals("wifi.on=0\nwifi.ssid=\nwifi.psk=\n", ConfigPatch.build { forgetWifi() }.encode())
    }

    @Test
    fun `patch never prints secret values`() {
        val p = ConfigPatch.build { wifiSsid("home"); wifiPsk("hunter2hunter2") }
        assertFalse(p.toString().contains("hunter2"))
        assertFalse(Request.SetConfig(p).toString().contains("hunter2"))
        assertEquals("wifi.ssid=home\nwifi.psk=hunter2hunter2\n", p.encode())
    }

    @Test
    fun `only the passphrase and the pin mark a patch as secret`() {
        assertTrue(ConfigPatch.build { wifiPsk("<dev psk>") }.carriesSecret)
        assertTrue(ConfigPatch.build { blePair(PairMode.FIXED); blePin("000000") }.carriesSecret)
        assertFalse(ConfigPatch.build { wifiSsid("<dev ssid>"); wifiOn(true) }.carriesSecret)
        assertFalse(ConfigPatch.build { blePair(PairMode.RANDOM); lanOn(true); rotateToken(); clearBonds() }.carriesSecret)
    }

    @Test
    fun `pin must be exactly six digits`() {
        for (bad in listOf("", "12345", "1234567", "12a456", "１２３４５６", " 12345")) {
            try {
                ConfigPatch.build { blePin(bad) }
                fail("PIN '$bad' should be rejected")
            } catch (_: ConfigValidationException) {
            }
        }
        assertEquals("ble.pin=000000\n", ConfigPatch.build { blePin("000000") }.encode())
        assertEquals("ble.pin=999999\n", ConfigPatch.build { blePin("999999") }.encode())
    }

    @Test
    fun `ssid and psk limits are in bytes not chars`() {
        ConfigPatch.build { wifiSsid("a".repeat(32)) }
        try {
            ConfigPatch.build { wifiSsid("a".repeat(33)) }
            fail("33-byte SSID should be rejected")
        } catch (_: ConfigValidationException) {
        }
        try {
            ConfigPatch.build { wifiSsid("é".repeat(17)) } // 34 bytes
            fail("34-byte SSID should be rejected")
        } catch (_: ConfigValidationException) {
        }
        try {
            ConfigPatch.build { wifiSsid("") }
            fail("empty SSID should be rejected")
        } catch (_: ConfigValidationException) {
        }
        try {
            ConfigPatch.build { wifiSsid("a\nb") }
            fail("line break in SSID would corrupt the line format")
        } catch (_: ConfigValidationException) {
        }
        ConfigPatch.build { wifiPsk("") } // open network
        ConfigPatch.build { wifiPsk("p".repeat(63)) }
        try {
            ConfigPatch.build { wifiPsk("p".repeat(64)) }
            fail("64-byte PSK should be rejected")
        } catch (_: ConfigValidationException) {
        }
    }

    @Test
    fun `empty patch is detectable`() {
        val p = ConfigPatch.build { }
        assertTrue(p.isEmpty)
        assertEquals("", p.encode())
    }

    @Test
    fun `psk follows the WPA2 length rule in bytes`() {
        ConfigPatch.build { wifiPsk("a".repeat(ConfigPatch.PSK_MIN_BYTES)) }
        for (short in listOf("a", "a".repeat(ConfigPatch.PSK_MIN_BYTES - 1), "ééé")) {
            val e = assertFailsWith<ConfigValidationException> { ConfigPatch.build { wifiPsk(short) } }
            assertEquals(ConfigProblem.PSK_TOO_SHORT, e.problem)
        }
        // Four 2 byte letters reach the 8 byte floor.
        ConfigPatch.build { wifiPsk("éééé") }
        val long = assertFailsWith<ConfigValidationException> { ConfigPatch.build { wifiPsk("a".repeat(ConfigPatch.PSK_MAX_BYTES + 1)) } }
        assertEquals(ConfigProblem.PSK_TOO_LONG, long.problem)
    }

    @Test
    fun `wifi values refuse every control character`() {
        val controls = (0x00 until 0x20).map { it.toChar() } + '\u007F'
        for (c in controls) {
            val ssid = assertFailsWith<ConfigValidationException>("ssid ${c.code}") { ConfigPatch.build { wifiSsid("aaaa${c}aaaa") } }
            assertEquals(ConfigProblem.LINE_BREAK, ssid.problem)
            val psk = assertFailsWith<ConfigValidationException>("psk ${c.code}") { ConfigPatch.build { wifiPsk("aaaa${c}aaaa") } }
            assertEquals(ConfigProblem.LINE_BREAK, psk.problem)
        }
        // Space, tilde and non ASCII letters stay allowed.
        ConfigPatch.build { wifiSsid("a b~é"); wifiPsk("aaaa aaaa~é") }
    }

    @Test
    fun `sensor identity refuses a line break in any field`() {
        for (bad in listOf("a\nb", "a\rb", "a\u0000b")) {
            val cases = listOf<ConfigPatch.Builder.() -> Unit>(
                { sensorIdentity(bad, "Model", "S-1") },
                { sensorIdentity("Vendor", bad, "S-1") },
                { sensorIdentity("Vendor", "Model", bad) },
            )
            cases.forEach { case ->
                val e = assertFailsWith<ConfigValidationException> { ConfigPatch.build(case) }
                assertEquals(ConfigProblem.LINE_BREAK, e.problem)
            }
        }
    }

    @Test
    fun `sensor identity patch and board echo agree`() {
        val patch = ConfigPatch.build { sensorIdentity("Plantower", "PMS5003T", "PMS5003T-202604081332") }
        assertEquals(
            "sensor.vendor=Plantower\nsensor.model=PMS5003T\nsensor.serial=PMS5003T-202604081332\n",
            patch.encode(),
        )
        val config = DeviceConfig.parse("""{"sensor":{"vendor":"Plantower","model":"PMS5003T","serial":"PMS5003T-202604081332"}}""")
        assertEquals("PMS5003T-202604081332", config.sensor?.serial)
    }

    @Test
    fun locationPageAndPatchCarryOnlyCellAndDeclaredCountry() {
        val text = """{"location":{"cell":"85283083fffffff","resolution":5,"cell_resolution":5,"lat":37.79,"lon":-122.35,"country":"US"}}"""
        val location = DeviceConfig.parse(text).location!!
        assertEquals("85283083fffffff", location.cell)
        assertEquals(5, location.cellResolution)
        assertEquals(37.79, location.lat)
        assertEquals("US", location.country)
        assertEquals(listOf(Opcode.GET_CONFIG.toByte()), Request.GetConfig.encode().toList())
        assertEquals(listOf(Opcode.GET_CONFIG.toByte(), 1.toByte()), Request.GetConfigPage(Request.GetConfigPage.LOCATION).encode().toList())
        val patch = ConfigPatch.build { location("8828308281fffff", "US") }
        assertEquals("location.cell=8828308281fffff\nlocation.resolution=8\nlocation.country=US\n", patch.encode())
        assertFalse("37.79" in patch.encode())
        assertNull(DeviceConfig.parse("{}").location)
        assertEquals("location.cell=\nlocation.resolution=8\nlocation.country=\n", ConfigPatch.build { location("", "") }.encode())
    }

    @Test
    fun `the location patch sends only res 8 cells`() {
        // Res 5, res 9, not a cell, upper case and a res 8 index with a bad digit.
        for (cell in listOf("85283083fffffff", "8928308280fffff", "123", "8828308281FFFFF", "887576970a3ffff")) {
            assertFailsWith<IllegalArgumentException>(cell) { ConfigPatch.build { location(cell, "") } }
        }
        val field = ConfigFields.of(ConfigFields.LOCATION_RESOLUTION)!!
        assertEquals(FieldType.IntBetween(8, 8), field.type)
    }

    @Test
    fun `thing mobility patch sends the wire value`() {
        assertEquals("thing.mobility=moving\n", ConfigPatch.build { thingMobility(ThingMobility.MOVING) }.encode())
        assertEquals("thing.mobility=fixed\n", ConfigPatch.build { thingMobility(ThingMobility.FIXED) }.encode())
        val field = ConfigFields.of(ConfigFields.THING_MOBILITY)!!
        assertEquals(FieldType.Choice(listOf("fixed", "moving")), field.type)
        assertEquals(Applies.NEXT_SAMPLE, field.applies)
        assertFalse(field.secret || field.disrupts)
        assertEquals(Confirm.Never, field.confirm)
    }

    @Test
    fun `gnss cell is an offer only when it is a res 8 cell`() {
        fun offer(json: String) = DeviceConfig.parse("""{"location":{"cell":""$json}}""").location!!.gnssCell
        assertEquals("8828308281fffff", offer(""","gnss_cell":"8828308281fffff""""))
        assertNull(offer(""), "absent")
        assertNull(offer(""","gnss_cell":"""""), "empty, no fresh fix")
        assertNull(offer(""","gnss_cell":null"""), "null")
        assertNull(offer(""","gnss_cell":"85283083fffffff""""), "res 5")
        assertNull(offer(""","gnss_cell":"8928308280fffff""""), "res 9")
        assertNull(offer(""","gnss_cell":"8828308281FFFFF""""), "upper case")
        assertNull(offer(""","gnss_cell":"887576970a3ffff""""), "a res 8 index with a digit of 0 where 7 belongs")
        assertNull(offer(""","gnss_cell":"not a cell""""), "garbage")
    }

    @Test
    fun `thing setup reads as the board answer and is null on older firmware`() {
        fun thing(json: String) = DeviceConfig.parse(json).thing!!
        val v624 = """{"location":{"cell":"","resolution":8,"cell_resolution":0,"lat":null,"lon":null,"country":""},"thing":{"mobility":"fixed","setup":1}}"""
        assertEquals(true, thing(v624).needsSetup)
        assertEquals(ThingMobility.FIXED, thing(v624).thingMobility)
        assertEquals(false, thing("""{"thing":{"mobility":"fixed","setup":0}}""").needsSetup)
        assertNull(thing("""{"thing":{"mobility":"fixed"}}""").needsSetup, "older firmware")
    }

    @Test
    fun `thing mobility parses and phone cell is not an app key`() {
        val page1 = """{"location":{"cell":"","resolution":8,"cell_resolution":null,"lat":null,"lon":null,"country":""},"thing":{"mobility":"fixed"}}"""
        assertEquals(ThingMobility.FIXED, DeviceConfig.parse(page1).thing?.thingMobility)
        assertNull(DeviceConfig.parse("""{"thing":{"mobility":"drifting"}}""").thing?.thingMobility)
        assertNull(DeviceConfig.parse("{}").thing)
        assertNull(ConfigFields.of(ConfigPatch.KEY_LOCATION_PHONE_CELL))
    }
}
