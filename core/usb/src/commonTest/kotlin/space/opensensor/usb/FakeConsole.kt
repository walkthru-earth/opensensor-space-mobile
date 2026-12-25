package space.opensensor.usb

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import space.opensensor.data.protocol.ParquetVerify
import kotlin.random.Random
import kotlin.time.Duration

/**
 * A board's serial console. The replies copy the formats of `os_logger.cpp` and `os_logger_export.h`
 * in the firmware repository. It is a host fixture and says nothing about a real cable or board.
 */
class FakeConsole(
    val thing: String = THING,
    /** Bytes per chunk, so a line can be cut anywhere. */
    private val chunk: Int = 256,
) : SerialPort {
    class BoardFile(val name: String, val bytes: ByteArray)

    val files: MutableList<BoardFile> = mutableListOf(
        BoardFile("thing=$thing/year=2026/month=09/day=15/data_1000.parquet", parquet(1, 1_300)),
        BoardFile("thing=$thing/year=2026/month=09/day=15/data_1015.parquet", parquet(2, 700)),
    )

    /** Everything the app wrote. */
    var written: String = ""
        private set
    val commands: List<String> get() = written.split('\n').filter { it.isNotEmpty() }

    var settings: SerialSettings? = null
        private set
    var closes: Int = 0
        private set

    /** Printed before each line of a reply, as the other tasks of the board print at any time. */
    var logBetween: (Int) -> String = { "" }

    /** What a command prints instead of its normal reply. Null prints the normal reply. The number counts from 1 per command. */
    var answer: (command: String, time: Int) -> String? = { _, _ -> null }

    /** Commands but `parquet status`, which the client also sends to prove that an earlier one is done. */
    val asked: List<String> get() = commands.filter { it != "parquet status" }

    /** Sets [answer] for the commands that start with [prefix] alone. */
    fun answerTo(prefix: String, reply: (command: String, time: Int) -> String?) {
        answer = { command, time -> if (command.startsWith(prefix)) reply(command, time) else null }
    }

    var failOpen: Boolean = false
    var failWrite: Boolean = false

    /** The port calls that never return and ignore cancellation, such as "open" or "close". */
    var stuck: Set<String> = emptySet()

    /** How long [open] takes, whatever the caller does in the meantime. */
    var lateOpen: Duration = Duration.ZERO

    /** Raised by [read] after the cable is out. Null ends the stream quietly. */
    var readFault: Exception? = null

    private val output = Channel<ByteArray>(Channel.UNLIMITED)
    private var input = ""
    private val times = HashMap<String, Int>()
    private var queue: Channel<String>? = null

    /**
     * Answers from one task that takes the commands in order, as `storage_worker()` of the firmware does.
     * [pause] runs before each line, so an answer can arrive long after the client gave up on it.
     */
    fun answerInOrder(scope: CoroutineScope, pause: suspend (command: String, time: Int, line: Int) -> Unit) {
        val commands = Channel<String>(Channel.UNLIMITED).also { queue = it }
        scope.launch {
            for (command in commands) {
                val time = count(command)
                val lines = (answer(command, time) ?: reply(command)).split('\n').dropLast(1)
                for ((at, line) in lines.withIndex()) {
                    pause(command, time, at)
                    print("$line\n")
                }
            }
        }
    }

    private fun count(command: String): Int = ((times[command] ?: 0) + 1).also { times[command] = it }

    private suspend fun hang(call: String) {
        if (call in stuck) withContext(NonCancellable) { awaitCancellation() }
    }

    override suspend fun open(settings: SerialSettings) {
        hang("open")
        if (lateOpen > Duration.ZERO) withContext(NonCancellable) { delay(lateOpen) }
        if (failOpen) throw IllegalStateException(SECRET)
        this.settings = settings
    }

    override suspend fun read(): ByteArray? {
        hang("read")
        return output.receiveCatching().getOrNull() ?: readFault?.let { throw it }
    }

    override suspend fun write(bytes: ByteArray) {
        hang("write")
        if (failWrite) throw IllegalStateException(SECRET)
        written += bytes.decodeToString()
        input += bytes.decodeToString()
        while ('\n' in input) {
            val line = input.substringBefore('\n')
            input = input.substringAfter('\n')
            queue?.let {
                it.trySend(line)
                continue
            }
            val reply = answer(line, count(line)) ?: reply(line)
            print(if (UNPLUG in reply) reply.substringBefore(UNPLUG) else reply)
            if (UNPLUG in reply) unplug()
        }
    }

    override suspend fun close() {
        closes++
        output.close()
        hang("close")
    }

    fun print(text: String) {
        val bytes = text.encodeToByteArray()
        for (from in bytes.indices step chunk) output.trySend(bytes.copyOfRange(from, minOf(bytes.size, from + chunk)))
    }

    fun unplug() {
        output.close()
    }

    /** The reply the firmware gives to [command]. */
    fun reply(command: String): String {
        val lines = when {
            command == "parquet status" -> listOf(status())
            command == "parquet schema" -> SCHEMA
            command == "parquet list" -> files.map { "PARQUET FILE name=${it.name} bytes=${it.bytes.size}" } + LIST_TAIL
            command.startsWith("parquet get ") -> files.firstOrNull { it.name == command.removePrefix("parquet get ") }?.let { transfer(it.name, it.bytes) }
                ?: listOf("PARQUET ERROR operation=get reason=open")
            else -> listOf("PARQUET ERROR operation=command reason=unknown-command")
        }
        return lines.withIndex().joinToString("") { (at, line) -> logBetween(at) + line + "\r\n" }
    }

    fun status(): String = "PARQUET STATUS buffered=12 open_rows=300 open_groups=1 finalized=42 dropped=0 errors=0 queue_peak=3 " +
        "failed=no sd_state=mounted sd_free_kib=30000000 thing=$thing codec=zstd schema=$BOARD_SCHEMA config=${"c".repeat(64)} " +
        "deployment=roof thing=00000000-0000-0000-0000-000000000000 calibration=none"

    companion object {
        const val THING = "0f3a6c1e-5b7d-4e2a-9c48-1d2e3f405162"
        const val BOARD_SCHEMA = "air_v3"
        val DICTIONARY: String = "a".repeat(64)
        val TEMPLATE: String = "b".repeat(64)

        /** Stands for a PIN or a Wi-Fi password somewhere in the stream. */
        const val SECRET = "hunter2-secret"

        /** Ends a scripted reply by pulling the cable. */
        const val UNPLUG = "<unplug>"
        val LIST_TAIL = listOf("PARQUET PARTIAL retained=0 quarantine_files=0 quarantine_bytes=0 recovery=host-only", "PARQUET LIST END")
        val SCHEMA = listOf(
            "PARQUET SCHEMA BEGIN schema=$BOARD_SCHEMA columns=1 sha256=$DICTIONARY desc=$TEMPLATE desc_bytes=9000",
            "PARQUET FIELD name=pm25 type=1 procedure=p unit=u validity=v property=https://example.org/pm25",
            "PARQUET SCHEMA END",
        )
        const val BOOT = "PARQUET BEGIN schema=air_v3 columns=1 sample_s=5 max_rows=180 boot=b thing=$THING codec=zstd\r\n"

        /** Lines other tasks of the board print, one of them with a secret and one that names another failure. */
        val LOGS = listOf(
            "PARQUET ROW sequence=7 monotonic_us=35000000 jitter_us=12 buffered=1 dropped=0 state=buffered held=0\r\n",
            "I (12345) wifi: psk=$SECRET\r\n",
            "PARQUET ERROR operation=upload reason=http errno=5\r\n",
            "\r\n",
            "DIAG heap=120000 \u00b5\r\n",
        )

        fun transfer(name: String, bytes: ByteArray, crc32: Long = ParquetVerify.crc32(bytes)): List<String> = buildList {
            add("PARQUET DATA BEGIN name=$name bytes=${bytes.size}")
            for (from in bytes.indices step 256) add("PARQUET DATA offset=$from hex=${hex(bytes, from, minOf(bytes.size, from + 256))}")
            add("PARQUET DATA END name=$name bytes=${bytes.size} crc32=${crc32.toString(16).padStart(8, '0')}")
        }

        private fun hex(bytes: ByteArray, from: Int, to: Int): String = buildString {
            for (i in from until to) append((bytes[i].toInt() and 0xff).toString(16).padStart(2, '0'))
        }

        /** `PAR1`, seeded noise, `PAR1`, what [ParquetVerify] checks and nothing more. */
        fun parquet(seed: Int, size: Int): ByteArray {
            val bytes = Random(seed).nextBytes(size)
            ParquetVerify.MAGIC.copyInto(bytes, 0)
            ParquetVerify.MAGIC.copyInto(bytes, size - ParquetVerify.MAGIC.size)
            return bytes
        }
    }
}
