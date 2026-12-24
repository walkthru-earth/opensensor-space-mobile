package space.opensensor.discover

import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import platform.Foundation.NSDate
import platform.Foundation.NSTimeZone
import platform.Foundation.NSUserDefaults
import platform.Foundation.localTimeZone
import platform.Foundation.timeIntervalSince1970
import space.opensensor.publicfeed.FeedWindow

internal actual fun currentTimeZoneId(): String = NSTimeZone.localTimeZone.name

internal actual fun nowEpochMillis(): Long = (NSDate().timeIntervalSince1970 * 1000.0).toLong()

/** [DiscoverPrefs] in NSUserDefaults. Only the map camera and chip choices, never a location fix. */
class UserDefaultsDiscoverPrefs(private val defaults: NSUserDefaults = NSUserDefaults.standardUserDefaults) : DiscoverPrefs {
    override suspend fun load(): DiscoverSaved {
        val hasCamera = defaults.objectForKey(KEY_ZOOM) != null
        return DiscoverSaved(
            camera = if (hasCamera) SavedCamera(defaults.doubleForKey(KEY_LAT), defaults.doubleForKey(KEY_LNG), defaults.doubleForKey(KEY_ZOOM)) else null,
            property = defaults.stringForKey(KEY_PROPERTY),
            window = defaults.stringForKey(KEY_WINDOW)?.let { k -> FeedWindow.entries.firstOrNull { it.key == k } } ?: FeedWindow.DAY,
            firstRunDone = defaults.boolForKey(KEY_FIRST_RUN_DONE),
        )
    }

    override suspend fun save(saved: DiscoverSaved) {
        saved.camera?.let {
            defaults.setDouble(it.lat, KEY_LAT)
            defaults.setDouble(it.lng, KEY_LNG)
            defaults.setDouble(it.zoom, KEY_ZOOM)
        }
        if (saved.property != null) defaults.setObject(saved.property, KEY_PROPERTY)
        defaults.setObject(saved.window.key, KEY_WINDOW)
        defaults.setBool(saved.firstRunDone, KEY_FIRST_RUN_DONE)
    }

    private companion object {
        const val KEY_LAT = "discover.camera.lat"
        const val KEY_LNG = "discover.camera.lng"
        const val KEY_ZOOM = "discover.camera.zoom"
        const val KEY_PROPERTY = "discover.property"
        const val KEY_WINDOW = "discover.window"
        const val KEY_FIRST_RUN_DONE = "discover.firstRunDone"
    }
}

/**
 * On iOS Compose keeps the Escape key, and the VoiceOver escape gesture, of a focused text field to
 * itself and releases the focus by force (`TextInputConnection.handleEscape`). Every other way out
 * of the field, a tab or a request elsewhere, passes `onExit` first, so a loss without it is the key.
 */
@Composable
internal actual fun textFieldEscape(onEscape: () -> Unit): Modifier {
    val escape by rememberUpdatedState(onEscape)
    val focus = remember { FieldFocus() }
    return Modifier
        .onFocusChanged {
            if (focus.held && !it.hasFocus && !focus.leaving) escape()
            focus.held = it.hasFocus
            focus.leaving = false
        }
        .focusProperties { onExit = { focus.leaving = true } }
        .focusGroup()
}

private class FieldFocus {
    var held = false
    var leaving = false
}
