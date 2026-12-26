package space.opensensor.settings

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.compose.resources.getString
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.inLanguage
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import space.opensensor.units.UnitSystem
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Settings in a browser names no phone, no sync, no files and no Debug screen, also after a failed save. */
@OptIn(ExperimentalTestApi::class)
class SettingsWebCopyTest {
    private class Store : DataStore<Preferences> {
        var full = false
        val state = MutableStateFlow(emptyPreferences())
        override val data: Flow<Preferences> = state
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            transform(state.value).also { if (full) error("full") else state.value = it }
    }

    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
    private val store = Store()
    private val controller = SettingsController(scope, SettingsRepository(store))

    @AfterTest
    fun tearDown() = scope.cancel()

    private fun ComposeUiTest.words(): String =
        onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true).fetchSemanticsNodes()
            .joinToString("\n") { node -> node.config[SemanticsProperties.Text].joinToString() }

    private fun namesNothingOfThePhone(language: String, forbidden: List<String>) = renderTests {
        inLanguage(language) {
            render {
                setContent {
                    OpenSensorTheme {
                        SettingsScreen(controller, appVersion = "1.0", automaticUnits = UnitSystem.METRIC, libraryList = { "{}" }, detailLevels = listOf(DetailLevel.SIMPLE, DetailLevel.DETAILED))
                    }
                }
                for (level in listOf(DetailLevel.SIMPLE, DetailLevel.DETAILED)) {
                    store.full = false
                    controller.setDetailLevel(level)
                    store.full = true
                    controller.setUnitSystem(UnitSystem.IMPERIAL)
                    awaitContent()
                    val shown = words() + settingsCopy.info.map { getString(it) }
                    assertTrue(getString(settingsCopy.privacy) in shown, shown)
                    assertTrue(getString(settingsCopy.notSaved) in shown, shown)
                    assertEquals(emptyList(), forbidden.filter { shown.contains(it, ignoreCase = true) }, shown)
                }
            }
        }
    }

    @Test
    fun inEnglish() = namesNothingOfThePhone("en", listOf("phone", "sync", "file", "debug", "your sensor", "developer"))

    @Test
    fun inArabic() = namesNothingOfThePhone("ar", listOf("هاتف", "مزامنة", "ملف", "مستشعرك", "تصحيح الأخطاء", "للمطوّرين"))
}
