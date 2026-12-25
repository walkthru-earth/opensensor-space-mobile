package space.opensensor.ui

import android.content.Context
import android.os.Build
import android.os.Bundle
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
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import space.opensensor.AppLanguage
import space.opensensor.OpenSensorApplication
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

    // The language `res/` resolved leads the configuration, so layout direction, Android strings and
    // the shared Compose strings agree (AppLanguage).
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguage.wrap(newBase))
    }

    // Leaving the foreground ends the setup session, so a sensor that asks for setup opens the wizard
    // once more when the scan hears it again (#272). A rotation is not a new session.
    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) setupWatch.endSession(System.currentTimeMillis())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(
                lightScrim = android.graphics.Color.TRANSPARENT,
                darkScrim = android.graphics.Color.TRANSPARENT,
            )
        )
        super.onCreate(savedInstanceState)
        // Android 13 and later recreates the activity itself when the per-app language changes.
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
            // Display units for every screen, live from Settings. A locale change recreates the
            // activity, so Automatic re-resolves with it.
            val choice by settings.unitSystem.collectAsStateWithLifecycle(UnitSystem.AUTO)
            val context = LocalContext.current
            val units = remember(choice) { UnitFormatter(resolveUnits(choice, context)) }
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
