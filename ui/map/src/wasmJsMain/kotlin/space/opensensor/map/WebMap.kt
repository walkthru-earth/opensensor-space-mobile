package space.opensensor.map

import kotlinx.coroutines.CancellationException
import org.maplibre.compose.location.LocationPuckPlugin
import org.maplibre.compose.map.DefaultMapRuntime
import org.maplibre.compose.network.MapResourceError
import org.maplibre.compose.network.MapResourceLoad
import org.maplibre.compose.network.MapResourceProvider
import space.opensensor.net.BodyLimit
import space.opensensor.net.FetchRangeEngine
import space.opensensor.net.HttpRangeEngine
import space.opensensor.net.HttpRangeException

/**
 * Sets up the map engine of the web app, as `MapCache.configure` does on the phones. Call it once at
 * the start, before the first map. It gives the engine the plugin [NearMeLayer] draws with and reads the
 * basemap through [basemapTiles].
 */
fun configureWebMap() {
    DefaultMapRuntime.configure {
        plugins += LocationPuckPlugin
        resourceProvider = basemapTiles(FetchRangeEngine())
    }
}

/** Every tile of the basemap is a range of this one file, the address in the bundled styles. */
internal const val BASEMAP_ARCHIVE = "https://data.source.coop/protomaps/openstreetmap/v4.pmtiles"

/** The archive is over 100 GB, so a server that ignores the range must not send it all. */
private const val MAX_RANGE_BYTES = 16L * 1024 * 1024

/**
 * Reads the ranges of [BASEMAP_ARCHIVE] with [engine], which leaves the browser's HTTP cache out
 * ([FetchRangeEngine]). Chrome lets one request at a time use a cache entry, and all tiles share one
 * address, so with the cache they wait for each other. The sprites and glyphs of the style go through
 * the map engine and the cache as usual.
 */
internal fun basemapTiles(engine: HttpRangeEngine): MapResourceProvider = MapResourceProvider(
    accepts = { it.url == BASEMAP_ARCHIVE },
    load = { engine.loadRange(it.url, it.range) },
)

/** The bytes of [range] of [url], or why there are none. Only an answer to that range counts. */
internal suspend fun HttpRangeEngine.loadRange(url: String, range: LongRange?): MapResourceLoad {
    val length = range?.let { it.last - it.first + 1 } ?: 0
    if (range == null || length !in 1..MAX_RANGE_BYTES) return MapResourceLoad.Failed(MapResourceError.Other, "no usable range")
    return try {
        val answer = get(url, "bytes=${range.first}-${range.last}", ifRange = null, ifNoneMatch = null, limit = BodyLimit(length, whole = 0))
        if (answer.status == 206) MapResourceLoad.Bytes(answer.body, etag = answer.etag) else failed(answer.status)
    } catch (e: CancellationException) {
        throw e
    } catch (e: HttpRangeException) {
        failed(e.status)
    } catch (_: Exception) {
        MapResourceLoad.Failed(MapResourceError.Connection, "no answer")
    }
}

private fun failed(status: Int): MapResourceLoad {
    val reason = when (status) {
        404 -> MapResourceError.NotFound
        429 -> MapResourceError.RateLimit
        in 500..599 -> MapResourceError.Server
        else -> MapResourceError.Other
    }
    return MapResourceLoad.Failed(reason, "HTTP $status")
}
