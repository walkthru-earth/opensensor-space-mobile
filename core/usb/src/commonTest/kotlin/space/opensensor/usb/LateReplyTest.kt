package space.opensensor.usb

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import space.opensensor.data.protocol.ProtocolError
import space.opensensor.data.sync.WholeRead
import space.opensensor.link.DisconnectCause
import space.opensensor.link.LinkClosedException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * Output of a command the client gave up on. The board answers in order and names no request, so the
 * client has to prove that an answer is new.
 */
class LateReplyTest {
    private suspend fun <T> TestScope.on(console: FakeConsole, limits: SerialLimits = SerialLimits(), block: suspend (SerialArchiveClient) -> T): T =
        SerialArchiveClient.use(console, limits, testTimeSource, block)

    private fun FakeConsole.names() = files.map { it.name }

    @Test
    fun theRestOfAListingThatWentQuietIsNotTheNextListing() = runTest {
        val console = FakeConsole()
        // The first listing stops for longer than the client waits, after its first file.
        console.answerInOrder(backgroundScope) { command, time, line -> if (command == "parquet list" && time == 1 && line == 1) delay(45.seconds) }
        on(console) { client -> assertEquals(console.names(), client.list().files.map { it.name }) }
        assertEquals(2, console.commands.count { it == "parquet list" })
    }

    @Test
    fun aListingLeftByAnEarlierSessionIsNotThisListing() = runTest {
        val console = FakeConsole()
        console.answerInOrder(backgroundScope) { _, _, line -> if (line == 0) delay(5.seconds) }
        backgroundScope.launch {
            delay(1.seconds)
            console.print("PARQUET FILE name=${console.names().last()} bytes=700\nPARQUET LIST END\n")
        }
        on(console) { client -> assertEquals(console.names(), client.list().files.map { it.name }) }
    }

    @Test
    fun aLateErrorOfOneFileDoesNotRefuseTheNext() = runTest {
        val console = FakeConsole()
        val good = console.files.first()
        // Both tries of the missing file are answered, the first after the client asked again.
        console.answerInOrder(backgroundScope) { command, time, _ -> if ("gone" in command) delay(if (time == 1) 35.seconds else 5.seconds) }
        on(console) { client ->
            client.list()
            assertEquals(ProtocolError.OPEN_FAILED, assertIs<WholeRead.Refused>(client.get("gone.parquet")).error)
            assertContentEquals(good.bytes, assertIs<WholeRead.Bytes>(client.get(good.name)).bytes)
        }
    }

    @Test
    fun theRestOfAFileThatStalledIsNotTheNextCopy() = runTest {
        val console = FakeConsole()
        val (first, second) = console.files
        console.answerInOrder(backgroundScope) { command, time, line -> if (command.endsWith(first.name) && time == 1 && line == 2) delay(45.seconds) }
        on(console) { client ->
            assertContentEquals(first.bytes, assertIs<WholeRead.Bytes>(client.get(first.name)).bytes)
            assertContentEquals(second.bytes, assertIs<WholeRead.Bytes>(client.get(second.name)).bytes)
        }
        assertEquals(2, console.commands.count { it.endsWith(first.name) })
    }

    @Test
    fun aFailedListingOfAnotherLinkIsNotOurs() = runTest {
        val console = FakeConsole()
        // The firmware prints the same line when a Bluetooth or Wi-Fi listing fails on the card.
        console.answer = { command, time -> if (command == "parquet list" && time == 1) "PARQUET ERROR operation=list errno=5\n" + console.reply(command) else null }
        console.answerInOrder(backgroundScope) { _, _, _ -> delay(0.1.seconds) }
        on(console) { client -> assertEquals(console.names(), client.list().files.map { it.name }) }
    }

    @Test
    fun aLongListingThatKeepsComingIsReadToItsEnd() = runTest {
        val console = FakeConsole()
        console.files.clear()
        repeat(3_000) { console.files += FakeConsole.BoardFile("data_$it.parquet", ByteArray(100)) }
        val limits = SerialLimits(listing = 10.seconds)
        console.answerInOrder(backgroundScope) { command, _, _ -> if (command == "parquet list") delay(0.02.seconds) }
        on(console, limits) { client -> assertEquals(3_000, client.list().files.size) }
        assertTrue(currentTime > 50_000, "it took longer than the base wait")
    }

    @Test
    fun aListingThatOnlyTricklesEnds() = runTest {
        val console = FakeConsole()
        console.files.clear()
        repeat(1_000) { console.files += FakeConsole.BoardFile("data_$it.parquet", ByteArray(100)) }
        val limits = SerialLimits(listing = 60.seconds, attempts = 1)
        console.answerInOrder(backgroundScope) { command, _, _ -> if (command == "parquet list") delay(15.seconds) }
        val thrown = assertFailsWith<LinkClosedException> { on(console, limits) { it.list() } }
        assertIs<DisconnectCause.Timeout>(thrown.disconnectCause)
        assertTrue(currentTime < 90_000)
    }

    @Test
    fun aPortThatIgnoresCancellationCannotHoldTheClient() = runTest(timeout = 20.seconds) {
        for (call in listOf("open", "read", "write", "close")) {
            val started = currentTime
            val console = FakeConsole().also { it.stuck = setOf(call) }
            val limits = SerialLimits(attempts = 1)
            if (call == "close") {
                on(console, limits) { it.identify() }
            } else {
                assertFailsWith<LinkClosedException>(call) { on(console, limits) { it.identify() } }
            }
            assertEquals(1, console.closes, call)
            assertTrue(currentTime - started <= 40_000, call)
        }
    }

