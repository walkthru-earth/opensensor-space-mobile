package space.opensensor.data.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The `_ossync._tcp` names of `ble-sync-protocol.md`, which firmware advertises and both phones read. */
class LanProtocolTest {
    @Test
    fun theServiceAndTxtKeysMatchTheWireContract() {
        assertEquals("_ossync._tcp", LanProtocol.SERVICE_TYPE)
        assertEquals("proto", LanProtocol.TXT_PROTO)
        assertEquals("thash", LanProtocol.TXT_THASH)
        assertEquals("fw", LanProtocol.TXT_FW)
    }

    /** The goldens of the firmware contract, checked there by `pixi run privacy-test`. */
    @Test
    fun thingHashMatchesTheFirmwareGoldens() {
        assertEquals("bb8d19f2", LanProtocol.thingHash("fixture"))
        assertEquals("7f346482", LanProtocol.thingHash("0f1e2d3c-4b5a-4978-8695-a4b3c2d1e0f0"))
    }

    @Test
    fun thingHashIsEightLowercaseHexDigits() {
        val hash = LanProtocol.thingHash("0F1E2D3C-4B5A-4978-8695-A4B3C2D1E0F0")
        assertTrue(LanProtocol.isThingHash(hash))
        // The exact INFO string is hashed, so case matters.
        assertFalse(hash == LanProtocol.thingHash("0f1e2d3c-4b5a-4978-8695-a4b3c2d1e0f0"))
    }

    @Test
    fun onlyEightLowercaseHexDigitsAreAThingHash() {
        assertTrue(LanProtocol.isThingHash("bb8d19f2"))
        assertFalse(LanProtocol.isThingHash(null))
        assertFalse(LanProtocol.isThingHash(""))
        assertFalse(LanProtocol.isThingHash("BB8D19F2"))
        assertFalse(LanProtocol.isThingHash("bb8d19f"))
        assertFalse(LanProtocol.isThingHash("bb8d19f2a"))
        assertFalse(LanProtocol.isThingHash("bb8d19g2"))
        assertFalse(LanProtocol.isThingHash(" bb8d19f"))
    }
}
