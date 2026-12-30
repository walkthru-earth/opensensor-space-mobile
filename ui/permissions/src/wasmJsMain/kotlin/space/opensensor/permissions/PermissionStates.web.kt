package space.opensensor.permissions

import androidx.compose.runtime.Composable

/** Empty, so no Permissions row. The browser shows and changes them beside the address, and no page can open that. */
@Composable
actual fun rememberPermissionStates(): Map<AccessKind, AccessStatus> = emptyMap()