    @Test
    fun aPortThatOpensTooLateIsClosedAgain() = runTest {
        val console = FakeConsole().also { it.lateOpen = 15.seconds }
        assertFailsWith<LinkClosedException> { on(console) { it.identify() } }
        assertEquals(1, console.closes)
        delay(10.seconds)
        assertEquals(2, console.closes, "the port that opened after all is not left open")
    }

    @Test
    fun aFirstCommandTheBoardNeverSawCostsOneWait() = runTest {
        val console = FakeConsole()
        console.answerTo("parquet status") { _, time -> if (time == 1) "" else null }
        on(console) { client ->
            assertEquals(FakeConsole.THING, client.identify().thing)
            assertEquals(console.names(), client.list().files.map { it.name })
        }
        assertEquals(2, console.commands.count { it == "parquet status" })
    }

    /** Three files, so the rest of a listing is still a plausible one. */
    private fun threeFiles() = FakeConsole().also { it.files += FakeConsole.BoardFile("data_1030.parquet", FakeConsole.parquet(7, 500)) }

    @Test
    fun aLateStatusAnswerDuringAListingIsNoProof() = runTest {
        val console = threeFiles()
        console.answerInOrder(backgroundScope) { command, time, line ->
            when {
                // The first answer comes after the client asked again, the second while the listing runs.
                command == "parquet status" && time == 1 -> delay(35.seconds)
                command == "parquet list" && time == 1 && line == 1 -> delay(45.seconds)
            }
        }
        on(console) { client -> assertEquals(console.names(), client.list().files.map { it.name }) }
        assertEquals(2, console.commands.count { it == "parquet list" })
    }

    @Test
    fun aLateStatusAnswerBeforeAGetIsNoProofForIt() = runTest {
        val console = FakeConsole()
        val good = console.files.first()
        console.answerInOrder(backgroundScope) { command, time, _ ->
            when {
                command == "parquet status" && time <= 2 -> delay(35.seconds)
                "gone" in command -> delay(5.seconds)
            }
        }
        on(console) { client ->
            assertEquals(ProtocolError.OPEN_FAILED, assertIs<WholeRead.Refused>(client.get("gone.parquet")).error)
            assertContentEquals(good.bytes, assertIs<WholeRead.Bytes>(client.get(good.name)).bytes)
        }
    }

    @Test
    fun aLostStatusAnswerDoesNotEndTheRunOfAHealthyBoard() = runTest {
        // Lost before the listing was asked, and lost after it.
        for (lost in listOf(setOf(1), setOf(2), setOf(1, 4))) {
            val console = threeFiles()
            console.answer = { command, time -> if (command == "parquet status" && time in lost) "" else null }
            console.answerInOrder(backgroundScope) { command, time, line -> if (command == "parquet list" && time == 1 && line == 1) delay(45.seconds) }
            on(console, SerialLimits(attempts = 4)) { client -> assertEquals(console.names(), client.list().files.map { it.name }, "lost $lost") }
        }
    }

    @Test
    fun aRestartInTheMiddleOfAListingIsNotItsEnd() = runTest {
        for (runsAgain in listOf(false, true)) {
            val console = threeFiles()
            console.answer = { command, time ->
                when {
                    // An answer lost before the listing was asked.
                    command == "parquet status" && time == 1 -> ""
                    // The board starts again. A command it had not read yet runs after that.
                    command == "parquet list" && time == 1 ->
                        console.reply(command).substringBefore("\n") + "\n" + FakeConsole.BOOT + if (runsAgain) console.reply(command) else ""
                    else -> null
                }
            }
            console.answerInOrder(backgroundScope) { command, _, _ -> if (command == "parquet list") delay(2.seconds) }
            on(console) { client -> assertEquals(console.names(), client.list().files.map { it.name }) }
        }
    }

    @Test
    fun aRefusedLineProvesNothingAboutTheOnesBefore() = runTest {
        val console = FakeConsole()
        val good = console.files.first()
        // The refusal of the first get comes while the client waits for a status, and the answer to the
        // status after that comes while the second get runs.
        console.answerTo("parquet get gone") { _, time -> if (time == 1) "PARQUET ERROR operation=command reason=unknown-command\n" else null }
        console.answerInOrder(backgroundScope) { command, time, _ ->
            when {
                command == "parquet status" && time == 3 -> delay(35.seconds)
                "gone" in command -> delay(if (time == 1) 35.seconds else 5.seconds)
            }
        }
        on(console, SerialLimits(attempts = 6)) { client ->
            assertEquals(ProtocolError.OPEN_FAILED, assertIs<WholeRead.Refused>(client.get("gone.parquet")).error)
            assertContentEquals(good.bytes, assertIs<WholeRead.Bytes>(client.get(good.name)).bytes)
        }
    }

    @Test
    fun aBoardThatNeverProvesTheEndTimesOutInsteadOfClaimingAListing() = runTest {
        val console = threeFiles()
        console.answer = { command, time -> if (command == "parquet status" && time > 1) "" else null }
        console.answerInOrder(backgroundScope) { command, time, line -> if (command == "parquet list" && time == 1 && line == 1) delay(45.seconds) }
        val thrown = assertFailsWith<LinkClosedException> { on(console) { it.list() } }
        assertIs<DisconnectCause.Timeout>(thrown.disconnectCause)
    }
}
