package space.opensensor.usb

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs

class SerialReplyTest {
    private fun one(line: String): SerialReply = SerialReply.parse(line).single()

    @Test
    fun theFormatsOfTheFirmwareAreRead() {
        assertEquals(SerialReply.FileEntry("a/b.parquet", 38_000), one("PARQUET FILE name=a/b.parquet bytes=38000"))
        assertEquals(SerialReply.Begin("a/b.parquet", 38_000), one("PARQUET DATA BEGIN name=a/b.parquet bytes=38000"))
        assertEquals(SerialReply.End("a/b.parquet", 38_000, 0xfedcba98), one("PARQUET DATA END name=a/b.parquet bytes=38000 crc32=fedcba98"))
        val data = assertIs<SerialReply.Data>(one("PARQUET DATA offset=256 hex=00ff7f"))
        assertEquals(256, data.offset)
        assertContentEquals(byteArrayOf(0, -1, 127), data.bytes)
        assertEquals(SerialReply.Status(FakeConsole.THING, FakeConsole.BOARD_SCHEMA), one(FakeConsole().status()))
        assertEquals(SerialReply.SchemaBegin(FakeConsole.DICTIONARY, FakeConsole.TEMPLATE), one(FakeConsole.SCHEMA.first()))
        assertEquals(SerialReply.ListEnd, one("PARQUET LIST END"))
        assertEquals(SerialReply.Restarted, one(FakeConsole.BOOT.trim()))
    }

    @Test
    fun errorsBecomeKnownReasonsAndOtherOperationsAreLogs() {
        fun failed(line: String) = assertIs<SerialReply.Failed>(one(line)).let { it.operation to it.reason }
        assertEquals(SerialReply.Operation.LIST to SerialReply.Reason.BUSY_LIST, failed("PARQUET ERROR operation=list reason=busy-list"))
        assertEquals(SerialReply.Operation.LIST to SerialReply.Reason.OTHER, failed("PARQUET ERROR operation=list errno=5"))
        assertEquals(SerialReply.Operation.GET to SerialReply.Reason.POWER_CRITICAL, failed("PARQUET ERROR operation=get reason=power-critical offset=512"))
        assertEquals(SerialReply.Operation.COMMAND to SerialReply.Reason.TOO_LONG_OR_BUSY, failed("PARQUET ERROR operation=command reason=too-long-or-busy"))
        assertEquals(SerialReply.Operation.GET to SerialReply.Reason.OTHER, failed("PARQUET ERROR operation=get reason=something-new"))
        assertEquals(emptyList(), SerialReply.parse("PARQUET ERROR operation=upload reason=http"))
    }

    @Test
    fun logLinesParseToNothing() {
        for (log in FakeConsole.LOGS) assertEquals(emptyList(), SerialReply.parse(log.trim()))
        assertEquals(emptyList(), SerialReply.parse("PARQUET PARTIAL retained=0 quarantine_files=0"))
        assertEquals(emptyList(), SerialReply.parse("PARQUET FIELD name=pm25 type=1"))
    }

    @Test
    fun aReplyBehindOtherTextOnItsLineIsStillRead() {
        assertEquals(SerialReply.ListEnd, one("I (99) heap ok PARQUET LIST ENDI (100) more"))
        assertEquals(SerialReply.FileEntry("b.parquet", 12), one("I (99) cutPARQUET FILE name=b.parquet bytes=12"))
        assertEquals(
            listOf(SerialReply.Damaged, SerialReply.FileEntry("b.parquet", 12)),
            SerialReply.parse("PARQUET FILE name=a.parqPARQUET FILE name=b.parquet bytes=12"),
        )
    }

    @Test
    fun cutOrMixedLinesAreDamaged() {
        val cut = listOf(
            "PARQUET FILE name=a.parquet",
            "PARQUET FILE name=a.parquet bytes=12x",
            "PARQUET FILE name=a.parquet bytes=99999999999",
            "PARQUET DATA offset=0 hex=0",
            "PARQUET DATA offset=0 hex=",
            "PARQUET DATA offset=0 hex=00zz",
            "PARQUET DATA offset= hex=00",
            "PARQUET DATA offset=-1 hex=00",
            "PARQUET DATA offset=12345678901 hex=00",
            "PARQUET DATA offs",
            "PARQUET DATA END name=a.parquet bytes=12 crc32=123",
        )
        for (line in cut) assertEquals(SerialReply.Damaged, one(line), line)
        for (status in listOf("thing=0f3a6c1e-5b7d", "thing=${FakeConsole.THING} schema=air")) {
            assertEquals(SerialReply.StatusCut, one("PARQUET STATUS buffered=1 $status"))
        }
        assertEquals(SerialReply.SchemaBegin(null, null), one("PARQUET SCHEMA BEGIN schema=x sha256=short desc=${FakeConsole.TEMPLATE}"))
    }
}
