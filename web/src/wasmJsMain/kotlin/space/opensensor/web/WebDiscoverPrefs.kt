@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.web

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import space.opensensor.discover.DiscoverPrefs
import space.opensensor.discover.DiscoverSaved
import space.opensensor.discover.SavedCamera
import space.opensensor.publicfeed.FeedWindow

/** The `localStorage` key of what the map remembers. Renaming it loses it for every visitor. */
internal const val WEB_DISCOVER_KEY: String = "opensensor.discover"

/**
 * What the Discover map remembers, in the browser's `localStorage`, the same as on the phones and never a
 * location. A browser that refuses it, or holds something else under the key, starts the map fresh.
 */
internal class WebDiscoverPrefs(private val key: String = WEB_DISCOVER_KEY) : DiscoverPrefs {
    override suspend fun load(): DiscoverSaved {
        val saved = readItem(key)?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() } as? JsonObject ?: return DiscoverSaved()
        fun value(name: String) = saved[name] as? JsonPrimitive
        val lat = value("lat")?.doubleOrNull?.takeIf { it in -90.0..90.0 }
        val lng = value("lng")?.doubleOrNull?.takeIf { it in -180.0..180.0 }
        val zoom = value("zoom")?.doubleOrNull?.takeIf { it in 0.0..24.0 }
        return DiscoverSaved(
            camera = if (lat != null && lng != null && zoom != null) SavedCamera(lat, lng, zoom) else null,
            property = value("property")?.contentOrNull,
            window = FeedWindow.entries.firstOrNull { it.key == value("window")?.contentOrNull } ?: FeedWindow.DAY,
            firstRunDone = value("firstRunDone")?.booleanOrNull ?: false,
        )
    }

    override suspend fun save(saved: DiscoverSaved) = writeItem(
        key,
        buildJsonObject {
            saved.camera?.let {
                put("lat", it.lat)
                put("lng", it.lng)
                put("zoom", it.zoom)
            }
            saved.property?.let { put("property", it) }
            put("window", saved.window.key)
            put("firstRunDone", saved.firstRunDone)
        }.toString(),
    )
}

// Caught here, because a browser's own error is no Exception in Kotlin.
private fun readItem(key: String): String? = js("(() => { try { return localStorage.getItem(key) } catch (e) { return null } })()")

private fun writeItem(key: String, value: String): Unit = js("{ try { localStorage.setItem(key, value) } catch (e) {} }")
