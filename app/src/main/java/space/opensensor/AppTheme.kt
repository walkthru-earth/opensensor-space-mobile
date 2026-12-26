package space.opensensor

import android.app.UiModeManager
import space.opensensor.settings.ThemeChoice

/**
 * The night mode the system keeps for this app. It applies to the splash screen, the window, the
 * system bars and resources. For an app's own night mode every value but yes and no, so
 * `MODE_NIGHT_AUTO` too, means follow the phone (AOSP `UiModeManagerService.setApplicationNightMode`).
 */
val ThemeChoice.nightMode: Int
    get() = when (this) {
        ThemeChoice.SYSTEM -> UiModeManager.MODE_NIGHT_AUTO
        ThemeChoice.LIGHT -> UiModeManager.MODE_NIGHT_NO
        ThemeChoice.DARK -> UiModeManager.MODE_NIGHT_YES
    }
