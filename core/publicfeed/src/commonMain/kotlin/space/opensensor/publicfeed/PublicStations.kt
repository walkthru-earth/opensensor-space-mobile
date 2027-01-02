package space.opensensor.publicfeed

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import space.opensensor.model.H3Cell
import space.opensensor.net.BlockCache
import space.opensensor.net.BodyLimit
import space.opensensor.net.HttpRangeEngine
import space.opensensor.net.HttpRangeException
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/** One public station of the OpenSensor.Space network that is set to Fixed. */
data class PublicStation(
    /** The Thing UUID, in lowercase. The phone compares it with its own sensors and never sends it. */
    val id: String,
    /** The name of its owner, null until a maintainer accepted the entry. The app then shows a neutral one. */
    val name: String?,
    /** The H3 cell it stands in, always at [H3Cell.RESOLUTION]. The file has no finer place. */
    val cell: Long,
    val placement: StationPlacement,
    /** The end of the last file it sent. */
    val seen: Instant,
    /** Its last value, null when the newest file has none that passed the checks. */
    val last: StationValue?,
)

/** Where its owner says that a station stands. A file that does not say it, or says another word, gives [UNKNOWN]. */
enum class StationPlacement { INDOOR, OUTDOOR, UNKNOWN }

/** The mean of the main reading [column] over one file, from [from] to [to]. */
data class StationValue(val column: String, val value: Double, val from: Instant, val to: Instant)

/** One `stations.json`. [generated] is when the registry made it, so every age is told against that list. */
data class StationList(val generated: Instant, val stations: List<PublicStation>)

/**
 * The answer of [PublicStations.read]. With [current] true the store was asked and [list] is what it has, null
 * when it has no list. With [current] false the read failed and [list] is the last good copy, null when none is kept.
 */
data class StationsSnapshot(val list: StationList?, val current: Boolean)

/**
 * Reads the list of public stations, one small JSON file that the registry writes once a day to the public
 * store (docs/devices-and-discovery.md). One anonymous GET for all stations, never one for each.
 *
 * - The answer stands for [TTL_MS]. Then the file is asked for with the ETag of the last good copy, so an
 *   unchanged file is not loaded again.
 * - The last good copy is kept in memory and in [blocks]. It answers when the network fails, and when the file is
 *   larger than [MAX_BYTES], is broken, is from the future, or has another version or license. A failed network is
 *   tried again after [RETRY_MS].
 * - A store without the file (404) has no public station, so the kept copy is removed. Any other answer, a 403 too, is a failed read.
 * - A line that is not right is left out alone. A file with no line that is right counts as broken.
 *
 * [read] throws for cancellation only, so the other feed on the map never fails with it. Nothing builds one yet.
 */
