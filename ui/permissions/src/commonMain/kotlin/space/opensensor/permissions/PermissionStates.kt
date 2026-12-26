package space.opensensor.permissions

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleResumeEffect

/**
 * Whether Bluetooth, approximate location and notifications are allowed, for the Permissions row of
 * Settings. A permission this OS version does not have is left out. Reading never asks. Empty until
 * the first read.
 */
@Composable
expect fun rememberPermissionStates(): Map<AccessKind, Boolean>

/** [read] runs when the screen is resumed, so again after the person returns from the phone's settings. */
@Composable
internal fun readOnResume(read: ((Map<AccessKind, Boolean>) -> Unit) -> Unit): Map<AccessKind, Boolean> {
    var states by remember { mutableStateOf(emptyMap<AccessKind, Boolean>()) }
    val latest by rememberUpdatedState(read)
    LifecycleResumeEffect(Unit) {
        latest { states = it }
        onPauseOrDispose { }
    }
    return states
}
