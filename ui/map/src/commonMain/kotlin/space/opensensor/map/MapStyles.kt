package space.opensensor.map

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import space.opensensor.designsystem.LocalDarkTheme
import space.opensensor.map.resources.Res
import space.opensensor.publicfeed.SequentialRamp

/**
 * The two map styles. The basemap reads OpenStreetMap PMTiles on source.coop, anonymous and read
 * only. The paper style has no source at all, for when public data is off or the basemap cannot load.
 */
object MapStyles {
    /** The basemap style, light or dark, bundled as a Compose resource (tools/discover-fixture). */
    suspend fun basemap(dark: Boolean): String {
        val flavour = if (dark) "dark" else "light"
        return Res.readBytes("files/basemap/$flavour.json").decodeToString()
    }

    /**
     * The style to draw. With [networkAllowed] off it is [paper] and [basemap] is never called, so
     * no style or tile URL is read. On it is the basemap, or [paper] when that fails. A cancelled read gives
     * no style, since the one that replaces it still loads.
     */
    suspend fun choose(networkAllowed: Boolean, paper: () -> String, basemap: suspend () -> String): String {
        if (!networkAllowed) return paper()
        val style = catchingNonCancel { basemap() }.getOrNull()
        // In a browser Compose reports a cancelled read as a missing file.
        currentCoroutineContext().ensureActive()
        return style ?: paper()
    }

    /** A style with no network sources, one background of [color]. */
    fun paper(color: Color): String =
        "{\"version\":8,\"sources\":{},\"layers\":[{\"id\":\"paper\",\"type\":\"background\",\"paint\":{\"background-color\":\"${hex(color)}\"}}]}"

    private val GROUND = Regex("\"background-color\":\"#([0-9a-fA-F]{6})\"")

    /** The plain background colour of [style], what a map shows before its tiles. Null without one. */
    fun ground(style: String): Color? = GROUND.find(style)?.let { Color((0xFF shl 24) or it.groupValues[1].toInt(16)) }

    private fun hex(color: Color): String {
        fun c(v: Float) = (v * 255).toInt().coerceIn(0, 255)
        return SequentialRamp.hex((0xFF shl 24) or (c(color.red) shl 16) or (c(color.green) shl 8) or c(color.blue))
    }
}

/**
 * The style for the app theme ([LocalDarkTheme]). The basemap while [LocalMapNetwork] is on, or the paper style in
 * [paper] while it is off or when the basemap fails to load. Null while the basemap loads. The switch is
 * read here and no screen passes its own, so a screen opened again never starts from an old value.
 */
@Composable
fun rememberMapStyle(paper: Color = MaterialTheme.colorScheme.surfaceContainerLow): String? = rememberMapStyle(paper, MapStyles::basemap)

/** [rememberMapStyle] with the basemap read by [basemap], so a test can count its requests. */
@Composable
internal fun rememberMapStyle(paper: Color, basemap: suspend (dark: Boolean) -> String): String? {
    val allowed = LocalMapNetwork.current
    val dark = LocalDarkTheme.current
    val style by produceState<String?>(null, allowed, dark) {
        value = MapStyles.choose(allowed, { MapStyles.paper(paper) }) { basemap(dark) }
    }
    // Off takes effect in this composition. The state above still holds the online style for one more.
    return if (allowed) style else MapStyles.paper(paper)
}

/**
 * The Settings switch for public data, which also allows the basemap. The one value every map reads,
 * Discover, the area picker of setup and Device settings, and the History track. Each app provides it
 * at its root, which follows the saved switch while the app is open, false until it is read. Off by
 * default, so a map that is not told stays offline on the paper style.
 */
val LocalMapNetwork = compositionLocalOf { false }