class PublicStations(
    private val engine: HttpRangeEngine,
    private val url: String = DEFAULT_URL,
    private val clock: Clock = Clock.System,
    private val blocks: BlockCache? = null,
) {
    private val mutex = Mutex()
    private var answer: StationsSnapshot? = null
    private var standsFrom = 0L
    private var standsFor = 0L

    /** The last good copy. [blocks] is asked for one only once, at the first read. */
    private var kept: Kept? = null
    private var looked = false

    suspend fun read(): StationsSnapshot = mutex.withLock {
        val now = clock.now().toEpochMilliseconds()
        answer?.let { if (now - standsFrom in 0 until standsFor) return@withLock it }
        if (!looked) {
            kept = blocks?.get(NAME)?.let(::keptOf)
            looked = true
        }
        val (snapshot, ttl) = try {
            load() to TTL_MS
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // A file that cannot be used stays so until the registry writes the next one.
            StationsSnapshot(kept?.list, current = false) to if (e is Unusable || (e as? HttpRangeException)?.status == OK) TTL_MS else RETRY_MS
        }
        standsFrom = now
        standsFor = ttl
        snapshot.also { answer = it }
    }

    private suspend fun load(): StationsSnapshot {
        val response = engine.get(url, range = null, ifRange = null, ifNoneMatch = kept?.etag, limit = BodyLimit(MAX_BYTES, MAX_BYTES))
        when (response.status) {
            OK -> {
                val body = response.body.decodeToString()
                val list = withContext(Dispatchers.Default) { parse(body) }
                // Its stations would look new for years, and it would take the place of the last good copy.
                if (list.generated > clock.now() + WRONG_CLOCK) throw Unusable("from the future")
                kept = Kept(response.etag, list)
                blocks?.put(NAME, FeedJson.json.encodeToString(Stored(response.etag, body)).encodeToByteArray())
            }

            NOT_MODIFIED -> if (kept == null) throw HttpRangeException(response.status, url)

            MISSING -> {
                kept = null
                blocks?.remove(NAME)
            }

            else -> throw HttpRangeException(response.status, url)
        }
        return StationsSnapshot(kept?.list, current = true)
    }

    private class Kept(val etag: String?, val list: StationList)

    @Serializable
    private data class Stored(val etag: String?, val body: String)

    /** The file as the registry writes it. Each line is decoded on its own. */
    @Serializable
    private data class Document(val version: Int, val generated: String, val license: String, val stations: List<JsonElement>)

    @Serializable
    private data class Line(
        val id: String,
        val name: String? = null,
        val entry: Boolean = false,
        val cell: String,
        /** Of any type, so that no form of it can cost the line. */
        val placement: JsonElement? = null,
        val seen: String,
        val column: String? = null,
        val value: Double? = null,
        val from: String? = null,
        val to: String? = null,
    )

    private class Unusable(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

    companion object {
        /** Beside the `catalog.json` of the network, in the public store. */
        const val DEFAULT_URL: String = "https://data.source.coop/walkthru-earth/opensensor-space/stations.json"

        /** About 4,400 stations. The store does not compress the file, so a longer list needs another form. */
        const val MAX_BYTES: Long = 1024L * 1024

        /** The registry writes the file once a day. */
        const val TTL_MS: Long = 60 * 60 * 1000L

        /** How long the kept copy answers after a failed read before the network is tried again. */
        const val RETRY_MS: Long = 30 * 1000L

        private const val VERSION = 1
        private const val LICENSE = "CC-BY-4.0"
        private const val NAME = "stations"
        private const val MAX_NAME = 200
        private const val OK = 200
        private const val NOT_MODIFIED = 304

        private const val MISSING = 404

        private val UUID = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")

        /** The registry reads the stations while it runs, and the clocks of two machines differ a little. */
        private val SKEW = 1.hours

        /** How far the clock of a phone may be behind. */
        private val WRONG_CLOCK = 1.days

        /** Characters that turn the direction of the text around a name. */
        private val TURNS = ('\u202A'..'\u202E') + ('\u2066'..'\u2069')
        private val SPACES = Regex(" +")

        /** Characters that draw nothing on their own: soft hyphen, joiners, marks, fillers and variation selectors. */
        private val UNSEEN = setOf('\u00AD', '\u034F', '\u061C', '\u115F', '\u1160', '\u3164', '\uFEFF', '\uFFA0') +
            ('\u180B'..'\u180F') + ('\u200B'..'\u200F') + ('\u2060'..'\u206F') + ('\uFE00'..'\uFE0F')

        private fun keptOf(bytes: ByteArray): Kept? = runCatching {
            FeedJson.json.decodeFromString<Stored>(bytes.decodeToString()).let { Kept(it.etag, parse(it.body)) }
        }.getOrNull()

        /** The list in [text], or [Unusable]. */
        private fun parse(text: String): StationList {
            val (document, generated) = try {
                FeedJson.json.decodeFromString<Document>(text).let { it to Instant.parse(it.generated) }
            } catch (e: IllegalArgumentException) {
                throw Unusable("not a list of stations", e)
            }
            if (document.version != VERSION) throw Unusable("version ${document.version}")
            // The app says the license in its own words, so a list under another one is not shown.
            if (document.license != LICENSE) throw Unusable("another license")
            val stations = document.stations.mapNotNull { stationOf(it, generated + SKEW) }.distinctBy { it.id }
            if (stations.isEmpty() && document.stations.isNotEmpty()) throw Unusable("no line is right")
            return StationList(generated, stations)
        }

        /** The station in [line], null when its ID, its cell or its last file is not right or is later than [latest]. */
        private fun stationOf(line: JsonElement, latest: Instant): PublicStation? = runCatching {
            val given = FeedJson.json.decodeFromJsonElement<Line>(line)
            PublicStation(
                id = given.id.lowercase().also { require(UUID.matches(it)) },
                name = if (given.entry) given.name?.let(::nameOf) else null,
                cell = requireNotNull(H3Cell.parseHex(given.cell, H3Cell.RESOLUTION)),
                placement = placementOf(given.placement),
                seen = Instant.parse(given.seen).also { require(it <= latest) },
                last = valueOf(given, latest),
            )
        }.getOrNull()

        private fun placementOf(given: JsonElement?): StationPlacement = when ((given as? JsonPrimitive)?.contentOrNull) {
            "indoor" -> StationPlacement.INDOOR
            "outdoor" -> StationPlacement.OUTDOOR
            else -> StationPlacement.UNKNOWN
        }

        /** A value without its column or its time is not shown, since nobody could say what or when it was. */
        private fun valueOf(line: Line, latest: Instant): StationValue? {
            val column = line.column?.takeIf { it.isNotBlank() } ?: return null
            val value = line.value?.takeIf { it.isFinite() } ?: return null
            val from = line.from?.let(Instant::parseOrNull) ?: return null
            val to = line.to?.let(Instant::parseOrNull) ?: return null
            return if (from < to && to <= latest) StationValue(column, value, from, to) else null
        }

        /**
         * [text] on one line, as the registry cleans it. The characters that reach past it go. Marks and joiners inside
         * it stay, since Arabic and emoji need them. Null when a reader would see nothing.
         */
        private fun nameOf(text: String): String? {
            val line = text.filterNot { it in TURNS }.map { if (it.isWhitespace() || it.isISOControl()) ' ' else it }.joinToString("").replace(SPACES, " ").trim()
            if (line.all { it == ' ' || it in UNSEEN }) return null
            val cut = line.take(MAX_NAME)
            // Never half of an emoji.
            return if (cut.last().isHighSurrogate()) cut.dropLast(1) else cut
        }
    }
}
