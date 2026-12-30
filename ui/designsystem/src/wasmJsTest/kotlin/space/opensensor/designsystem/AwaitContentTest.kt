package space.opensensor.designsystem

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontWeight
import org.jetbrains.compose.resources.ExperimentalResourceApi
import org.jetbrains.compose.resources.FontResource
import org.jetbrains.compose.resources.InternalResourceApi
import org.jetbrains.compose.resources.ResourceItem
import org.jetbrains.compose.resources.getFontResourceBytes
import org.jetbrains.compose.resources.getSystemResourceEnvironment
import org.jetbrains.compose.resources.preloadFont
import space.opensensor.designsystem.resources.Res
import space.opensensor.designsystem.resources.cairo
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalTestApi::class, ExperimentalResourceApi::class, InternalResourceApi::class)
class AwaitContentTest {
    /**
     * Compose lets one loader at a time have a file. An effect that has it only goes on while the test runs the
     * screen. No other test asks for this weight, so it loads here whatever ran before.
     */
    @Test
    fun anEffectThatLoadsTheSameFileDoesNotHoldTheWait() = renderTests {
        // The first load of a page also clears the cache of Compose, and the effect would wait for that instead.
        fontBytes()
        render {
            var font: Font? = null
            setContent {
                font = preloadFont(Res.font.cairo, FontWeight(123)).value
                LaunchedEffect(Unit) { fontBytes() }
            }
            awaitContent()
            assertNotNull(font)
        }
    }

    private suspend fun fontBytes() = getFontResourceBytes(getSystemResourceEnvironment(), Res.font.cairo)

    @Test
    fun aFileThatNeverArrivesEndsTheWaitWithItsReason() = renderTests {
        neverAnswerFor("silent.ttf")
        try {
            render {
                setContent { preloadFont(FontResource("font:silent", setOf(ResourceItem(emptySet(), "composeResources/none/font/silent.ttf", -1, -1)))) }
                val failure = assertFailsWith<AssertionError> { awaitContent(timeout = 300.milliseconds) }
                assertEquals("a string, font or picture is still loading after 300ms", failure.message)
            }
        } finally {
            answerAgain()
        }
    }
}
