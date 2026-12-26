package space.opensensor.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.uitest.assertSegmentsShowTheirLabels
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.inLanguage
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import space.opensensor.units.UnitSystem
import kotlin.test.AfterTest
import kotlin.test.Test

/** The detail level, the units and the theme show every label whole on a 320 and a 360 dp phone, whichever is selected. */
@OptIn(ExperimentalTestApi::class)
class SettingsSegmentsTest {
    private class Store : DataStore<Preferences> {
        val state = MutableStateFlow(emptyPreferences())
        override val data: Flow<Preferences> = state
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences = transform(state.value).also { state.value = it }
    }

    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
    private val controller = SettingsController(scope, SettingsRepository(Store()))

    @AfterTest
    fun tearDown() = scope.cancel()

    private fun everyLabelIsWhole(language: String, direction: LayoutDirection) = renderTests {
        for (width in listOf(320, 360)) {
            for (scale in listOf(1f, 2f, 3.1f)) {
                inLanguage(language) {
                    render {
                        setContent {
                            CompositionLocalProvider(
                                LocalDensity provides Density(LocalDensity.current.density, fontScale = scale),
                                LocalLayoutDirection provides direction,
                            ) {
                                OpenSensorTheme {
                                    Box(Modifier.width(width.dp)) {
                                        SettingsScreen(controller, appVersion = "1.0", automaticUnits = UnitSystem.METRIC, libraryList = { "{}" })
                                    }
                                }
                            }
                        }
                        for ((choices, theme) in DetailLevel.entries zip UnitSystem.entries zip ThemeChoice.entries) {
                            val (level, units) = choices
                            controller.setDetailLevel(level)
                            controller.setUnitSystem(units)
                            controller.setTheme(theme)
                            awaitContent()
                            assertSegmentsShowTheirLabels(9, "$level, $units and $theme in $language at $width dp and $scale")
                        }
                    }
                }
            }
        }
    }

    @Test
    fun everyLabelIsWholeInEnglish() = everyLabelIsWhole("en", LayoutDirection.Ltr)

    @Test
    fun everyLabelIsWholeInArabic() = everyLabelIsWhole("ar", LayoutDirection.Rtl)
}
