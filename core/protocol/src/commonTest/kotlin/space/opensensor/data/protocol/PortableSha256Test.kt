package space.opensensor.data.protocol

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** [PortableSha256] against the platform [Sha256], `MessageDigest` on the JVM and CommonCrypto on iOS. */
class PortableSha256Test {
    @Test
    fun everyLengthAroundABlockAndEverySplitHashesAsThePlatformDoes() {
        val random = Random(256)
        for (size in 0..260) {
            val bytes = random.nextBytes(size)
            val expected = Sha256().apply { update(bytes, 0, size) }.digest().toHex()
            val portable = PortableSha256()
            var at = 0
            while (at < size) {
                val n = random.nextInt(1, size - at + 1)
                portable.update(bytes, at, n)
                at += n
            }
            assertEquals(expected, portable.digest().toHex(), "$size bytes")
        }
    }

    /** 64 bytes, so the padding takes a block of its own. The digest is what `shasum -a 256` prints. */
    @Test
    fun aMessageOfOneWholeBlock() {
        val text = "0123456789abcdef".repeat(4).encodeToByteArray()
        assertEquals("a8ae6e6ee929abea3afcfc5258c8ccd6f85273e0d4626d26c7279f3250f77c8e", PortableSha256().apply { update(text, 0, text.size) }.digest().toHex())
    }

    @Test
    fun aFinishedHashAndAnOutOfRangeSliceAreRefused() {
        val sha = PortableSha256()
        assertFailsWith<IndexOutOfBoundsException> { sha.update(ByteArray(4), 2, 3) }
        sha.digest()
        assertFailsWith<IllegalStateException> { sha.update(ByteArray(1), 0, 1) }
        assertFailsWith<IllegalStateException> { sha.digest() }
    }
}
