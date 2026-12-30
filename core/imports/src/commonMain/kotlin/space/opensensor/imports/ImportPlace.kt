package space.opensensor.imports

import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import space.opensensor.archive.ArchiveKey
import space.opensensor.archive.ArchiveLayout
import space.opensensor.archive.HivePartition
import space.opensensor.data.history.AppDay
import space.opensensor.data.history.FooterFormat
import space.opensensor.data.history.FooterOrigin
import space.opensensor.data.history.OpenSensorFooter
import space.opensensor.data.history.UtcColumns
import space.opensensor.data.history.parquet.ColumnValues
import space.opensensor.data.history.parquet.ParquetFile
import space.opensensor.model.DataFileName
import kotlin.time.Instant

/** Where a file goes in the archive, or why it goes nowhere. */
internal sealed interface Place {
    data class At(val key: ArchiveKey) : Place
    data class Nowhere(val reason: NotAddedReason) : Place
}

/**
 * Finds the sensor and the archive name of a file. A path the phone or the board wrote says it whole. A
 * single file has only its name left, `data_1300.parquet` or the longer one a share of several files
 * gives it, and a browser may have added a number. So the file itself says the sensor (its footer) and
 * the day (its first row), and the name must agree with both. Nothing here is guessed.
 */
internal object ImportPlace {
    /** What the operating system adds to a folder or a zip. Nobody chose these, so nothing is said about them. */
    fun isSystemFile(path: String): Boolean {
        val name = path.substringAfterLast('/')
        return path.startsWith("__MACOSX/") || "/__MACOSX/" in path || name.startsWith("._") || name == ".DS_Store" || name == "Thumbs.db" || name == "desktop.ini"
    }

    /** Whether [path] is a derived file of the phone's daily export, `derived/v1/<thing>/…`. */
    fun isDaily(path: String): Boolean = path.startsWith("${ArchiveLayout.DERIVED}/") || "/${ArchiveLayout.DERIVED}/" in path

    /**
     * The place a [path] states, `<thing>/<archive name>` as the phone's zip has it, or a path of the
     * microSD card, which starts at `thing=…`. Folders above it do not matter. Null when it states none, or
     * when its name has the number of a second copy, `data_1300-1.parquet`, so [ofSingle] has to look at it.
     */
    fun ofPath(path: String): Place? {
        val hive = hiveName(path)
        val key = if (hive != null) {
            when (val partition = HivePartition.of(hive)) {
                is HivePartition.Dated -> partition.thing
                is HivePartition.Unsynced -> partition.thing
                else -> null
            }?.let { keyOf(it, hive) }
        } else {
            // Without `thing=` only the phone's own folder says the sensor, the one above `benchmarks/` or `legacy-parquet/`.
            WITHOUT_THING.matchEntire(path)?.destructured?.let { (thing, name) -> keyOf(thing, name) }
        } ?: return null
        if (hive != null && isNumberedCopy(hive)) return null
        return if (DataFileName.isIgnored(key.name)) Place.Nowhere(NotAddedReason.OLD_NAME) else Place.At(key)
    }

    /** The place of the single file [name] by what [file] holds. */
    fun ofSingle(name: String, file: ParquetFile): Place {
        val owner = when (val origin = origin(file)) {
            is Origin.Sensor -> origin.thing
            is Origin.None -> return Place.Nowhere(origin.reason)
        }
        // A folder that still has its path names the file. The file only has to agree.
        val stated = ofPath(name)
        if (stated is Place.Nowhere) return stated
        if (stated is Place.At) return disagreement(stated.key, file)?.let(Place::Nowhere) ?: stated

        val (day, slot) = firstSlot(file) ?: return Place.Nowhere(NotAddedReason.NO_TIME)
        // A number after the name leaves its folder true, so that still has to be the folder of the rows.
        hiveName(name)?.substringBeforeLast('/')?.plus('/')?.let { stands ->
            if (!stands.startsWith("$THING$owner/")) return Place.Nowhere(NotAddedReason.OTHER_SENSOR)
            if (stands != "$THING$owner/" && stands != folder(owner, day)) return Place.Nowhere(NotAddedReason.OTHER_TIME)
        }
        val match = SINGLE.matchEntire(baseOf(name)) ?: return Place.Nowhere(if (DataFileName.isIgnored(name)) NotAddedReason.OLD_NAME else NotAddedReason.NAME_UNKNOWN)
        val (prefix, stem) = match.destructured
        if (!explains(prefix, owner, day)) {
            val dated = DATED_PREFIX.matchEntire(prefix) ?: return Place.Nowhere(NotAddedReason.NAME_UNKNOWN)
            return Place.Nowhere(if (explains(prefix, owner, dated.groupValues[1])) NotAddedReason.OTHER_TIME else NotAddedReason.OTHER_SENSOR)
        }
        if (!stem.startsWith("data_$slot")) return Place.Nowhere(NotAddedReason.OTHER_TIME)
        val key = keyOf(owner, "${folder(owner, day)}$stem.parquet")
        return if (key == null) Place.Nowhere(NotAddedReason.NO_SENSOR) else Place.At(key)
    }

