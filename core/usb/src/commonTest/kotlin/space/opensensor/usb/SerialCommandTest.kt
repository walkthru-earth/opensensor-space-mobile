package space.opensensor.usb

import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import space.opensensor.data.sync.WholeRead
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The app can only read over the cable. What it writes is checked as bytes on the port. */
class SerialCommandTest {
    private val forbidden = listOf("erase-archive", "factory-reset", "config-hex", "owner-pin", "wifi-profile")

    /** The whole set of lines the app may write. */
    private val readOnly = Regex("parquet (status|schema|list|get [0-9a-z._=/-]+\\.parquet)")

    private val hostile = forbidden.flatMap { word ->
        listOf(word, "$word.parquet", "thing=a/$word.parquet", "a.parquet\nparquet $word", "a.parquet\rparquet $word", "a.parquet parquet $word", "$word a.parquet")
    } + listOf("", "../a.parquet", "/a.parquet", "a.parquet\n", "A.parquet", "a.parquet\u0000", "a".repeat(500) + ".parquet")

    @Test
    fun everyCommandIsOneReadOnlyLine() {
        val commands = listOf(SerialCommand.Status, SerialCommand.Schema, SerialCommand.ListFiles, SerialCommand.Get("thing=a/data_1000.parquet"))
        // Exhaustive on purpose. A new command does not compile here until someone adds it to the list above.
        for (command in commands) {
            val expected = when (command) {
                SerialCommand.Status -> "parquet status\n"
                SerialCommand.Schema -> "parquet schema\n"
                SerialCommand.ListFiles -> "parquet list\n"
                is SerialCommand.Get -> "parquet get thing=a/data_1000.parquet\n"
            }
            assertEquals(expected, command.encode().decodeToString())
        }
    }

    @Test
    fun noFileNameCanCarryAnotherCommand() {
        for (name in hostile) {
            assertFalse(SerialCommand.isReadable(name), name)
            assertFailsWith<IllegalArgumentException> { SerialCommand.Get(name) }
        }
    }

    @Test
    fun aHostileBoardAndCallerCannotMakeTheClientWriteAnythingElse() = runTest {
        val console = FakeConsole()
        console.files += hostile.map { FakeConsole.BoardFile(it, FakeConsole.parquet(3, 64)) }
        SerialArchiveClient.use(console, time = testTimeSource) { client ->
            client.identify()
            val listing = client.list()
            for (file in listing.files) client.get(file.name)
            for (name in hostile) assertIs<WholeRead.Refused>(client.get(name))
        }

        assertTrue(console.commands.size > 4)
        assertTrue(console.written.endsWith("\n"))
        for (line in console.commands) assertTrue(readOnly.matches(line), line)
        for (word in forbidden) assertFalse(word in console.written, word)
    }
}
