package space.opensensor.map

import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import org.maplibre.compose.location.LocationPuckPlugin
import org.maplibre.compose.map.DefaultMapRuntime

/**
 * The basemap tile cache of the map renderer (#61). Rebuildable, so it lives in the OS cache
 * directory (Android `cacheDir`, iOS `Library/Caches`) under a byte cap, and Settings can clear it.
 * Offline packs the person downloads are not part of it.
 */
object MapCache {
    private const val FILE_NAME = "maplibre-cache.db"

    private var file: Path? = null

    /**
     * Sets the cache file in [cacheDirectory] and its cap, and the engine plugin that [NearMeLayer]
     * draws with, since the engine takes all its settings at once. Call at process start, before the
     * first map. A runtime that already exists keeps its settings, so a late call only records the path.
     */
    fun configure(cacheDirectory: String, maxBytes: Long) {
        val path = Path(cacheDirectory.trimEnd('/'), FILE_NAME)
        file = path
        try {
            DefaultMapRuntime.configure {
                plugins += LocationPuckPlugin
                keepTiles(path, maxBytes)
            }
        } catch (e: IllegalStateException) {
            // The map already ran in this process. The cap applies from the next start.
        }
    }

    /** Bytes the cache uses on disk now, the database and its journal files. Zero before [configure]. */
    fun bytes(): Long {
        val db = file ?: return 0
        return listOf(db.toString(), "$db-wal", "$db-shm", "$db-journal").sumOf { name ->
            SystemFileSystem.metadataOrNull(Path(name))?.size?.coerceAtLeast(0) ?: 0
        }
    }

    /** Drops every cached tile. The map downloads what it shows again, when public data is on. */
    suspend fun clear() = DefaultMapRuntime.instance.dropTiles()
}
