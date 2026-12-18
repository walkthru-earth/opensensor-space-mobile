package space.opensensor.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import space.opensensor.app.BuildConfig
import space.opensensor.app.R
import space.opensensor.designsystem.InfoButton
import space.opensensor.designsystem.InfoContent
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
    val resources = LocalContext.current.resources
    val libraryList: suspend () -> String = remember(resources) {
        { withContext(Dispatchers.IO) { resources.openRawResource(R.raw.aboutlibraries).use { it.readBytes().decodeToString() } } }
    }
    SharedSettingsScreen(
        controller = viewModel.controller,
        appVersion = BuildConfig.VERSION_NAME,
        automaticUnits = resolveUnits(UnitSystem.AUTO),
        libraryList = libraryList,
        infoButton = { title, body, modifier -> InfoButton(InfoContent(title, body), modifier) },
    )
}
