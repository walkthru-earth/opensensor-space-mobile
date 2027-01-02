package space.opensensor.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/** How long the app waits for the saved sensors before it opens on the map. Longer, and it seems to hang. */
private const val WAIT_MS = 2_000L

/**
 * The tab a phone opens on, null until it is known. It is settled once per start and kept while the app is in
 * use, so the first sensor added, or the last one forgotten, moves no page under the person's hands.
 */
@Composable
fun rememberFirstTab(hasSensor: suspend () -> Boolean): TopTab? {
    var first by rememberSaveable { mutableStateOf<TopTab?>(null) }
    val latestHasSensor by rememberUpdatedState(hasSensor)
    LaunchedEffect(Unit) { if (first == null) first = firstTab { latestHasSensor() } }
    return first
}

/**
 * My devices when this phone has a sensor, else Discover (owner decision 2027-01-02). Saved sensors that cannot
 * be read, or not in time, count as none, since the map works without them.
 */
internal suspend fun firstTab(hasSensor: suspend () -> Boolean): TopTab {
    val has = withTimeoutOrNull(WAIT_MS) {
        try {
            hasSensor()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }
    return if (has == true) TopTab.MY_DEVICES else TopTab.DISCOVER
}
