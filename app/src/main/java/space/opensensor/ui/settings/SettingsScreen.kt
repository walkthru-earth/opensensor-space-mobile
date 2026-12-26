package space.opensensor.ui.settings

import android.app.LocaleManager
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import space.opensensor.AppLanguage
import space.opensensor.app.BuildConfig
import space.opensensor.app.R
import space.opensensor.designsystem.InfoButton
import space.opensensor.designsystem.InfoContent
import space.opensensor.permissions.rememberOpenAppSettings
import space.opensensor.permissions.rememberPermissionStates
import space.opensensor.settings.LanguageControl
import space.opensensor.settings.SettingsController
import space.opensensor.ui.components.resolveUnits
import space.opensensor.units.UnitSystem
import space.opensensor.settings.SettingsScreen as SharedSettingsScreen

/**
 * The Settings tab. The screen and its copy are shared with iOS (`:feature:settings`). Android
 * supplies the version name, what Automatic units resolve to, its own info button and the library
 * list of Third-party notices, which the AboutLibraries plugin generates per build variant as
 * `R.raw.aboutlibraries` (build-logic LibraryNotices.kt).
 */
@Composable
fun SettingsScreen(viewModel: SettingsViewModel = hiltViewModel()) {
    val resources = LocalResources.current
    val libraryList: suspend () -> String = remember(resources) {
        { withContext(Dispatchers.IO) { resources.openRawResource(R.raw.aboutlibraries).use { it.readBytes().decodeToString() } } }
    }
    val language = rememberLanguageControl(viewModel.controller)
    SharedSettingsScreen(
        controller = viewModel.controller,
        language = language,
        permissions = rememberPermissionStates(),
        onOpenPermissions = rememberOpenAppSettings(),
        appVersion = BuildConfig.VERSION_NAME,
        automaticUnits = resolveUnits(UnitSystem.AUTO, LocalContext.current),
        libraryList = libraryList,
        infoButton = { title, body, modifier -> InfoButton(InfoContent(title, body), modifier) },
    )
}

/**
 * From Android 13 the system keeps the per-app language, so the row reads and writes the same value
 * as the system's App languages page, and the activity is recreated on a change. Android 12 has
 * none, so the choice goes to the settings store and MainActivity applies it.
 */
@Composable
private fun rememberLanguageControl(controller: SettingsController): LanguageControl {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        val prefs by controller.prefs.collectAsState()
        return LanguageControl.InApp(prefs?.language, controller::setLanguage)
    }
    return rememberSystemLanguageControl()
}

/** The Language row from Android 13. */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Composable
internal fun rememberSystemLanguageControl(): LanguageControl {
    val manager = LocalContext.current.getSystemService(LocaleManager::class.java)
    fun read() = manager.applicationLocales.takeUnless { it.isEmpty }?.get(0)?.toLanguageTag()
    // Read again on a configuration change and on resume. Picking the phone's own first language on
    // the system page changes no configuration.
    val configuration = LocalConfiguration.current
    var current by remember(configuration) { mutableStateOf(read()) }
    LifecycleResumeEffect(manager) {
        current = read()
        onPauseOrDispose { }
    }
    return LanguageControl.InApp(current) { tag ->
        current = tag
        manager.applicationLocales = AppLanguage.perApp(tag, manager.systemLocales)
    }
}
