package space.opensensor.designsystem

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import space.opensensor.uitest.assertSegmentsShowTheirLabels
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.inLanguage
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * No segment cuts its label off, in the width a 320 and a 360 dp phone leave inside a card, whichever
 * one is selected. SettingsSegmentsTest checks the two rows of Settings with their own words.
 */
@OptIn(ExperimentalTestApi::class)
class SegmentedChoiceTest {
    /** The words of the other segmented rows, the range of History and the mobility of Device settings. */
    private val rows = listOf(
        "en" to listOf("Day", "Week", "Month", "Year"),
        "en" to listOf("Fixed", "Moving"),
        "ar" to listOf("يوم", "أسبوع", "شهر", "سنة"),
        "ar" to listOf("ثابت", "متنقل"),
    )

    @Test
    fun everyLabelStaysInsideItsSegment() = renderTests {
        for ((language, words) in rows) {
            for (width in listOf(244, 284)) {
                for (scale in listOf(1f, 2f, 3.1f)) {
                    for (selected in words) {
                        inLanguage(language) {
                            render {
                                setContent {
                                    CompositionLocalProvider(
                                        LocalDensity provides Density(LocalDensity.current.density, fontScale = scale),
                                        LocalLayoutDirection provides if (language == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr,
                                    ) {
                                        OpenSensorTheme {
                                            SegmentedChoice(words, selected, onSelect = {}, modifier = Modifier.width(width.dp)) { it }
                                        }
                                    }
                                }
                                awaitContent()
                                assertSegmentsShowTheirLabels(words.size, "$selected of $words at $width dp and $scale")
                            }
                        }
                    }
                }
            }
        }
    }

    /** Three long words at the largest text stand one above the other, and each is still one choice of a group. */
    @Test
    fun aColumnIsStillOneChoice() = renderTests {
        render {
            var selected by mutableStateOf("Simple")
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 3.1f)) {
                    OpenSensorTheme { SegmentedChoice(listOf("Simple", "Detailed", "Developer"), selected, onSelect = { selected = it }, modifier = Modifier.width(284.dp)) { it } }
                }
            }
            awaitContent()
            onNodeWithText("Developer").assertIsNotSelected().performClick()
            awaitContent()
            onNodeWithText("Developer").assertIsSelected().assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            onNodeWithText("Simple").assertIsNotSelected()
            assertEquals(1, onAllNodes(isSelectable()).fetchSemanticsNodes().map { it.positionInRoot.x }.distinct().size, "not a column")
        }
    }
}
