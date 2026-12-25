package space.opensensor.usb

import kotlin.test.Test
import kotlin.test.assertEquals

class SerialLinesTest {
    private fun SerialLines.read(bytes: ByteArray, chunk: Int): List<String> = buildList {
        for (from in bytes.indices step chunk) {
            offer(bytes.copyOfRange(from, minOf(bytes.size, from + chunk)))
            while (true) add(next() ?: break)
        }
    }

    @Test
    fun linesSurviveEveryChunkSize() {
        val text = "one\r\ntwo\n\nthree \u00b5\r\nnot ended".encodeToByteArray()
        for (chunk in 1..text.size) assertEquals(listOf("one", "two", "", "three \u00b5"), SerialLines(32).read(text, chunk))
    }

    @Test
    fun anOverlongLineIsDroppedAndTheNextOneIsRead() {
        val text = ("x".repeat(1_000) + "\nshort\n").encodeToByteArray()
        for (chunk in listOf(1, 7, 2_000)) assertEquals(listOf("short"), SerialLines(16).read(text, chunk))
        assertEquals(listOf("x".repeat(16)), SerialLines(16).read(("x".repeat(16) + "\n").encodeToByteArray(), 5))
    }

    @Test
    fun aResetForgetsAHalfLine() {
        val lines = SerialLines(16)
        assertEquals(emptyList(), lines.read("old".encodeToByteArray(), 3))
        lines.reset()
        assertEquals(listOf("new"), lines.read("new\n".encodeToByteArray(), 4))
    }
}