    /**
     * Why [file] must not go to [key], or null when its footer names that sensor and, under a dated folder, its first
     * row lies in the day and the slot of the name. So a date that does not exist is refused as well.
     */
    fun disagreement(key: ArchiveKey, file: ParquetFile): NotAddedReason? {
        when (val origin = origin(file)) {
            is Origin.None -> return origin.reason
            is Origin.Sensor -> if (origin.thing != key.thing) return NotAddedReason.OTHER_SENSOR
        }
        if (HivePartition.of(key.name) !is HivePartition.Dated) return null
        val (day, slot) = firstSlot(file) ?: return NotAddedReason.NO_TIME
        return NotAddedReason.OTHER_TIME.takeIf { !key.name.startsWith("${folder(key.thing, day)}data_$slot") }
    }

    /** The folder of a [day] as every board writes it, `month=03` and never `month=3`. */
    private fun folder(thing: String, day: String): String {
        val (year, month, date) = day.split('-')
        return "thing=$thing/year=$year/month=$month/day=$date/"
    }

    /** The UTC day and the slot, `HHMM`, of the first row of [file], or null when it has no time. */
    private fun firstSlot(file: ParquetFile): Pair<String, String>? {
        val first = firstRowNs(file) ?: return null
        val t = Instant.fromEpochSeconds(first.floorDiv(NS_PER_S), first.mod(NS_PER_S)).toLocalDateTime(TimeZone.UTC)
        val day = "${pad(t.year, 4)}-${pad(t.month.ordinal + 1)}-${pad(t.day)}"
        return day to pad(t.hour) + pad(t.minute / SLOT_MINUTES * SLOT_MINUTES)
    }

    private sealed interface Origin {
        data class Sensor(val thing: String) : Origin
        data class None(val reason: NotAddedReason) : Origin
    }

    private fun origin(file: ParquetFile): Origin {
        val metadata = file.metadata.keyValueMetadata
        if (OpenSensorFooter.formatOf(metadata) == FooterFormat.OLDER) return Origin.None(NotAddedReason.OLD_NAME)
        FooterOrigin.of(metadata).thingId?.let { return Origin.Sensor(it) }
        return Origin.None(if (AppDay.KEY in metadata) NotAddedReason.DAILY_EXPORT else NotAddedReason.NO_SENSOR)
    }

    /**
     * The time of the first row. The board names a file after it (`os_logger.cpp` of the firmware), and
     * never lets a file cross a slot, so the smallest time would do as well only while the clock never steps.
     */
    private fun firstRowNs(file: ParquetFile): Long? {
        val leaf = UtcColumns.eventLeaf(file.metadata) ?: return null
        val group = file.metadata.rowGroups.indexOfFirst { it.numRows > 0 }
        if (group < 0) return null
        val times: ColumnValues.Int64 = UtcColumns.toNs(file.readColumn(leaf, group), UtcColumns.nanosPerUnit(leaf))
        return if (times.isNull(0)) null else times.values[0]
    }

    /** Whether [prefix] is one that `ArchiveExport.stageCopies` puts before a name of [thing] on [day], with or without its count. */
    private fun explains(prefix: String, thing: String, day: String): Boolean {
        val known = setOf("", "$thing-", "$thing-$day-")
        return prefix in known || COUNT.find(prefix)?.let { prefix.substring(it.value.length) in known } == true
    }

    private fun hiveName(path: String): String? {
        val at = if (path.startsWith(THING)) 0 else path.indexOf("/$THING").takeIf { it >= 0 }?.plus(1) ?: return null
        return path.substring(at)
    }

    private fun keyOf(thing: String, name: String): ArchiveKey? =
        if (ArchiveLayout.isSafeThing(thing) && ArchiveLayout.isArchiveName(name)) ArchiveKey(thing, name) else null

    /** Whether the name of [path] is a slot name with the number of a second copy behind it and nothing before it. */
    private fun isNumberedCopy(path: String): Boolean = DataFileName.isIgnored(path) && SINGLE.matchEntire(baseOf(path))?.groupValues?.get(1) == ""

    private fun baseOf(path: String): String = path.substringAfterLast('/')

    private fun pad(value: Int, width: Int = 2): String = value.toString().padStart(width, '0')

    private const val THING = "thing="
    private val WITHOUT_THING = Regex("^(?:.*/)?([^/]+)/((?:benchmarks|legacy-parquet)/.+)$")
    private const val NS_PER_S = 1_000_000_000L
    private const val SLOT_MINUTES = 15

    /**
     * A slot name after any prefix. The last group is the number a browser or a file manager adds to a second
     * copy, ` (1)`, `(1)`, `-1` or ` 2`. It never starts with `_`, so it is never taken for a further file of the slot.
     */
    private val SINGLE = Regex("""^(.*?)(data_(?:[01][0-9]|2[0-3])(?:00|15|30|45)(?:_(?:0[2-9]|[1-9][0-9]))?)(?: ?\([1-9][0-9]{0,2}\)|[- ][1-9][0-9]{0,2})?\.parquet$""")

    /** The count `stageCopies` puts first when a name comes back a second time, `1-`. */
    private val COUNT = Regex("^[1-9][0-9]*-")
    private val DATED_PREFIX = Regex("""^.+-(\d{4}-\d{2}-\d{2})-$""")
}
