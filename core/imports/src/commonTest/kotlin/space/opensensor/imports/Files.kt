package space.opensensor.imports

import space.opensensor.archive.ArchiveKey
import space.opensensor.archive.ExportRun
import space.opensensor.archive.ExportSink
import space.opensensor.archive.ExportSpace
import space.opensensor.data.history.FooterOrigin
import space.opensensor.data.history.parquet.ColumnValues
import space.opensensor.data.history.parquet.ParquetFile
import space.opensensor.data.history.parquet.ParquetLogicalType
import space.opensensor.data.history.parquet.ParquetSink
import space.opensensor.data.history.parquet.ParquetType
import space.opensensor.data.history.parquet.ParquetWriter
import kotlin.time.Instant

/** Bytes of a file below the golden folder of `:core:stac`, as a board wrote them. */
expect fun goldenFile(path: String): ByteArray

/** The three golden recordings, one of each board, by the name the board gave them. */
val GOLDEN = listOf("m5stack-cores3" to "data_1300", "elecrow-crowpanel-epaper-42" to "data_0900", "waveshare-esp32-s3-sim7670g" to "data_0815")

fun golden(at: Int = 0): ByteArray = GOLDEN[at].let { (board, name) -> goldenFile("$board/$name.parquet") }

fun thingOf(bytes: ByteArray): String = checkNotNull(ParquetFile.wrap(bytes).use { FooterOrigin.of(it.metadata.keyValueMetadata).thingId })

const val THING = "53315f5f-cb85-4d8d-b623-d56266084189"
const val OTHER = "os-6b40"

fun hive(thing: String, day: String, name: String): String =
    day.split('-').let { (y, m, d) -> "thing=$thing/year=$y/month=$m/day=$d/$name" }

/** A small recording. [times] are the event times of its rows, null where a row has none. */
fun recording(
    vararg times: String?,
    thing: String? = THING,
    footer: Map<String, String> = thing?.let { mapOf("opensensor" to """{"thing":{"id":"$it"},"file":{"purpose":"telemetry"}}""") }.orEmpty(),
    firstSequence: Long = 1,
): ByteArray {
    val out = Memory()
    val columns = listOf(
        ParquetWriter.Column("sequence", ParquetType.INT64),
        ParquetWriter.Column("event_time_utc_us", ParquetType.INT64, timestampUtc = ParquetLogicalType.TimeUnit.MICROS),
    )
    ParquetWriter(out, columns, keyValueMetadata = footer).apply {
        begin()
        rowGroup(
            listOf(
                ColumnValues.Int64(LongArray(times.size) { firstSequence + it }, null),
                ColumnValues.Int64(
                    LongArray(times.size) { i -> times[i]?.let { Instant.parse(it).toEpochMilliseconds() * 1000 } ?: 0 },
                    BooleanArray(times.size) { times[it] != null },
                ),
            ),
        )
        finish()
    }
    return out.bytes()
}

class Memory :
    ParquetSink,
    ExportSink {
    private val parts = ArrayList<ByteArray>()

    override fun write(bytes: ByteArray) {
        parts += bytes.copyOf()
    }

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        parts += bytes.copyOfRange(offset, offset + length)
    }

    override fun close() = Unit

    fun bytes(): ByteArray {
        val all = ByteArray(parts.sumOf { it.size })
        var at = 0
        for (part in parts) {
            part.copyInto(all, at)
            at += part.size
        }
        return all
    }
}

/** Export copies in memory, so a test imports the very names a share gives. */
class MemorySpace :
    ExportSpace,
    ExportRun {
    val files = LinkedHashMap<String, Memory>()
    override fun newRun(): ExportRun = this
    override fun path(name: String): String = name
    override fun create(name: String): ExportSink = Memory().also { files[name] = it }
    override fun release() = Unit
    override fun delete() = files.clear()
}

/** A chosen file in memory. It counts the most bytes one read asked for. */
class Chosen(override val name: String, var bytes: ByteArray) : ImportSource {
    override val size: Long = bytes.size.toLong()
    var fail: Exception? = null
    var reads = 0
    var largestRead = 0

    override suspend fun read(offset: Long, length: Int): ByteArray {
        fail?.let { throw it }
        reads++
        largestRead = maxOf(largestRead, length)
        return bytes.copyOfRange(offset.toInt(), minOf(bytes.size, offset.toInt() + length))
    }
}

fun key(thing: String, day: String, name: String) = ArchiveKey(thing, hive(thing, day, name))
