package space.opensensor.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runComposeUiTest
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
import space.opensensor.permissions.AccessKind
import space.opensensor.units.UnitSystem
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The four groups of Settings, the Permissions row and the Help row with and without an address. */
@OptIn(ExperimentalTestApi::class)
class SettingsGroupsTest {
    private class Store : DataStore<Preferences> {
        val state = MutableStateFlow(emptyPreferences())
        override val data: Flow<Preferences> = state
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences = transform(state.value).also { state.value = it }
    }

    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
    private val controller = SettingsController(scope, SettingsRepository(Store()))
    private val defaults = NSUserDefaults.standardUserDefaults
    private val before = defaults.volatileDomainForName(NSArgumentDomain)
    private var opened = 0

    @AfterTest
    fun tearDown() {
        scope.cancel()
        defaults.setVolatileDomain(before, NSArgumentDomain)
    }

    private fun ComposeUiTest.show(language: String, email: String, permissions: Map<AccessKind, Boolean>) {
        defaults.setVolatileDomain(before + mapOf("AppleLanguages" to listOf(language)), NSArgumentDomain)
        setContent {
            CompositionLocalProvider(LocalLayoutDirection provides if (language == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr) {
                OpenSensorTheme {
                    Box(Modifier.width(360.dp)) {
                        SettingsContent(controller, "1.0", UnitSystem.METRIC, { "{}" }, Modifier, PrivacyPolicy.Bundled, { _, _, _ -> }, null, permissions, { opened++ }, email)
                    }
                }
            }
        }
        waitForIdle()
    }

    private val some = mapOf(AccessKind.BLUETOOTH to true, AccessKind.APPROX_LOCATION to false)

    @Test
    fun theRowShowsOnlyThePermissionsItIsGivenAndOpensSettings() = runComposeUiTest {
        show("en", "", some)
        for (text in listOf("Display", "Data", "Permissions", "About and help", "Bluetooth", "Location", "Allowed", "Not allowed")) onNodeWithText(text).assertExists()
        onNodeWithText("Notifications").assertDoesNotExist()
        onNodeWithText("Open settings").performScrollTo().performClick()
        assertEquals(1, opened)
    }

    @Test
    fun noAddressHidesHelp() = runComposeUiTest {
        show("en", "", some)
        onNodeWithText("Help and feedback").assertDoesNotExist()
    }

    @Test
    fun anAddressShowsHelp() = runComposeUiTest {
        show("en", "help@example.org", some)
        onNodeWithText("Help and feedback").assertExists()
    }

    @Test
    fun theGroupsReadInArabic() = runComposeUiTest {
        show("ar", "help@example.org", some + (AccessKind.NOTIFICATIONS to true))
        for (text in listOf("العرض", "البيانات", "الأذونات", "حول التطبيق والمساعدة", "الإشعارات", "المساعدة والملاحظات")) onNodeWithText(text).assertExists()
    }
}
