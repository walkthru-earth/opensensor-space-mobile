package space.opensensor.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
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
import platform.Foundation.NSArgumentDomain
import platform.Foundation.NSUserDefaults
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.units.UnitSystem
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The Theme and Language cards of Settings on a 360 dp phone, each label on one line, in both languages. */
@OptIn(ExperimentalTestApi::class)
class SettingsThemeTest {
    private class Store : DataStore<Preferences> {
        val state = MutableStateFlow(emptyPreferences())
        override val data: Flow<Preferences> = state
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences = transform(state.value).also { state.value = it }
    }

    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
    private val controller = SettingsController(scope, SettingsRepository(Store()))
    private val defaults = NSUserDefaults.standardUserDefaults
    private val before = defaults.volatileDomainForName(NSArgumentDomain)

    @AfterTest
    fun tearDown() {
        scope.cancel()
        defaults.setVolatileDomain(before, NSArgumentDomain)
    }

    private fun choosingDark(language: String, system: String, dark: String, others: List<String>) = runComposeUiTest {
        defaults.setVolatileDomain(before + mapOf("AppleLanguages" to listOf(language)), NSArgumentDomain)
        setContent {
            CompositionLocalProvider(LocalLayoutDirection provides if (language == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr) {
                OpenSensorTheme {
                    Box(Modifier.width(360.dp)) {
                        SettingsScreen(controller, appVersion = "1.0", automaticUnits = UnitSystem.METRIC, libraryList = { "{}" }, language = LanguageControl.InApp(null) {})
                    }
                }
            }
        }
        waitForIdle()
        for (label in others + system + dark) {
            val node = onNodeWithText(label, ignoreCase = true, useUnmergedTree = true).fetchSemanticsNode()
            val layouts = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            assertEquals(1, layouts.first().lineCount, "$label wraps")
        }
        onNodeWithText(system).assertIsSelected()
        onNodeWithText(dark).performClick()
        waitForIdle()
        onNodeWithText(dark).assertIsSelected()
        assertEquals(ThemeChoice.DARK, controller.prefs.value?.theme)
    }

    @Test
    fun inEnglish() = choosingDark("en", "System", "Dark", listOf("Theme", "Light", "Language"))

    @Test
    fun inArabic() = choosingDark("ar", "النظام", "داكن", listOf("المظهر", "فاتح", "اللغة"))
}
