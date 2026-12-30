package space.opensensor.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.inLanguage
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import kotlin.test.Test
import kotlin.test.assertEquals

/** The Language row on a 360 dp phone, in English and Arabic (docs/screens.md, Languages). */
@OptIn(ExperimentalTestApi::class)
class LanguageRowTest {
    private fun choosing(phone: String, title: String, automatic: String) = renderTests {
        inLanguage(phone) {
            render {
                val chosen = mutableListOf<String?>()
                setContent {
                    CompositionLocalProvider(LocalLayoutDirection provides if (phone == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr) {
                        OpenSensorTheme {
                            Box(Modifier.width(360.dp)) { LanguageRow(LanguageControl.InApp(null) { chosen += it }) }
                        }
                    }
                }
                awaitContent()
                onNodeWithText(title).assertExists()
                onNodeWithText(automatic).performClick()
                awaitContent()
                // The dialog shows each language under its own name whatever the app's language is.
                onNodeWithText("English").assertExists()
                onNodeWithText("العربية").performClick()
                assertEquals(listOf<String?>("ar"), chosen)
            }
        }
    }

    @Test
    fun choosingArabicInEnglish() = choosing("en", "Language", "Automatic")

    @Test
    fun choosingArabicInArabic() = choosing("ar", "اللغة", "تلقائي")

    @Test
    fun anUnknownStoredLanguageShowsAutomatic() = runComposeUiTest {
        setContent { OpenSensorTheme { LanguageRow(LanguageControl.InApp("fr") {}) } }
        awaitContent()
        onNodeWithText("Automatic").performClick()
        awaitContent()
        onNode(androidx.compose.ui.test.isSelectable() and androidx.compose.ui.test.hasText("Automatic") and androidx.compose.ui.test.isSelected()).assertIsSelected()
    }

    /** A screen reader says a button, never "Not selected". */
    @Test
    fun theRowIsAButtonWithNoSelectedState() = runComposeUiTest {
        setContent { OpenSensorTheme { LanguageRow(LanguageControl.InApp(null) {}) } }
        awaitContent()
        onNodeWithText("Language")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
            .assertHasClickAction()
    }

    @Test
    fun theSystemPageRowOpensSettingsAndShowsTheChoice() = runComposeUiTest {
        var opened = 0
        setContent { OpenSensorTheme { LanguageRow(LanguageControl.SystemPage("ar-EG") { opened++ }) } }
        awaitContent()
        onNodeWithText("العربية").performClick()
        assertEquals(1, opened)
    }
}
