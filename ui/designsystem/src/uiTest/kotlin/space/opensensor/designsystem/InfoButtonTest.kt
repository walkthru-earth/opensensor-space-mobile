package space.opensensor.designsystem

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import space.opensensor.uitest.awaitContent
import kotlin.test.Test

/** The explanation is hidden by default and opens from the "i" named after its topic. */
@OptIn(ExperimentalTestApi::class)
class InfoButtonTest {
    @Test
    fun bodyIsHiddenUntilTheInfoButtonIsTapped() = runComposeUiTest {
        val body = "How a phone proves it is allowed to connect."
        setContent {
            OpenSensorTheme {
                CardHeader("Bluetooth pairing", info = InfoContent("Bluetooth pairing", body))
            }
        }
        awaitContent()
        onNodeWithText(body).assertDoesNotExist()
        onNodeWithContentDescription("More about Bluetooth pairing").assertIsDisplayed().performClick()
        awaitContent()
        onNodeWithText(body).assertExists()
    }

    /** A document section starts collapsed, says so, and opens through the expand action. */
    @Test
    fun documentSectionSaysWhetherItIsExpanded() = runComposeUiTest {
        val body = "Permission is hereby granted, free of charge."
        setContent {
            OpenSensorTheme {
                DocumentSheet("Notices", "Read below.", listOf(DocumentSection("MIT License", body)), onDismiss = {})
            }
        }
        awaitContent()
        val heading = onNodeWithText("MIT License", substring = true, useUnmergedTree = false)
        heading.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Expand))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.Collapse))
        onNodeWithText(body).assertDoesNotExist()
        heading.performSemanticsAction(SemanticsActions.Expand)
        awaitContent()
        onNodeWithText(body).assertExists()
        heading.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Collapse))
    }
}
