package space.opensensor

import kotlinx.coroutines.runBlocking
import platform.UIKit.UIApplication
import platform.UIKit.UIUserInterfaceStyle
import platform.UIKit.UIWindow
import platform.UIKit.UIWindowScene
import space.opensensor.settings.ThemeChoice

internal val ThemeChoice.interfaceStyle: UIUserInterfaceStyle
    get() = when (this) {
        ThemeChoice.SYSTEM -> UIUserInterfaceStyle.UIUserInterfaceStyleUnspecified
        ThemeChoice.LIGHT -> UIUserInterfaceStyle.UIUserInterfaceStyleLight
        ThemeChoice.DARK -> UIUserInterfaceStyle.UIUserInterfaceStyleDark
    }

/**
 * The window carries the theme, so the status bar, the keyboard and system sheets match the screens.
 * Swift calls this before the window first shows. One small blocking read, a settings file that cannot
 * be read follows the phone.
 */
fun applyStoredTheme(window: UIWindow) {
    val theme = try {
        runBlocking { settingsRepository.current().theme }
    } catch (e: Exception) {
        println("settings: launch read failed, ${e::class.simpleName}")
        ThemeChoice.SYSTEM
    }
    window.overrideUserInterfaceStyle = theme.interfaceStyle
}

/** Applies a theme chosen while the app is open. */
internal fun applyTheme(theme: ThemeChoice) {
    UIApplication.sharedApplication.connectedScenes
        .filterIsInstance<UIWindowScene>()
        .flatMap { it.windows }
        .forEach { (it as? UIWindow)?.overrideUserInterfaceStyle = theme.interfaceStyle }
}
