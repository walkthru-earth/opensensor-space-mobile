package space.opensensor.ui

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.LocaleList
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import space.opensensor.AppLanguage
import space.opensensor.OpenSensorApplication
import space.opensensor.app.R
import space.opensensor.data.settings.AppSettings
import space.opensensor.data.sync.ThingSetupWatch
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.map.LocalMapNetwork
import space.opensensor.settings.ThemeChoice
import space.opensensor.strings.Languages
import space.opensensor.ui.components.LocalUnits
import space.opensensor.ui.components.resolveUnits
import space.opensensor.units.UnitFormatter
import space.opensensor.units.UnitSystem
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var settings: AppSettings

    @Inject lateinit var setupWatch: ThingSetupWatch

    /** The locales [AppLanguage] put in front for this activity, null when the phone's list already fits. */
    private var lead: LocaleList? = null

    // The language `res/` resolved leads the configuration, so layout direction, Android strings and
    // the shared Compose strings agree (AppLanguage).
    override fun attachBaseContext(newBase: Context) {
        lead = AppLanguage.lead(newBase)
        super.attachBaseContext(AppLanguage.wrap(newBase))
    }

    // Leaving the foreground ends the setup session, so a sensor that asks for setup opens the wizard
    // once more when the scan hears it again (#272), unless its owner closed that wizard before. A
    // rotation is not a new session.
    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) setupWatch.endSession(System.currentTimeMillis())
    }

    // The manifest keeps this activity through a theme or language change (uiMode, locale,
    // layoutDirection, and the screenLayout that comes with the first of them). A new activity has no
    // surface until its first frame, and that shows as a black screen. Compose reads the new
    // configuration itself, the window and its bars are set again here.
    override fun onConfigurationChanged(newConfig: Configuration) {
        // Before Compose reads the default locale for its strings.
        AppLanguage.alignDefault(application.baseContext)
        super.onConfigurationChanged(newConfig)
        // The locales put in front belong to the base context, which only a new activity replaces.
        if (AppLanguage.lead(application.baseContext) != lead) {
            recreate()
            return
        }
        styleSystemBars()
        window.setBackgroundDrawableResource(R.color.splash)
    }

    private fun styleSystemBars() = enableEdgeToEdge(
        statusBarStyle = SystemBarStyle.auto(
            lightScrim = android.graphics.Color.TRANSPARENT,
            darkScrim = android.graphics.Color.TRANSPARENT,
        ),
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        styleSystemBars()
        super.onCreate(savedInstanceState)
        // From Android 13 the system keeps the per-app language and hands it to onConfigurationChanged.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            lifecycleScope.launch {
                settings.language.collect { stored ->
                    val tag = Languages.of(stored)?.tag
                    if (tag != AppLanguage.chosen) {
                        (application as OpenSensorApplication).applyLanguage(tag)
                        recreate()
                    }
                }
            }
        }
        setContent {
            // Display units for every screen, live from Settings. New languages resolve Automatic again,
            // and a new formatter redraws every screen below, so no date keeps the old language.
            val choice by settings.unitSystem.collectAsStateWithLifecycle(UnitSystem.AUTO)
            val context = LocalContext.current
            val locales = LocalConfiguration.current.locales
            val units = remember(choice, locales) { UnitFormatter(resolveUnits(choice, context)) }
            // The Settings network switch, read by every map that may fetch a basemap.
            val network by settings.showPublicSensors.collectAsStateWithLifecycle(false)
            CompositionLocalProvider(LocalUnits provides units, LocalMapNetwork provides network) {
                val theme by settings.theme.collectAsStateWithLifecycle(ThemeChoice.SYSTEM)
                OpenSensorTheme(darkTheme = theme.isDark(isSystemInDarkTheme())) {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.background,
                    ) {
                        // No permission wall. Each action asks for what it needs (ui/permissions).
                        MainNavigation()
                    }
                }
            }
        }
    }
}
