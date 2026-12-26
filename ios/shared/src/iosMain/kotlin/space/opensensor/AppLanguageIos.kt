package space.opensensor

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import platform.Foundation.NSBundle
import platform.Foundation.NSUserDefaults
import space.opensensor.permissions.rememberOpenAppSettings
import space.opensensor.settings.LanguageControl

/**
 * iOS keeps the per-app language itself, in the app's own defaults domain, and applies it to the
 * whole app, system prompts included, by restarting the app. So the row shows that choice and opens
 * the app's page in the Settings app (docs/screens.md, Languages).
 */
@Composable
internal fun rememberLanguageControl(): LanguageControl {
    val open = rememberOpenAppSettings()
    // A change in Settings restarts the app, so one read holds for this run.
    val current = remember { appLanguageChoice() }
    return LanguageControl.SystemPage(current, open)
}

/**
 * The language chosen for this app in Settings, or null for Automatic. Only the app's own domain
 * counts. The launch alignment of `AppDelegate.swift` writes the argument domain, which is not a choice.
 */
internal fun appLanguageChoice(
    defaults: NSUserDefaults = NSUserDefaults.standardUserDefaults,
    domain: String? = NSBundle.mainBundle.bundleIdentifier,
): String? = domain?.let { (defaults.persistentDomainForName(it)?.get("AppleLanguages") as? List<*>)?.firstOrNull() as? String }
