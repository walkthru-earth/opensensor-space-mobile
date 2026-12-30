package space.opensensor.designsystem

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Typography
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test

/** Reduce motion comes from the iOS system setting through the theme. ReduceMotionWebTest is its twin in a browser. */
@OptIn(ExperimentalTestApi::class)
class ReduceMotionIosTest {
    @Test
    fun systemReduceMotionNotificationUpdatesStateAndPeacockSkipsEntranceTransition() = runComposeUiTest {
        val originalReader = iosReduceMotionReader
        try {
            iosReduceMotionReader = { false }
            mainClock.autoAdvance = false
            var observedReduceMotion = false
            setContent {
                // The theme is the one place that reads the system setting.
                OpenSensorTheme(typography = Typography()) {
                    val reduce = LocalReduceMotion.current
                    observedReduceMotion = reduce
                    Column {
                        Peacock(
                            contentDescription = if (reduce) "Static peacock" else "Animated peacock",
                            expression = PeacockExpression.CALM,
                            animate = true,
                        )
                    }
                }
            }
            // When reduce motion is false, Peacock enters via AnimatedVisibility after LaunchedEffect,
            // so at frame 0 before advancing the clock the icon node is not yet visible.
            kotlin.test.assertFalse(observedReduceMotion)
            onNodeWithContentDescription("Animated peacock").assertDoesNotExist()
            mainClock.advanceTimeBy(500)
            onNodeWithContentDescription("Animated peacock").assertExists()

            // Flip the iOS system setting and post UIAccessibilityReduceMotionStatusDidChangeNotification.
            iosReduceMotionReader = { true }
            platform.Foundation.NSNotificationCenter.defaultCenter.postNotificationName(
                platform.UIKit.UIAccessibilityReduceMotionStatusDidChangeNotification,
                `object` = null,
            )
            mainClock.advanceTimeByFrame()
            kotlin.test.assertTrue(observedReduceMotion, "OpenSensorTheme provides the new setting when iOS posts it")
            // With reduce motion active, Peacock renders immediately at frame 0 without advancing 420 ms.
            onNodeWithContentDescription("Static peacock").assertExists()
        } finally {
            iosReduceMotionReader = originalReader
        }
    }

    @Test
    fun peacockReadsReduceMotionFromTheThemeNotTheSystem() = runComposeUiTest {
        val originalReader = iosReduceMotionReader
        try {
            iosReduceMotionReader = { false }
            mainClock.autoAdvance = false
            setContent {
                OpenSensorTheme(typography = Typography(), reduceMotion = true) {
                    Peacock(contentDescription = "Peacock", expression = PeacockExpression.CALM, animate = true)
                }
            }
            // The system says animate, the theme says reduce. The theme wins, so there is no entrance.
            onNodeWithContentDescription("Peacock").assertExists()
        } finally {
            iosReduceMotionReader = originalReader
        }
    }
}
