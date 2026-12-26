package space.opensensor.permissions

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleResumeEffect

/**
 * The state of Bluetooth, approximate location, notifications and local network, for the Permissions
 * row of Settings. A permission this OS version does not have, or cannot report, is left out. Reading
 * never asks. Empty until the first read. Android tells only granted or not, so there
 * [AccessStatus.DENIED] means not allowed, whether or not the person was ever asked.
 */
@Composable
expect fun rememberPermissionStates(): Map<AccessKind, AccessStatus>

/** [read] runs when the screen is resumed, so again after the person returns from the phone's settings. */
@Composable
internal fun readOnResume(read: ((Map<AccessKind, AccessStatus>) -> Unit) -> Unit): Map<AccessKind, AccessStatus> {
    var states by remember { mutableStateOf(emptyMap<AccessKind, AccessStatus>()) }
    val latest by rememberUpdatedState(read)
    LifecycleResumeEffect(Unit) {
        latest { states = it }
        onPauseOrDispose { }
    }
    return states
}
