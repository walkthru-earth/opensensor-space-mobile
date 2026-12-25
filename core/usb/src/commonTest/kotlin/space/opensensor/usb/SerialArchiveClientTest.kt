package space.opensensor.usb

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import space.opensensor.data.protocol.ParquetVerify
import space.opensensor.data.protocol.ProtocolError
import space.opensensor.data.sync.WholeRead
import space.opensensor.link.DisconnectCause
import space.opensensor.link.LinkClosedException
import space.opensensor.link.TimeoutPhase
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SerialArchiveClientTest {
    private suspend fun <T> TestScope.on(console: FakeConsole, limits: SerialLimits = SerialLimits(), block: suspend (SerialArchiveClient) -> T): T =
        SerialArchiveClient.use(console, limits, testTimeSource, block)

    private suspend fun TestScope.failure(console: FakeConsole, limits: SerialLimits = SerialLimits(), block: suspend (SerialArchiveClient) -> Unit): DisconnectCause {
        val thrown = assertFailsWith<LinkClosedException> { on(console, limits, block) }
        var next: Throwable? = thrown
        while (next != null) {
            assertFalse(FakeConsole.SECRET in next.toString(), "an exception quotes the stream")
            next = next.cause
        }
        assertEquals(1, console.closes, "the port is closed")
        return thrown.disconnectCause
    }

    private fun assertWhole(file: FakeConsole.BoardFile, read: WholeRead) {
        val whole = assertIs<WholeRead.Bytes>(read)
        assertContentEquals(file.bytes, whole.bytes)
        assertEquals(ParquetVerify.crc32(file.bytes), whole.crc32)
    }

    @Test
    fun theSensorIsNamedByItsThingAndTemplate() = runTest {
        val console = FakeConsole()
        val identity = on(console) { it.identify() }

        assertEquals(SerialIdentity(FakeConsole.THING, FakeConsole.BOARD_SCHEMA, FakeConsole.DICTIONARY, FakeConsole.TEMPLATE), identity)
        assertEquals(SerialSettings(115_200, dataTerminalReady = true, requestToSend = true), console.settings)
        assertEquals(1, console.closes)
    }

    @Test
    fun aBoardThatCannotPrintItsTemplateIsStillNamed() = runTest {
        val console = FakeConsole()
        console.answer = { command, _ -> if (command == "parquet schema") "PARQUET ERROR operation=command reason=unknown-command\n" else null }
        val identity = on(console) { it.identify() }
        assertEquals(FakeConsole.THING, identity.thing)
        assertNull(identity.templateSha256)
    }

    @Test
    fun aStatusLineWithoutAWholeThingNeverNamesASensor() = runTest {
        val console = FakeConsole()
        console.answer = { command, _ -> if (command == "parquet status") "PARQUET STATUS buffered=1 thing=0f3a6c1e-5b7d codec=zstd schema=air_v3 config=c\n" else null }
        assertIs<DisconnectCause.Timeout>(failure(console) { it.identify() })
        assertEquals(List(3) { "parquet status" }, console.commands)
    }

    @Test
    fun logsAroundEveryLineAndEveryChunkSizeChangeNothing() = runTest {
        for (chunk in listOf(1, 2, 3, 7, 61, 512, 100_000)) {
            val console = FakeConsole(chunk = chunk)
            console.logBetween = { at -> FakeConsole.LOGS[at % FakeConsole.LOGS.size] }
            console.print("half a line of an old log")
            on(console) { client ->
                assertEquals(FakeConsole.TEMPLATE, client.identify().templateSha256)
                val listing = client.list()
                assertEquals(console.files.map { it.name to it.bytes.size.toLong() }, listing.files.map { it.name to it.bytes })
                assertEquals(0, listing.damagedLines)
                for (file in console.files) assertWhole(file, client.get(file.name))
            }
            assertEquals(5, console.commands.size, "nothing was asked twice at chunk $chunk")
        }
    }

    @Test
    fun aDamagedCopyIsAskedAgain() = runTest {
        val file = FakeConsole().files.first()
        val lines = FakeConsole.transfer(file.name, file.bytes)
        val damaged = mapOf(
            "a lost line" to (lines.take(2) + lines.drop(3)),
            "a doubled line" to (lines.take(2) + lines.drop(1)),
            "a cut line" to lines.mapIndexed { at, line -> if (at == 2) line.dropLast(9) else line },
            "a glued line" to (listOf(lines[0], lines[1].dropLast(40) + lines[2]) + lines.drop(3)),
            "a bad CRC" to FakeConsole.transfer(file.name, file.bytes, crc32 = 1),
            "a changed byte" to FakeConsole.transfer(file.name, file.bytes.copyOf().also { it[500] = (it[500] + 1).toByte() }, crc32 = ParquetVerify.crc32(file.bytes)),
            "a short file" to (lines.take(3) + lines.last()),
            "a restart" to (lines.take(3) + FakeConsole.BOOT.trim()),
            "an error in the middle" to (lines.take(3) + "PARQUET ERROR operation=get reason=invalid-file"),
            "another file inside" to (lines.take(2) + FakeConsole.transfer("b.parquet", FakeConsole.parquet(9, 300)) + lines.drop(2)),
        )
        for ((what, reply) in damaged) {
            val console = FakeConsole()
            console.answer = { command, time -> if (command.startsWith("parquet get") && time == 1) reply.joinToString("") { "$it\n" } else null }
            on(console) { assertWhole(file, it.get(file.name)) }
            assertEquals(2, console.asked.size, what)
        }
    }

    @Test
    fun aFileThatStaysDamagedIsGivenUpWithoutEndingTheLink() = runTest {
        val console = FakeConsole()
        val (first, second) = console.files
        console.answer = { command, _ ->
            when {
                !command.endsWith(first.name) -> null
                else -> FakeConsole.transfer(first.name, first.bytes).let { it.take(2) + it.last() }.joinToString("") { "$it\n" }
            }
        }
        on(console) { client ->
            assertIs<WholeRead.Broken>(client.get(first.name))
            assertWhole(second, client.get(second.name))
        }
        assertEquals(4, console.asked.size)
    }

    @Test
    fun aCopyWithTheWrongCrcReachesTheArchiveCheckWithTheCrcOfTheBoard() = runTest {
        val console = FakeConsole()
        val file = console.files.first()
        console.answerTo("parquet get") { _, _ -> FakeConsole.transfer(file.name, file.bytes, crc32 = 7).joinToString("") { "$it\n" } }
        val read = assertIs<WholeRead.Bytes>(on(console) { it.get(file.name) })
        assertEquals(7, read.crc32)
        assertEquals(3, console.asked.size)
    }

    @Test
    fun aPulledCableEndsTheRun() = runTest {
        for (fault in listOf(null, IllegalStateException(FakeConsole.SECRET))) {
            val console = FakeConsole()
            val file = console.files.first()
            console.readFault = fault
            console.answerTo("parquet get") { command, _ -> console.reply(command).take(900) + FakeConsole.UNPLUG }
            assertIs<DisconnectCause.PeerClosed>(failure(console) { it.get(file.name) })
            assertEquals(1, console.asked.size)
        }
    }

    @Test
    fun aPortThatDoesNotOpenOrWriteEndsTheRun() = runTest {
        assertEquals(DisconnectCause.Unreachable, failure(FakeConsole().also { it.failOpen = true }) { it.identify() })
        assertIs<DisconnectCause.PeerClosed>(failure(FakeConsole().also { it.failWrite = true }) { it.identify() })
    }

    @Test
    fun aBusyBoardIsAskedAgainAndThenReportedBusy() = runTest {
        for (reason in listOf("operation=list reason=busy-list", "operation=command reason=too-long-or-busy")) {
            val busyOnce = FakeConsole()
            busyOnce.answerTo("parquet list") { _, time -> if (time == 1) "PARQUET ERROR $reason\n" else null }
            assertEquals(2, on(busyOnce) { it.list() }.files.size)

            val busy = FakeConsole()
            busy.answerTo("parquet list") { _, _ -> "PARQUET ERROR $reason\n" }
            assertEquals(DisconnectCause.Busy, failure(busy) { it.list() })
            assertEquals(3, busy.asked.size)
        }
        val power = FakeConsole()
        power.answerTo("parquet get") { command, _ -> power.reply(command).lines().take(3).joinToString("\n") + "\nPARQUET ERROR operation=get reason=power-critical offset=512\n" }
        assertEquals(DisconnectCause.Busy, failure(power) { it.get(power.files.first().name) })
    }

    @Test
    fun aFileTheBoardRefusesIsNotAskedAgain() = runTest {
        val expected = mapOf(
            "reason=open" to ProtocolError.OPEN_FAILED,
            "reason=invalid-name" to ProtocolError.INVALID_NAME,
            "reason=invalid-file" to ProtocolError.NOT_FINALIZED_PARQUET,
        )
        for ((reason, error) in expected) {
            val console = FakeConsole()
            console.answerTo("parquet get") { _, _ -> "PARQUET ERROR operation=get $reason\n" }
            assertEquals(error, assertIs<WholeRead.Refused>(on(console) { it.get("a.parquet") }).error)
            assertEquals(1, console.asked.size)
        }
    }

    @Test
    fun aHalfTypedLineOfAnotherProgramCostsOneRetry() = runTest {
        val console = FakeConsole()
        console.answerTo("parquet list") { _, time -> if (time == 1) "PARQUET ERROR operation=command reason=unknown-command\n" else null }
        assertEquals(2, on(console) { it.list() }.files.size)
        assertEquals(2, console.asked.size)
    }

    @Test
    fun aSilentBoardAndOneThatOnlyLogsBothTimeOut() = runTest {
        val limits = SerialLimits(attempts = 1)
        val silent = FakeConsole().also { it.answer = { _, _ -> "" } }
        assertEquals(DisconnectCause.Timeout(TimeoutPhase.FIRST_FRAME, 0), failure(silent, limits) { it.identify() })
        assertEquals(limits.firstReply.inWholeMilliseconds, currentTime)

        val started = currentTime
        val talking = FakeConsole().also { it.answer = { _, _ -> "" } }
        val logs = backgroundScope.launch {
            while (true) {
                talking.print(FakeConsole.LOGS.first())
                delay(1_000)
            }
        }
        assertIs<DisconnectCause.Timeout>(failure(talking, limits) { it.list() })
        assertTrue(currentTime - started <= limits.firstReply.inWholeMilliseconds + 1_000)
        logs.cancel()
    }

    @Test
    fun aTransferSlowerThanItsBoundIsGivenUp() = runTest {
        val limits = SerialLimits(attempts = 1)
        val console = FakeConsole()
        val file = console.files.first()
        console.answerTo("parquet get") { _, _ -> FakeConsole.transfer(file.name, ByteArray(100 * 256)).joinToString("") { "$it\n" } }
        console.answerInOrder(backgroundScope) { command, _, _ -> if (command != "parquet status") delay(10_000) }
        assertIs<WholeRead.Broken>(on(console, limits) { it.get(file.name) })
        assertTrue(currentTime <= limits.wholeFile(100 * 256).inWholeMilliseconds, "each line came in time but the file did not")
    }

    @Test
    fun oversizedRepliesAreRefused() = runTest {
        val hugeLine = FakeConsole()
        hugeLine.logBetween = { "z".repeat(300_000) + "\n" }
        assertEquals(2, on(hugeLine) { it.list() }.files.size)

        val hugeFile = FakeConsole()
        hugeFile.answerTo("parquet get") { command, _ -> "PARQUET DATA BEGIN name=${command.removePrefix("parquet get ")} bytes=4294967295\n" }
        assertIs<WholeRead.Refused>(on(hugeFile) { it.get("a.parquet") })

        val hugeList = FakeConsole()
        hugeList.answerTo("parquet list") { _, _ -> (1..11).joinToString("") { "PARQUET FILE name=a$it.parquet bytes=100\n" } }
        assertIs<DisconnectCause.FramingViolation>(failure(hugeList, SerialLimits(listedFiles = 10)) { it.list() })

        val longer = FakeConsole()
        val file = longer.files.first()
        val extra = FakeConsole.transfer(file.name, file.bytes)
        longer.answerTo("parquet get") { _, _ -> (extra.dropLast(1) + listOf("PARQUET DATA offset=${file.bytes.size} hex=00", extra.last())).joinToString("") { "$it\n" } }
        assertIs<WholeRead.Broken>(on(longer) { it.get(file.name) })
    }

    @Test
    fun theLargestFileOfTheBoardFits() = runTest {
        val console = FakeConsole(chunk = 4_096)
        val file = FakeConsole.BoardFile("big.parquet", FakeConsole.parquet(4, SerialLimits.MAX_FILE_BYTES.toInt()))
        console.files += file
        on(console) { client ->
            assertEquals(3, client.list().files.size)
            assertWhole(file, client.get(file.name))
        }
    }

    @Test
    fun aListingSaysWhatItCouldNotUse() = runTest {
        val console = FakeConsole()
        console.answerTo("parquet list") { command, _ ->
            "PARQUET FILE name=tiny.parquet bytes=11\nPARQUET FILE name=huge.parquet bytes=1048577\n" +
                "PARQUET FILE name=../up.parquet bytes=500\nPARQUET FILE name=cut.par\n" + console.reply(command)
        }
        val listing = on(console) { it.list() }
        assertEquals(listOf("tiny.parquet", "huge.parquet") + console.files.map { it.name }, listing.files.map { it.name })
        assertEquals(2, listing.damagedLines)
    }

    @Test
    fun aCancelledRunClosesThePort() = runTest {
        val console = FakeConsole().also { it.answer = { _, _ -> "" } }
        val asked = CompletableDeferred<Unit>()
        val run = launch {
            on(console) {
                asked.complete(Unit)
                it.list()
            }
        }
        asked.await()
        runCurrent()
        run.cancel()
        run.join()
        assertEquals(1, console.closes)
    }
}
