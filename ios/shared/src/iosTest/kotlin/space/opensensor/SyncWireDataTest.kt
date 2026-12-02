package space.opensensor

import space.opensensor.data.protocol.Frame
import space.opensensor.data.protocol.FrameCodec
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SyncWireDataTest {
    private val wire = SyncWire()

    @Test fun binaryBridgeRoundTripsWithoutHex() {
        val bytes = ByteArray(1017) { it.toByte() }
        assertContentEquals(bytes, bytes.toNSData().toByteArray())
        assertEquals(0uL, ByteArray(0).toNSData().length)
        assertContentEquals(ByteArray(0), ByteArray(0).toNSData().toByteArray())
    }

    @Test fun nsDataFacadeMatchesCanonicalFrames() {
        assertContentEquals(byteArrayOf(0x01, 0x00, 0x07), wire.envelope(wire.statusRequest()).toByteArray())
        val chunk = wire.decode(byteArrayOf(0x21, 0x34, 0x12, 4, 3, 2, 1, 1, 2, 3).toNSData())!!
        assertEquals("chunk", chunk.kind)
        assertNull(wire.decode(ByteArray(0).toNSData()))
        val token = ByteArray(32) { 0xab.toByte() }
        val handshake = wire.handshake(token.toNSData()).toByteArray()
        assertEquals(36, handshake.size)
        assertContentEquals(token, handshake.copyOfRange(4, 36))
    }

    @Test fun tokenBytesAreHandedOutOnceAndZeroed() {
        val secret = ByteArray(32) { 0xab.toByte() }
        val reply = wire.decode(FrameCodec.encode(Frame.Token(port = 7000, token = secret)).toNSData())!!
        assertEquals("token", reply.kind)
        val held = reply.token
        assertContentEquals(secret, reply.consumeToken().toByteArray())
        // The Kotlin copy is zero once Swift has its own, and a second call gets nothing.
        assertTrue(held.all { it == 0.toByte() })
        assertEquals(0uL, reply.consumeToken().length)
        assertEquals(0uL, wire.decode(FrameCodec.encode(Frame.Error(op = 0x0D, code = 14, detail = "")).toNSData())!!.consumeToken().length)
    }

    @Test fun decodeZeroesItsCopyOfTheFrame() {
        val secret = ByteArray(32) { 0xab.toByte() }
        val raw = FrameCodec.encode(Frame.Token(port = 7000, token = secret))
        val reply = wire.decodeAndZero(raw)!!
        assertTrue(raw.all { it == 0.toByte() })
        // The reply keeps its own token, so zeroing the frame leaves it whole.
        assertContentEquals(secret, reply.consumeToken().toByteArray())
        val malformed = byteArrayOf(0x50, 0x01, 0x02)
        assertNull(wire.decodeAndZero(malformed))
        assertTrue(malformed.all { it == 0.toByte() })
    }

    @Test fun frameKindReadsTheTypeByteInPlace() {
        assertEquals(FrameKind.REPLY, wire.frameKind(byteArrayOf(0x21, 0x34, 0x12, 4, 3, 2, 1, 1, 2, 3).toNSData()))
        assertEquals(FrameKind.STATUS, wire.frameKind(byteArrayOf(0x48, 0x7b, 0x7d).toNSData()))
        assertEquals(FrameKind.LIVE, wire.frameKind(byteArrayOf(0x49, 0x7b, 0x7d).toNSData()))
        assertEquals(FrameKind.INVALID, wire.frameKind(byteArrayOf(0x50).toNSData()))
        assertEquals(FrameKind.INVALID, wire.frameKind(ByteArray(0).toNSData()))
    }

    @Test fun helloCheckTakesTheFrameBody() {
        val json = """{"proto":3,"thing":"abc-123","dev":"aabbccddeeff"}"""
        val hello = FrameCodec.encode(Frame.Hello(3, 1024, json)).toNSData()
        assertEquals(HelloVerdict.ACCEPTED, wire.helloCheck(hello, thing = "abc-123", device = "aabbccddeeff").verdict)
        assertEquals(HelloVerdict.THING_CHANGED, wire.helloCheck(hello, thing = "other", device = "aabbccddeeff").verdict)
    }
}
